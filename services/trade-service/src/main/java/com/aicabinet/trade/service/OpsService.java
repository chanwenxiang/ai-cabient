package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsOpenDoorRequest;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.common.dto.SkuCatalogDto;
import com.aicabinet.trade.util.BizIds;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class OpsService {

    private final SessionService sessionService;
    private final DeviceValidationService deviceValidationService;
    private final DeviceServiceClient deviceClient;
    private final ShoppingSessionMapper sessionRepository;
    private final ReplenishmentTaskMapper taskRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final OpsService self;
    private final ApiRateLimitService apiRateLimitService;
    /** 会话设备名快照（写入时固化；补货开门此前不回填 → 列表显示编号，2026-10-30 修复）。 */
    private final DisplaySnapshotHelper displaySnapshotHelper;
    /** 开门锁租约心跳（60s 租约 / 20s 续租，同 SessionService 口径）。 */
    private final LockHeartbeat openLockHeartbeat;

    public OpsService(SessionService sessionService,
                      DeviceValidationService deviceValidationService,
                      DeviceServiceClient deviceClient,
                      ShoppingSessionMapper sessionRepository,
                      ReplenishmentTaskMapper taskRepository,
                      SkuCatalogMapper skuCatalogRepository,
                      DistributedLockService distributedLockService,
                      @Lazy OpsService self,
                      ApiRateLimitService apiRateLimitService,
                      DisplaySnapshotHelper displaySnapshotHelper) {
        this.sessionService = sessionService;
        this.deviceValidationService = deviceValidationService;
        this.deviceClient = deviceClient;
        this.sessionRepository = sessionRepository;
        this.taskRepository = taskRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.distributedLockService = distributedLockService;
        this.self = self;
        this.apiRateLimitService = apiRateLimitService;
        this.displaySnapshotHelper = displaySnapshotHelper;
        this.openLockHeartbeat = new LockHeartbeat(distributedLockService, 60, 20,
                "restock-open-lock-heartbeat");
    }

    @Transactional(readOnly = true)
    public List<SkuCatalogDto> listSkus() {
        return skuCatalogRepository.findAll().stream()
                .map(SkuCatalog::toDto)
                .toList();
    }

    /** 运营账号补货开门（需 userId ≥ 100000000）。 */
    public SessionDto openDoorForRestock(Long operatorUserId, OpsOpenDoorRequest request) {
        requireOperator(operatorUserId);
        return self.openDoorForRestockAsUser(operatorUserId, request.deviceId(), request.taskId());
    }

    /**
     * 补货开门：落库短事务与 MQTT 分离；运营 / 商户补货员共用。
     * 绑定补货任务，不校验消费者余额，不触发购物结算。
     */
    public SessionDto openDoorForRestockAsUser(Long userId, String deviceId, Long taskId) {
        // 开门并发锁固定顺序（防死锁）：补货任务锁 → 设备开门锁 session:open:{deviceId}。
        // 设备锁与消费者（SessionService）/盘点（MerchantDevicePortalService）/运维远程
        // （AdminDeviceOpsService）共用同一把：补货此前只持任务锁，与消费者并发时两边
        // 占柜校验（ensureNoBlockingSession）都看不到对方未提交会话 ⇒ 双开同一柜。
        // 持设备锁后校验+落库+下发全程互斥；抢不到明确 409。设备锁是叶锁，内侧不再抢
        // 用户/任务锁，故与消费者「用户锁 → 设备锁」无环。
        return runWithReplenishmentLock(taskId, () -> runWithDeviceOpenLock(deviceId, () -> {
            // R-08：同一补货任务已有进行中的开门会话时直接复用（幂等开门），
            // 避免门仍开着/超时重试时必然 409，或重复下发开门指令。
            // 仅任务仍可履约时复用；已完成/已取消任务走原校验返回终态错误。
            ReplenishmentTask task = taskRepository.findById(taskId).orElse(null);
            boolean taskReusable = task != null
                    && !"COMPLETED".equals(task.getStatus())
                    && !"CANCELLED".equals(task.getStatus());
            if (taskReusable) {
                for (ShoppingSession active : sessionRepository.findByReplenishmentTaskIdAndStateIn(taskId,
                        List.of(com.aicabinet.common.enums.SessionState.OPENING,
                                com.aicabinet.common.enums.SessionState.SHOPPING))) {
                    if (active.getUserId() != null && active.getUserId().equals(userId)
                            && active.getDeviceId() != null && active.getDeviceId().equals(deviceId)) {
                        return sessionService.getSession(userId, active.getSessionId());
                    }
                }
            }
            apiRateLimitService.assertOpenDoorAllowed(userId, deviceId);
            SessionDto dto = self.persistRestockOpeningSession(userId, deviceId, taskId);
            try {
                // 补货开门（收尾E）：将邑柜 sendOpenStockDoor 真路由
                deviceClient.requestOpenDoorStock(dto.sessionId(), deviceId, userId);
            } catch (ResponseStatusException e) {
                self.markRestockOpenFailed(dto.sessionId(), "开门指令下发失败");
                throw e;
            } catch (Exception e) {
                self.markRestockOpenFailed(dto.sessionId(), "开门指令下发失败");
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "开门指令下发失败（请确认 device-service 在线）", e);
            }
            return sessionService.getSession(userId, dto.sessionId());
        }));
    }

    @Transactional
    public SessionDto persistRestockOpeningSession(Long userId, String deviceId, Long taskId) {
        deviceValidationService.requireDevice(deviceId);
        ReplenishmentTask task = deviceValidationService.ensureRestockDoorAllowed(deviceId, taskId, userId);
        ReplenishmentTask lockedTask = taskRepository.findByIdForUpdate(task.getTaskId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "补货任务不存在"));

        ShoppingSession session = new ShoppingSession();
        String sessionId = generateSessionId();
        session.setSessionId(sessionId);
        session.setUserId(userId);
        session.setDeviceId(deviceId);
        session.setReplenishmentTaskId(lockedTask.getTaskId());
        session.setIdempotencyKey("RESTOCK:" + lockedTask.getTaskId() + ":" + sessionId);
        session.setState(com.aicabinet.common.enums.SessionState.OPENING);
        // 设备名快照写入时固化（与消费者开门同款）：缺了会话列表只好回退显示设备编号
        displaySnapshotHelper.applySessionDeviceName(session);
        sessionRepository.save(session);

        if (!"IN_PROGRESS".equals(lockedTask.getStatus())) {
            lockedTask.setStatus("IN_PROGRESS");
            taskRepository.save(lockedTask);
        }
        return sessionService.getSession(userId, session.getSessionId());
    }

    @Transactional
    public void markRestockOpenFailed(String sessionId, String failReason) {
        ShoppingSession session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return;
        }
        if (session.getState() == com.aicabinet.common.enums.SessionState.FAILED
                || session.getState() == com.aicabinet.common.enums.SessionState.CANCELLED
                || session.getState() == com.aicabinet.common.enums.SessionState.COMPLETED) {
            return;
        }
        session.setFailReason(failReason);
        sessionService.transition(session, com.aicabinet.common.enums.SessionState.FAILED);
    }

    private <T> T runWithReplenishmentLock(Long taskId, java.util.function.Supplier<T> action) {
        String key = ReplenishmentService.replenishmentTaskLockKey(taskId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "补货任务处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                openLockHeartbeat.start(key, Thread.currentThread().getId());
        try {
            return action.get();
        } finally {
            openLockHeartbeat.stop(heartbeat);
            distributedLockService.unlock(key);
        }
    }

    /** 设备开门锁（叶锁）：与消费者/盘点/运维共用 session:open:{deviceId}，抢不到明确 409。 */
    private <T> T runWithDeviceOpenLock(String deviceId, java.util.function.Supplier<T> action) {
        String key = SessionService.sessionOpenLockKey(deviceId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备开门处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                openLockHeartbeat.start(key, Thread.currentThread().getId());
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            openLockHeartbeat.stop(heartbeat);
            distributedLockService.unlock(key);
        }
    }

    private void requireOperator(Long userId) {
        OperatorAuth.requireOperator(userId);
    }

    private String generateSessionId() {
        return BizIds.nextNumeric();
    }
}

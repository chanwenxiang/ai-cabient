package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceStatusDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.DeviceNameSupport;
import com.aicabinet.trade.support.SessionKind;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class DeviceValidationService {

    /** 含 WAITING_UPLOAD：关门后识别/结算未完成前禁止新开门，避免账实错位。 */
    private static final List<SessionState> BLOCKING_SESSION_STATES = List.of(
            SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING,
            SessionState.WAITING_UPLOAD, SessionState.RECOGNIZING, SessionState.SETTLING
    );

    private static final List<SessionState> ACTIVE_SESSION_STATES = List.of(
            SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING, SessionState.RECOGNIZING,
            SessionState.WAITING_UPLOAD, SessionState.SETTLING
    );

    private final DeviceInfoMapper deviceInfoRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final ReplenishmentTaskMapper replenishmentTaskRepository;
    private final ConsumerPreauthService consumerPreauthService;
    private final MerchantMapper merchantRepository;
    private final JiangyiDeviceDirectory jiangyiDeviceDirectory;
    private final SecurityProperties securityProperties;
    private final MerchantScopeService merchantScopeService;

    public DeviceValidationService(DeviceInfoMapper deviceInfoRepository,
                                   ShoppingSessionMapper sessionRepository,
                                   ReplenishmentTaskMapper replenishmentTaskRepository,
                                   ConsumerPreauthService consumerPreauthService,
                                   MerchantMapper merchantRepository,
                                   JiangyiDeviceDirectory jiangyiDeviceDirectory,
                                   SecurityProperties securityProperties,
                                   MerchantScopeService merchantScopeService) {
        this.deviceInfoRepository = deviceInfoRepository;
        this.sessionRepository = sessionRepository;
        this.replenishmentTaskRepository = replenishmentTaskRepository;
        this.consumerPreauthService = consumerPreauthService;
        this.merchantRepository = merchantRepository;
        this.jiangyiDeviceDirectory = jiangyiDeviceDirectory;
        this.securityProperties = securityProperties;
        this.merchantScopeService = merchantScopeService;
    }

    public DeviceInfo requireDevice(String deviceId) {
        return deviceInfoRepository.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
    }

    public DeviceStatusDto getDeviceStatus(String deviceId) {
        DeviceInfo device = requireDevice(deviceId);
        var active = sessionRepository.findByDeviceIdAndStateIn(deviceId, ACTIVE_SESSION_STATES);
        String activeSessionId = active.isEmpty() ? null : active.get(0).getSessionId();
        String activeSessionState = active.isEmpty() ? null : active.get(0).getState().name();
        boolean replenishment = hasInProgressReplenishmentTask(deviceId);
        boolean locked = device.salesLockedEnabled();
        boolean deployed = isDeployed(device);
        boolean online = "ONLINE".equalsIgnoreCase(device.getOnlineStatus());
        // available 语义 = 「消费者现在能开门」：无占用会话、无进行中补货、未锁机、且在线。
        // 离线不折入会让附近页/状态卡把离线柜标成可售（C-P1：available 只看占用不看连通性）。
        // 电池将尽（有断供信号才成立）同样不可售：覆盖断供中被人工解锁的绕过情形。
        boolean powerLow = DevicePowerService.isBatteryCritical(device, java.time.Instant.now());
        boolean available = deployed && online && active.isEmpty() && !replenishment && !locked && !powerLow;
        String busyReason = "NONE";
        if (!available) {
            if (!deployed) {
                busyReason = "NOT_DEPLOYED";
            } else if (!online) {
                busyReason = "OFFLINE";
            } else if (powerLow) {
                busyReason = "POWER_LOW";
            } else if (locked) {
                busyReason = "LOCKED";
            } else {
                busyReason = !active.isEmpty() ? "SESSION" : "REPLENISHMENT";
            }
        }
        return new DeviceStatusDto(
                device.getDeviceId(),
                DeviceNameSupport.resolve(device.getDeviceId(), device.getDeviceName()),
                device.getOnlineStatus(),
                online,
                available,
                activeSessionId,
                activeSessionState,
                busyReason,
                consumerPreauthService.resolvePreauthCents(deviceId)
        );
    }

    /**
     * 批量可用性（附近柜列表专用）：语义与 {@link #getDeviceStatus(String)} 的 {@code available()}
     * **逐字相同** = 在线 ∧ 无占用会话 ∧ 无进行中补货 ∧ 未锁机。
     *
     * <p>为什么要批量：附近页一次最多 50 台，逐台调 {@code getDeviceStatus} 是 50×(设备+会话+补货任务) 条查询；
     * 这里固定 3 条（三张表各一次 in 查询），与台数无关。
     * 🔴 等价性由 {@code NearbyAvailabilityBatchSqlIT}（真 PG、五种分支逐台比对）守着：
     * 谁改这里的判据，那份 IT 必须同步改——否则半套语义会把「正被占用」的柜标成可售。
     */
    public Map<String, Boolean> availableByDevices(Collection<String> deviceIds) {
        List<String> ids = deviceIds == null ? List.of() : deviceIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, DeviceInfo> devices = deviceInfoRepository.findAllById(ids).stream()
                .collect(java.util.stream.Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a, b) -> a, java.util.HashMap::new));
        Set<String> busy = sessionRepository.findByDeviceIdInAndStateIn(ids, ACTIVE_SESSION_STATES).stream()
                .map(ShoppingSession::getDeviceId)
                .collect(java.util.stream.Collectors.toSet());
        Set<String> restocking = replenishmentTaskRepository
                .findByDeviceIdInAndStatusIn(ids, List.of("IN_PROGRESS")).stream()
                .filter(ReplenishmentTask::isRestockingNow)
                .map(ReplenishmentTask::getDeviceId)
                .collect(java.util.stream.Collectors.toSet());
        Map<String, Boolean> out = new java.util.LinkedHashMap<>();
        for (String id : ids) {
            DeviceInfo d = devices.get(id);
            // 设备行缺失 ⇒ 不可售（与 getDeviceStatus 抛 404 的失败方向一致：宁可少标，不可错标）
            boolean online = d != null && "ONLINE".equalsIgnoreCase(d.getOnlineStatus());
            boolean locked = d != null && d.salesLockedEnabled();
            boolean deployed = d != null && isDeployed(d);
            // 与 getDeviceStatus 逐字同源：电池将尽（有断供信号才成立）不可售。
            boolean powerLow = d != null
                    && DevicePowerService.isBatteryCritical(d, java.time.Instant.now());
            out.put(id, deployed && online && !locked && !powerLow && !busy.contains(id) && !restocking.contains(id));
        }
        return out;
    }

    /** 消费者开门：无占用会话，且无进行中的补货任务。 */
    public void ensureDeviceAvailable(String deviceId) {
        ensureConsumerShoppingAllowed(deviceId);
    }

    public void ensureConsumerShoppingAllowed(String deviceId) {
        DeviceInfo device = ensureDeviceOnline(deviceId);
        if (!isDeployed(device)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "DEVICE_NOT_DEPLOYED: 该柜机未投放营业，请换一台柜机");
        }
        ensureMerchantActiveForShopping(device);
        ensureJiangyiOnlyShopping(deviceId);
        if (device.salesLockedEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, salesLockConsumerMessage(device));
        }
        // 电池将尽第二道闸（有断供信号才拦；无信号恒放行，见 DevicePowerService）。
        DevicePowerService.ensureBatteryNotCritical(device, java.time.Instant.now());
        ensureNoBlockingSession(deviceId);
        if (hasInProgressReplenishmentTask(deviceId)) {
            // 与结算冻结文案一致，避免消费者误以为柜机故障
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_IN_PROGRESS);
        }
    }

    /**
     * 🔴 识别只认将邑端侧（2026-10-11 拍板：旧云识别链已退役）：生产环境非将邑登记柜机
     * 一律禁止消费开门——否则关门后无识别来源，只会批量产生「识别滞留」争议。
     * mock 环境（AICABINET_MOCK_ENABLED=true，CI/本地演示）豁免闸口本身，但结算绿仍须由
     * 「柜机登记为端侧识别柜 + edge-results 上报」挣得——重力/dev-cart 凑绿通路已随 DC-27 批2 删除。
     */
    private void ensureJiangyiOnlyShopping(String deviceId) {
        if (securityProperties.mockEnabled()) {
            return;
        }
        if (!jiangyiDeviceDirectory.isJiangyi(deviceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该柜机不支持端侧识别，仅支持将邑柜机购物，请换一台柜机");
        }
    }

    /** PENDING / INACTIVE 商户禁止消费者开门购物（运维/补货开门不受影响）。 */
    private void ensureMerchantActiveForShopping(DeviceInfo device) {
        String merchantId = device.getMerchantId();
        if (merchantId == null || merchantId.isBlank()) {
            return;
        }
        Merchant merchant = merchantRepository.findById(merchantId.trim()).orElse(null);
        if (merchant == null) {
            return;
        }
        String status = merchant.getStatus();
        if (status != null && !"ACTIVE".equalsIgnoreCase(status.trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.MERCHANT_NOT_ACTIVE);
        }
        // V604 退出清算冻结：exit_status 非 NONE 即冻结消费者新开门。
        // 冻结步已把 status 置 INACTIVE（上行已拦），此处再显式认 exit_status，
        // 防运营误把 status 改回 ACTIVE 后退出中商户恢复卖货分账。
        String exitStatus = merchant.getExitStatus();
        if (exitStatus != null && !exitStatus.isBlank()
                && !MerchantGovernanceService.EXIT_NONE.equalsIgnoreCase(exitStatus.trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.MERCHANT_NOT_ACTIVE);
        }
    }

    /** 生命周期判据与 DeviceAssetService.normalizeLifecycle 同源：空/未知=DEPLOYED（存量兼容）。 */
    static boolean isDeployed(DeviceInfo device) {
        String s = device.getLifecycleStatus();
        if (s == null || s.isBlank()) {
            return true;
        }
        String v = s.trim().toUpperCase(java.util.Locale.ROOT);
        return !Set.of("INBOUND", "IDLE", "RETURNING", "RETIRED").contains(v);
    }

    /** 锁机消费者文案按原因枚举区分（维修带预计恢复时间）。 */
    static String salesLockConsumerMessage(DeviceInfo device) {
        String code = device.getSalesLockReasonCode();
        if ("MAINTENANCE".equals(code)) {
            return device.getSalesLockExpectedRecoveryAt() != null
                    ? "柜机维修中，预计 " + device.getSalesLockExpectedRecoveryAt()
                            .atZone(java.time.ZoneId.of("Asia/Shanghai"))
                            .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                            + " 恢复，请稍后再试"
                    : "柜机维修中，请稍后再试";
        }
        if ("OFFLINE".equals(code)) {
            return "柜机暂时离线，请稍后再试或换一台柜机";
        }
        if ("POWER".equals(code)) {
            return "柜机供电异常，暂停营业，请稍后再试或换一台柜机";
        }
        return "设备已暂停营业，请稍后再试";
    }

    /** 补货开门：校验任务归属/状态，允许同一任务在门关闭后再次开门。 */
    public ReplenishmentTask ensureRestockDoorAllowed(String deviceId, Long taskId, Long operatorUserId) {
        ReplenishmentTask task = replenishmentTaskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, ApiMessages.REPLENISHMENT_TASK_NOT_FOUND));
        if (!task.getDeviceId().equals(deviceId.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.REPLENISHMENT_TASK_MISMATCH);
        }
        if ("COMPLETED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_TASK_FINISHED);
        }
        // 运营账号可代开；商户/补货员须为任务负责人（或未指定负责人）
        if (OperatorAuth.isOperator(operatorUserId)) {
            // N-01（2026-11-17）：运营代开**不能只看「是不是运营」**，还要看这台柜机在不在
            // 他的数据范围里。这里的 deviceId 来自请求 body（不是路径变量），
            // 而上层 `OpsDeviceScopeInterceptor` 只拦 `{deviceId}` 路径变量 ⇒ 闸完全失效：
            // 任一持 `ops:device:edit` 的域受限运营可对**任意商户**的柜机物理开门（补货开门
            // 会真下发开门指令）。故在此补数据范围判——这是唯一收 operator 身份的位置。
            merchantScopeService.requireDeviceAccess(operatorUserId, deviceId);
        } else if (task.getAssigneeUserId() != null
                && !task.getAssigneeUserId().equals(operatorUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.REPLENISHMENT_TASK_ASSIGNEE);
        }
        if (task.getCheckInAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_CHECK_IN_REQUIRED);
        }
        ensureDeviceOnline(deviceId);
        // 仅活跃会话占柜；同柜多条「已签到/进行中」任务不互斥（避免签到后互相卡死开门）
        ensureNoBlockingSession(deviceId);
        return task;
    }

    /** 销售结算：补货进行中（任务或补货会话）时阻断扣款。 */
    public void ensureSettlementAllowed(String deviceId) {
        if (isReplenishmentFrozen(deviceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_IN_PROGRESS);
        }
    }

    public boolean isReplenishmentFrozen(String deviceId) {
        return hasActiveRestockSession(deviceId) || hasInProgressReplenishmentTask(deviceId);
    }

    /**
     * 维护类指令（重启 §4.3.2.1、关门 §4.3.2.6）前置校验：有消费者购物会话或已签到补货任务时拦截。
     * <p>只拦消费者会话：补货/运维远程开门会话本身就用这些指令收尾，拦了会互相死锁。
     * {@code force=true} = 运营在后台二次确认后显式越过（调用方负责审计留痕）。</p>
     */
    public void ensureMaintenanceCommandAllowed(String deviceId, boolean force) {
        if (force) {
            return;
        }
        var active = sessionRepository.findByDeviceIdAndStateIn(deviceId, BLOCKING_SESSION_STATES);
        if (active.stream().anyMatch(s -> !isNonConsumerSession(s))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "设备有进行中的消费者购物会话（未结算），该指令会中断交易；如确需下发请二次确认强制");
        }
        if (hasInProgressReplenishmentTask(deviceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "设备有进行中的补货任务（已签到），该指令会干扰补货；如确需下发请二次确认强制");
        }
    }

    /**
     * 运维远程开门：须在线、无占用会话。
     * 允许在锁机停售下开门（检修场景）；消费者开门仍受 salesLocked 约束。
     */
    public DeviceInfo ensureOpsRemoteDoorAllowed(String deviceId) {
        DeviceInfo device = ensureDeviceOnline(deviceId);
        ensureNoBlockingSession(deviceId);
        return device;
    }

    private void ensureNoBlockingSession(String deviceId) {
        var active = sessionRepository.findByDeviceIdAndStateIn(deviceId, BLOCKING_SESSION_STATES);
        if (!active.isEmpty()) {
            boolean restock = active.stream().anyMatch(DeviceValidationService::isRestockSession);
            boolean ops = active.stream().anyMatch(DeviceValidationService::isOpsRemoteSession);
            String msg;
            if (restock) {
                msg = ApiMessages.RESTOCK_DOOR_SESSION_BUSY;
            } else if (ops) {
                msg = "设备运维开门会话进行中，请先关门或结束后再试";
            } else if (active.stream().anyMatch(DeviceValidationService::isStocktakeSession)) {
                msg = "柜机盘点开门进行中，请先关门完成盘点";
            } else {
                msg = ApiMessages.DEVICE_BUSY;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, msg);
        }
    }

    private DeviceInfo ensureDeviceOnline(String deviceId) {
        DeviceInfo device = requireDevice(deviceId);
        if (!"ONLINE".equalsIgnoreCase(device.getOnlineStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.DEVICE_OFFLINE);
        }
        return device;
    }

    private boolean hasActiveRestockSession(String deviceId) {
        return sessionRepository.findByDeviceIdAndStateIn(deviceId, BLOCKING_SESSION_STATES).stream()
                .anyMatch(DeviceValidationService::isRestockSession);
    }

    /**
     * 仅「已签到」的进行中补货任务冻结购物/结算。
     * 出库明细生成会把任务标成 IN_PROGRESS，但商户尚未到店时不应挡消费者。
     * 判据单源＝{@link ReplenishmentTask#isRestockingNow}（商户端「补货中」标签同源）。
     */
    private boolean hasInProgressReplenishmentTask(String deviceId) {
        return replenishmentTaskRepository.findByDeviceIdAndStatusIn(deviceId, List.of("IN_PROGRESS")).stream()
                .anyMatch(ReplenishmentTask::isRestockingNow);
    }

    static boolean isRestockSession(ShoppingSession session) {
        if (session.getReplenishmentTaskId() != null) {
            return true;
        }
        String key = session.getIdempotencyKey();
        return key != null && key.startsWith(SessionKind.RESTOCK_KEY_PREFIX);
    }

    /** 运维远程开门会话：不结算、不出单，仅占柜与留痕。 */
    static boolean isOpsRemoteSession(ShoppingSession session) {
        String key = session.getIdempotencyKey();
        return key != null && key.startsWith(SessionKind.OPS_REMOTE_KEY_PREFIX);
    }

    /**
     * 商户盘点开门会话（2026-10-28）：人在柜边扫码后发起，关门即完成——
     * 不识别、不结算、不出单；调账由盘点提交接口单独落账留痕。
     */
    static boolean isStocktakeSession(ShoppingSession session) {
        String key = session.getIdempotencyKey();
        return key != null && key.startsWith(SessionKind.STOCKTAKE_KEY_PREFIX);
    }

    /** 非消费者购物会话（补货 / 运维 / 盘点），关门后不走扣款结算。 */
    static boolean isNonConsumerSession(ShoppingSession session) {
        return isRestockSession(session) || isOpsRemoteSession(session) || isStocktakeSession(session);
    }

    public static String sessionKind(ShoppingSession session) {
        if (isOpsRemoteSession(session)) {
            return SessionKind.OPS;
        }
        if (isRestockSession(session)) {
            return SessionKind.RESTOCK;
        }
        // CB-077 前的缺陷修复（2026-10-30 用户截图实锤）：盘点开门会话此前落到默认 CONSUMER，
        // 列表「类型」显示成「消费」。结算侧 isNonConsumerSession 一直含 STOCKTAKE（不扣款），
        // 展示侧漏分支——两套口径必须同源（铁律 16）。
        if (isStocktakeSession(session)) {
            return SessionKind.STOCKTAKE;
        }
        return SessionKind.CONSUMER;
    }
}

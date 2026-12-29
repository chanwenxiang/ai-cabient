package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/**
 * 营业锁机唯一入口：DB 状态与边端 MQTT 锁机保持一致。
 * 运维指令「锁机停售」与柜机策略「营业锁机/禁售」均经此服务。
 * <p>本地库写入与边端下发分离：先短事务落库，提交后再 MQTT，避免远程成功而事务回滚。
 */
@Service
public class DeviceSalesLockService {

    private static final Logger log = LoggerFactory.getLogger(DeviceSalesLockService.class);

    private final DeviceInfoMapper deviceRepository;
    private final DeviceServiceClient deviceClient;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final MerchantDeviceIncidentNotifyService incidentNotifyService;
    private final OpsExceptionService opsExceptionService;
    private final DeviceSalesLockService self;

    public DeviceSalesLockService(DeviceInfoMapper deviceRepository,
                                  DeviceServiceClient deviceClient,
                                  AdminAuditService auditService,
                                  DistributedLockService distributedLockService,
                                  @Lazy MerchantDeviceIncidentNotifyService incidentNotifyService,
                                  @Lazy OpsExceptionService opsExceptionService,
                                  @Lazy DeviceSalesLockService self) {
        this.deviceRepository = deviceRepository;
        this.deviceClient = deviceClient;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.incidentNotifyService = incidentNotifyService;
        this.opsExceptionService = opsExceptionService;
        this.self = self;
    }

    /**
     * @param notifyEdge 是否下发 MQTT LOCK/UNLOCK（策略开关与运维按钮均应 true）
     * @return commandId（边端下发或 LOCAL- 兜底）
     */
    public String applySalesLock(Long operatorId, DeviceInfo device, boolean locked,
                                 String reason, boolean notifyEdge) {
        return applySalesLock(operatorId, device, locked, reason, notifyEdge, null, null);
    }

    /**
     * 带锁因枚举的锁机（维修锁写入面）：reasonCode 白名单 MAINTENANCE/MANUAL，
     * 其余值拒绝（防客户端伪造 OFFLINE/LIFECYCLE 等系统锁因）；expectedRecoveryAt 仅维修锁保留。
     */
    public String applySalesLock(Long operatorId, DeviceInfo device, boolean locked,
                                 String reason, boolean notifyEdge,
                                 String reasonCode, java.time.Instant expectedRecoveryAt) {
        if (device == null || device.getDeviceId() == null || device.getDeviceId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备不存在");
        }
        String code = normalizeAdminReasonCode(reasonCode);
        java.time.Instant recovery = locked && "MAINTENANCE".equals(code) ? expectedRecoveryAt : null;
        String commandId = runWithDeviceSalesLock(device.getDeviceId(),
                () -> doApplySalesLock(operatorId, device.getDeviceId(), locked, reason, notifyEdge, code, recovery));
        // 与库态对齐，避免调用方仍读到旧的 salesLocked
        device.setSalesLocked(locked);
        if (locked) {
            device.setSalesUnlockedAt(null);
            device.setSalesLockReason(
                    reason == null || reason.isBlank() ? "营业锁机" : reason.trim());
            device.setSalesLockReasonCode(code);
            device.setSalesLockExpectedRecoveryAt(recovery);
        } else {
            device.setSaleForbidden(false);
            device.setSalesLockReason(null);
            device.setSalesLockReasonCode(null);
            device.setSalesLockExpectedRecoveryAt(null);
            device.setSalesUnlockedAt(java.time.Instant.now());
        }
        return commandId;
    }

    static String normalizeAdminReasonCode(String reasonCode) {
        if (reasonCode == null || reasonCode.isBlank()) {
            // 不指定：旧调用方（离线/策略锁）不误标 MANUAL，落库清空枚举
            return null;
        }
        String code = reasonCode.trim().toUpperCase();
        if (!"MAINTENANCE".equals(code) && !"MANUAL".equals(code)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "锁因枚举不合法: " + reasonCode);
        }
        return code;
    }

    /**
     * MA-515：商户端「停售/恢复售卖」写入的锁因 —— 「商户自己发起的停售」的唯一标识。
     * <p>🔴 判据是<b>正向白名单</b>：只有这两个值算商户自有锁，其余（平台禁售策略 / 欠租 / 欠费 /
     * 欠款 / 运维手动 / 维修）一律按平台锁处理，商户不可操作。新增锁因来源时若忘了归类，
     * 表现为「商户解不开」（可见）而不是「商户能解开平台锁」（静默越权）—— fail-closed。
     */
    public static final String MERCHANT_LOCK_REASON = "商户停售";
    /** 历史值：商户端曾写入的内部标识；存量柜机仍按商户自有锁放行，避免升级后被锁死。 */
    public static final String LEGACY_MERCHANT_LOCK_REASON = "merchant-portal";

    /** 该锁因是否由商户端发起（判据单源，商户端 DTO 的可解标记也走这里）。 */
    public static boolean isMerchantOwnedLockReason(String reason) {
        if (reason == null) {
            return false;
        }
        String trimmed = reason.trim();
        return MERCHANT_LOCK_REASON.equals(trimmed) || LEGACY_MERCHANT_LOCK_REASON.equals(trimmed);
    }

    /**
     * MA-528：报表/导出展示用锁因 —— 历史内部标识 {@code merchant-portal} 归一为「商户停售」，
     * 其余原样返回（null 保持 null，交调用方决定空态）。判据单源，避免各报表各写一份。
     */
    public static String displayLockReason(String reason) {
        if (reason == null) {
            return null;
        }
        String trimmed = reason.trim();
        return LEGACY_MERCHANT_LOCK_REASON.equals(trimmed) ? MERCHANT_LOCK_REASON : trimmed;
    }

    /**
     * MA-515：商户端锁机/解锁专用入口 —— 只允许操作「商户自己发起的停售」。
     * <p>闸门在设备营业锁分布式锁内、以 {@code findByIdForUpdate} 复读库态执行，与其它锁态写入方
     * （运维 / 策略 / 欠租 / 欠费 / 维修，同一个 {@code device:sales-lock:*} 键）互斥，无 TOCTOU 窗口。
     * <p>🔴 锁因固定为 {@link #MERCHANT_LOCK_REASON}，<b>不采信客户端传入的 reason</b> ——
     * 否则商户可以写入平台锁因，或用「先 LOCK 再 UNLOCK」两步绕过归属判定。
     */
    public String applyMerchantSalesLock(Long operatorId, String deviceId, boolean locked) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备不存在");
        }
        return runWithDeviceSalesLock(deviceId, () -> {
            self.requireMerchantLockOwnership(deviceId, locked);
            return doApplySalesLock(operatorId, deviceId, locked, MERCHANT_LOCK_REASON, true);
        });
    }

    /**
     * MA-515：商户端锁机/解锁的归属闸 —— 读最新锁态并判定，冲突即 409。
     * <ul>
     *   <li>平台禁售（{@code saleForbidden}）⇒ 一律 409（解锁路径会清禁售标记，必须先拦）；</li>
     *   <li>当前未锁：允许商户发起停售；「恢复售卖」无对象可解 ⇒ 409（否则会顺手清掉禁售标记）；</li>
     *   <li>当前已锁但锁因不是商户自有 ⇒ 409（平台锁，商户不可覆盖/解除）。</li>
     * </ul>
     */
    @Transactional
    public void requireMerchantLockOwnership(String deviceId, boolean locked) {
        DeviceInfo device = deviceRepository.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
        if (Boolean.TRUE.equals(device.getSaleForbidden())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该柜机已被平台禁售，商户无法停售或恢复售卖，请联系运营");
        }
        if (!device.salesLockedEnabled()) {
            if (!locked) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该柜机当前未停售，无需恢复售卖");
            }
            return;
        }
        String reason = device.getSalesLockReason();
        if (!isMerchantOwnedLockReason(reason)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该柜机由平台锁定（" + (reason == null || reason.isBlank() ? "未知原因" : reason)
                            + "），商户无法操作，请联系运营");
        }
    }

    static String deviceSalesLockKey(String deviceId) {
        return "device:sales-lock:" + deviceId;
    }

    private String doApplySalesLock(Long operatorId, String deviceId, boolean locked,
                                    String reason, boolean notifyEdge) {
        return doApplySalesLock(operatorId, deviceId, locked, reason, notifyEdge, null, null);
    }

    private String doApplySalesLock(Long operatorId, String deviceId, boolean locked,
                                    String reason, boolean notifyEdge,
                                    String reasonCode, java.time.Instant expectedRecoveryAt) {
        PersistResult persisted = self.persistSalesLockState(operatorId, deviceId, locked, reason, notifyEdge,
                reasonCode, expectedRecoveryAt);
        String commandId = persisted.localCommandId();
        // 将邑柜不接 MQTT，协议也没有「物理锁机」指令（门锁由开门指令控制）——
        // 营业停售在平台侧已生效（sales_locked），发一条注定 15s 超时的 LOCK 只会污染指令台账。
        if (notifyEdge && deviceClient.usesMqttChannel(deviceId)) {
            String mqttCmd = locked ? CabinetConstants.MQTT_CMD_LOCK : CabinetConstants.MQTT_CMD_UNLOCK;
            try {
                commandId = deviceClient.requestOpsCommand(deviceId, mqttCmd);
            } catch (Exception e) {
                log.warn("sales lock mqtt failed device={} locked={} fallback LOCAL: {}",
                        deviceId, locked, e.toString());
            }
        }
        if (locked && !persisted.wasLocked() && incidentNotifyService != null) {
            try {
                incidentNotifyService.notifySalesLocked(deviceId, persisted.reasonText());
            } catch (Exception e) {
                log.warn("sales lock incident notify failed device={}", deviceId, e);
            }
        }
        if (!locked && persisted.wasLocked() && opsExceptionService != null) {
            opsExceptionService.resolveOfflineAutoLockFault(deviceId,
                    "营业已解锁，关闭离线超时停售待办");
        }
        // 边沿触发：解除停售的确切时刻清除「已告警」标记，使下次再停售重新计一次告警（恢复静默）。
        if (!locked && persisted.wasLocked() && incidentNotifyService != null) {
            try {
                incidentNotifyService.clearIncidentAlert(deviceId,
                        MerchantDeviceIncidentNotifyService.ALERT_SALES_LOCKED);
            } catch (Exception e) {
                log.warn("sales unlock incident alert clear failed device={}", deviceId, e);
            }
        }
        return commandId;
    }

    /**
     * 仅本地写：设备锁态 + 审计。MQTT / 通知在事务提交后执行。
     */
    @Transactional
    public PersistResult persistSalesLockState(Long operatorId, String deviceId, boolean locked,
                                               String reason, boolean notifyEdge) {
        return persistSalesLockState(operatorId, deviceId, locked, reason, notifyEdge, null, null);
    }

    @Transactional
    public PersistResult persistSalesLockState(Long operatorId, String deviceId, boolean locked,
                                               String reason, boolean notifyEdge,
                                               String reasonCode, java.time.Instant expectedRecoveryAt) {
        DeviceInfo device = deviceRepository.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
        if (!locked && Boolean.TRUE.equals(device.getSaleForbidden())) {
            // 平台禁售是独立标记：欠租结清/离线恢复/手动解锁都不得顺手清掉它。
            // 解除禁售只能走柜机策略（先落 saleForbidden=false 再解锁）。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该柜机已被平台禁售，不能直接解锁，请先在柜机策略中解除禁售");
        }
        boolean wasLocked = device.salesLockedEnabled();
        String localCommandId = "LOCAL-" + UUID.randomUUID().toString().substring(0, 8);
        device.setSalesLocked(locked);
        if (locked) {
            device.setSalesUnlockedAt(null);
            device.setSalesLockReason(
                    reason == null || reason.isBlank() ? "营业锁机" : reason.trim());
            device.setSalesLockReasonCode(reasonCode);
            device.setSalesLockExpectedRecoveryAt(
                    "MAINTENANCE".equals(reasonCode) ? expectedRecoveryAt : null);
            deviceRepository.clearSalesUnlockedAt(device.getDeviceId());
            if (reasonCode == null) {
                deviceRepository.clearSalesLockMeta(device.getDeviceId());
            } else if (device.getSalesLockExpectedRecoveryAt() == null) {
                deviceRepository.clearSalesLockExpectedRecoveryAt(device.getDeviceId());
            }
        } else {
            device.setSaleForbidden(false);
            device.setSalesLockReason(null);
            device.setSalesLockReasonCode(null);
            device.setSalesLockExpectedRecoveryAt(null);
            device.setSalesUnlockedAt(java.time.Instant.now());
            // updateById 跳过 null 字段：不显式清库，解锁后仍会残留旧停售原因
            deviceRepository.clearSalesLockReason(device.getDeviceId());
            deviceRepository.clearSalesLockMeta(device.getDeviceId());
        }
        deviceRepository.save(device);
        String action = locked ? "DEVICE_LOCK" : "DEVICE_UNLOCK";
        String reasonText = reason == null || reason.isBlank() ? "营业锁" : reason.trim();
        auditService.appendLog(operatorId, action, "DEVICE", device.getDeviceId(),
                reasonText
                        + "；指令编号=" + localCommandId
                        + "；是否下发柜机=" + (notifyEdge ? "是" : "否"));
        return new PersistResult(wasLocked, localCommandId, reasonText);
    }

    public record PersistResult(boolean wasLocked, String localCommandId, String reasonText) {}

    private String runWithDeviceSalesLock(String deviceId, java.util.function.Supplier<String> action) {
        if (!distributedLockService.tryLock(deviceSalesLockKey(deviceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备锁机处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(deviceSalesLockKey(deviceId));
        }
    }
}

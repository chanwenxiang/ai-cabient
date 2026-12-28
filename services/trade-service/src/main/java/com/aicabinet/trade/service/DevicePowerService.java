package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;

/**
 * 电源感知（2026-12-24 将邑审查 P1-2）：市电断供 → 自动停售；恢复市电 → 只解电源锁；
 * 电池将尽窗口拦截新开门。
 *
 * <p>🔴 厂商缺口（先读）：将邑 V16 心跳（WS {@code heartBeat/PING}）与状态上报
 * （getDeviceSimInfo / getDoorInfo / uploadLockState 等）<b>没有任何电源/电池字段</b>
 * （power/battery/voltage/mains 均无，2026-12-24 核对 DTO 与文档）。备用电池约半小时
 * 供电期间系统只能视为正常在线——本服务在<b>无信号时绝不触发</b>（{@code mainsPower=null}
 * 直接 no-op，不锁机、不拦截、不改状态），现场断电靠运营手动停售
 * （见 {@code docs/ops/power-outage-runbook.md}）。
 *
 * <p>信号接入点已备好：trade 心跳 DTO 的可选字段 {@code mainsPower}/{@code batteryLevelPercent}
 * （自有柜 device-service 或将邑固件将来补字段后由网关转发）。一旦有真实信号，
 * 本服务的停售/解锁/拦截自动生效，无需再改判据。
 *
 * <p>口径与离线自愈一致：锁因枚举 {@link #POWER_LOCK_REASON_CODE} 是自动解锁的唯一认领标记
 * （正向白名单，fail-closed）；已锁柜机（维修/人工/离线/商户/平台禁售）断电时不覆盖原锁因，
 * 恢复市电也只解电源锁，绝不误解其它锁。
 */
@Service
public class DevicePowerService {

    private static final Logger log = LoggerFactory.getLogger(DevicePowerService.class);

    /** 电源自动停售锁因枚举（V622 扩 CHECK 约束）。 */
    public static final String POWER_LOCK_REASON_CODE = "POWER";
    public static final String POWER_LOCK_REASON = "市电断供自动停售（备用电池供电）";

    public static final String STATUS_MAINS = "MAINS";
    public static final String STATUS_BATTERY = "BATTERY";

    /** 备用电池续航估算（用户确认约半小时）；仅用于「电池将尽」拦截窗口估算。 */
    static final long BATTERY_BUDGET_MINUTES = 30;
    /** 估算剩余低于该分钟数视为电池将尽，拦截新开门（避免取货后断电无法上报识别）。 */
    static final long BATTERY_CRITICAL_REMAINING_MINUTES = 10;
    /** 设备直报电量百分比低于等于该值同样视为将尽（与时长估算取或）。 */
    static final int BATTERY_CRITICAL_PERCENT = 10;

    private final DeviceInfoMapper deviceRepository;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;

    public DevicePowerService(DeviceInfoMapper deviceRepository,
                              AdminAuditService auditService,
                              DistributedLockService distributedLockService) {
        this.deviceRepository = deviceRepository;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
    }

    public enum ReportOutcome {
        /** 无电源信号（将邑现役链路恒为此）：什么都不做。 */
        NO_SIGNAL,
        /** 市电断供，已自动停售（或已在停售中不覆盖原锁因）。 */
        OUTAGE_LOCKED,
        /** 市电恢复，电源锁已自动解除。 */
        RESTORED_UNLOCKED,
        /** 市电恢复，但当前锁不是电源锁（或平台禁售），不误解。 */
        RESTORED_KEPT_LOCK,
        /** 状态已记录，无锁态变化。 */
        RECORDED
    }

    /**
     * 电源状态上报入口。{@code mainsPower=null} 表示本次上报不携带电源信号
     * （将邑心跳/状态上报现状）——直接返回 {@link ReportOutcome#NO_SIGNAL}，
     * 不落库、不锁机、不解锁，杜绝无信号误触发。
     */
    @Transactional
    public ReportOutcome reportPower(String deviceId, Boolean mainsPower, Integer batteryLevelPercent) {
        return reportPower(deviceId, mainsPower, batteryLevelPercent, Instant.now());
    }

    @Transactional
    public ReportOutcome reportPower(String deviceId, Boolean mainsPower,
                                     Integer batteryLevelPercent, Instant now) {
        if (deviceId == null || deviceId.isBlank() || mainsPower == null) {
            return ReportOutcome.NO_SIGNAL;
        }
        String lockKey = DeviceSalesLockService.deviceSalesLockKey(deviceId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备锁机处理中，请稍后重试");
        }
        try {
            DeviceInfo device = deviceRepository.findByIdForUpdate(deviceId).orElse(null);
            if (device == null) {
                return ReportOutcome.NO_SIGNAL;
            }
            Integer percent = (batteryLevelPercent != null
                    && batteryLevelPercent >= 0 && batteryLevelPercent <= 100)
                    ? batteryLevelPercent : null;
            if (percent != null) {
                device.setBatteryLevelPercent(percent);
            }
            device.setPowerReportedAt(now);
            boolean wasLocked = device.salesLockedEnabled();
            ReportOutcome outcome = Boolean.TRUE.equals(mainsPower)
                    ? onMainsRestored(device, now)
                    : onMainsOutage(device, now);
            device.setUpdatedAt(now);
            deviceRepository.save(device);
            if (outcome == ReportOutcome.RESTORED_UNLOCKED
                    || outcome == ReportOutcome.RESTORED_KEPT_LOCK) {
                // updateById 跳 null：显式清断供起始时刻，防残留污染下次估算。
                deviceRepository.clearPowerOutageSince(deviceId);
            }
            if (outcome == ReportOutcome.OUTAGE_LOCKED && !wasLocked) {
                // 仅本次新锁才清解锁宽限/预计恢复；已锁柜机（如维修锁）不动车原锁元数据。
                deviceRepository.clearSalesUnlockedAt(deviceId);
                deviceRepository.clearSalesLockExpectedRecoveryAt(deviceId);
            }
            if (outcome == ReportOutcome.RESTORED_UNLOCKED) {
                deviceRepository.clearSalesLockReason(deviceId);
                deviceRepository.clearSalesLockMeta(deviceId);
            }
            return outcome;
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private ReportOutcome onMainsOutage(DeviceInfo device, Instant now) {
        boolean firstOutageReport = !STATUS_BATTERY.equals(device.getPowerSupplyStatus())
                || device.getPowerOutageSince() == null;
        device.setPowerSupplyStatus(STATUS_BATTERY);
        if (device.getPowerOutageSince() == null) {
            // 断供起始只记首次：后续心跳重复上报不刷新，电池将尽估算才有意义。
            device.setPowerOutageSince(now);
        }
        if (device.salesLockedEnabled()) {
            // 已停售（维修/人工/离线/商户等）：不覆盖原锁因，恢复市电时才不会误解。
            log.info("power outage on already-locked device={} reasonCode={}",
                    device.getDeviceId(), device.getSalesLockReasonCode());
            return ReportOutcome.OUTAGE_LOCKED;
        }
        if (!firstOutageReport) {
            // 边沿触发：同一轮断供内已自动停售过、现处于未锁 = 运营在断供中人工解锁
            // （ensureBatteryNotCritical 注释预设的情形）。后续心跳重复上报断供若再锁，
            // 人工解锁会被下一次上报立刻推翻、且无从解释；故只记录状态不重锁，
            // 待市电恢复后再次断供（新边沿）才重新自动停售。电池将尽仍由开门闸拦截。
            log.info("power outage repeat report on manually-unlocked device={}, keep unlocked",
                    device.getDeviceId());
            return ReportOutcome.RECORDED;
        }
        device.setSalesLocked(true);
        device.setSalesLockReason(POWER_LOCK_REASON);
        device.setSalesLockReasonCode(POWER_LOCK_REASON_CODE);
        device.setSalesLockExpectedRecoveryAt(null);
        device.setSalesUnlockedAt(null);
        auditService.appendLog(0L, "DEVICE_AUTO_LOCK_POWER", "DEVICE", device.getDeviceId(),
                "市电断供信号到达，已自动停售（备用电池约 " + BATTERY_BUDGET_MINUTES + " 分钟）");
        log.warn("device auto sales-locked on mains outage device={} firstReport={}",
                device.getDeviceId(), firstOutageReport);
        return ReportOutcome.OUTAGE_LOCKED;
    }

    private ReportOutcome onMainsRestored(DeviceInfo device, Instant now) {
        device.setPowerSupplyStatus(STATUS_MAINS);
        device.setPowerOutageSince(null);
        if (!device.salesLockedEnabled()) {
            return ReportOutcome.RECORDED;
        }
        if (!isPowerLock(device) || Boolean.TRUE.equals(device.getSaleForbidden())) {
            // 只解电源锁：维修/人工/离线/商户锁与平台禁售不是「市电」问题，不误解。
            log.info("mains restored but lock kept device={} reasonCode={} saleForbidden={}",
                    device.getDeviceId(), device.getSalesLockReasonCode(), device.getSaleForbidden());
            return ReportOutcome.RESTORED_KEPT_LOCK;
        }
        device.setSalesLocked(false);
        device.setSalesLockReason(null);
        device.setSalesLockReasonCode(null);
        device.setSalesLockExpectedRecoveryAt(null);
        device.setSalesUnlockedAt(now);
        auditService.appendLog(0L, "DEVICE_AUTO_UNLOCK_POWER", "DEVICE", device.getDeviceId(),
                "市电恢复信号到达，电源锁自动解除恢复营业");
        log.info("device auto sales-unlocked on mains restored device={}", device.getDeviceId());
        return ReportOutcome.RESTORED_UNLOCKED;
    }

    /** 是否电源自动锁（正向白名单，与离线自愈 {@code isOfflineAutoLock} 同口径）。 */
    public static boolean isPowerLock(DeviceInfo device) {
        return device != null && device.salesLockedEnabled()
                && POWER_LOCK_REASON_CODE.equalsIgnoreCase(
                        device.getSalesLockReasonCode() == null
                                ? "" : device.getSalesLockReasonCode().trim());
    }

    /**
     * 估算电池剩余分钟；无断供信号/无起始时刻返回 null（未知）——未知绝不拦截。
     */
    public static Long estimatedBatteryRemainingMinutes(DeviceInfo device, Instant now) {
        if (device == null || !STATUS_BATTERY.equals(device.getPowerSupplyStatus())
                || device.getPowerOutageSince() == null || now == null) {
            return null;
        }
        long elapsed = Duration.between(device.getPowerOutageSince(), now).toMinutes();
        return BATTERY_BUDGET_MINUTES - Math.max(0, elapsed);
    }

    /**
     * 电池将尽判据：有断供信号且（估算剩余 &lt; 10 分钟，或直报电量 ≤ 10%）。
     * 无信号（powerSupplyStatus 为空/MAINS）恒 false——不误拦。
     */
    public static boolean isBatteryCritical(DeviceInfo device, Instant now) {
        if (device == null || !STATUS_BATTERY.equals(device.getPowerSupplyStatus())) {
            return false;
        }
        Long remaining = estimatedBatteryRemainingMinutes(device, now);
        if (remaining != null && remaining < BATTERY_CRITICAL_REMAINING_MINUTES) {
            return true;
        }
        Integer percent = device.getBatteryLevelPercent();
        return percent != null && percent <= BATTERY_CRITICAL_PERCENT;
    }

    /**
     * 开门链拦截（第二道闸）：电源锁已停售时消费者先被 salesLocked 拦下；
     * 本闸覆盖「断供中被人工解锁」等绕过情形——电池将尽时仍禁止新开门，
     * 避免取货后断电、识别无法上报、会话转争议释放预授权。无信号不拦。
     */
    public static void ensureBatteryNotCritical(DeviceInfo device, Instant now) {
        if (isBatteryCritical(device, now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "POWER_LOW: 柜机供电异常，电池电量不足，请稍后再试或换一台柜机");
        }
    }
}

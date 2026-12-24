package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceTemperatureReading;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceTemperatureReadingMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.function.Supplier;

@Service
public class DevicePresenceService {
    private static final String DEVICE_PRESENCE = "device-presence";

    /** 离线自动锁机锁因（V604 枚举）：自动解锁只认它，见 {@link #isOfflineAutoLock}。 */
    static final String OFFLINE_LOCK_REASON_CODE = "OFFLINE";
    /** 存量离线锁（reasonCode 落地前写入）的系统文案前缀，仅 code 为空时作兼容判据。 */
    static final String LEGACY_OFFLINE_LOCK_REASON_PREFIX = "离线超时自动停售";


    private static final Logger log = LoggerFactory.getLogger(DevicePresenceService.class);

    private final DeviceInfoMapper deviceRepository;
    private final DeviceTemperatureReadingMapper temperatureReadingRepository;
    private final CabinetMetrics cabinetMetrics;
    private final OpsExceptionService opsExceptionService;
    private final SystemConfigService systemConfigService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final DevicePresenceService self;
    private final ScheduledTaskService taskService;
    private final MerchantDeviceIncidentNotifyService incidentNotifyService;

    public DevicePresenceService(DeviceInfoMapper deviceRepository,
                                 DeviceTemperatureReadingMapper temperatureReadingRepository,
                                 CabinetMetrics cabinetMetrics,
                                 OpsExceptionService opsExceptionService,
                                 SystemConfigService systemConfigService,
                                 AdminAuditService auditService,
                                 DistributedLockService distributedLockService,
                                 @Lazy DevicePresenceService self,
                                 ScheduledTaskService taskService,
                                 @Lazy MerchantDeviceIncidentNotifyService incidentNotifyService) {
        this.deviceRepository = deviceRepository;
        this.temperatureReadingRepository = temperatureReadingRepository;
        this.cabinetMetrics = cabinetMetrics;
        this.opsExceptionService = opsExceptionService;
        this.systemConfigService = systemConfigService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.self = self;
        this.taskService = taskService;
        this.incidentNotifyService = incidentNotifyService;
    }

    @Transactional(readOnly = true)
    public boolean deviceExists(String deviceId) {
        return deviceId != null && !deviceId.isBlank() && deviceRepository.selectById(deviceId) != null;
    }

    @Transactional
    public void heartbeat(String deviceId) {
        self.heartbeat(deviceId, null, null);
    }

    @Transactional
    public void heartbeat(String deviceId, String appVersion, String firmwareVersion) {
        self.heartbeat(deviceId, appVersion, firmwareVersion, null);
    }

    @Transactional
    public void heartbeat(String deviceId, String appVersion, String firmwareVersion, Integer currentTempC) {
        self.heartbeat(deviceId, appVersion, firmwareVersion, currentTempC, null, null);
    }

    @Transactional
    public void heartbeat(String deviceId, String appVersion, String firmwareVersion, Integer currentTempC,
                          String imei, String boardSn) {
        runWithPresenceLock(deviceId, () -> {
            doHeartbeat(deviceId, appVersion, firmwareVersion, currentTempC, imei, boardSn);
            return null;
        });
    }

    private void doHeartbeat(String deviceId, String appVersion, String firmwareVersion, Integer currentTempC,
                             String imei, String boardSn) {
        DeviceInfo device = deviceRepository.findByIdForUpdate(deviceId).orElseGet(() -> registerUnknown(deviceId));
        bindHardwareFingerprint(device, imei, boardSn);
        boolean wasOnline = CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(device.getOnlineStatus());
        device.setOnlineStatus(CabinetConstants.DEVICE_ONLINE);
        if (!wasOnline || device.getOnlineSince() == null) {
            device.setOnlineSince(Instant.now());
        }
        if (appVersion != null && !appVersion.isBlank()) {
            device.setAppVersion(appVersion);
        }
        if (firmwareVersion != null && !firmwareVersion.isBlank()) {
            device.setFirmwareVersion(firmwareVersion);
        }
        if (currentTempC != null) {
            device.setCurrentTempC(currentTempC);
            device.setTempReportedAt(Instant.now());
            DeviceTemperatureReading reading = new DeviceTemperatureReading();
            reading.setDeviceId(deviceId);
            reading.setTempC(currentTempC);
            reading.setReportedAt(Instant.now());
            temperatureReadingRepository.save(reading);
            // 2026-11-14 拍板退役「超温告警」这条腿（原 applyTempAlert + device.temp.alert_max_c）：
            // 现役柜机（将邑）不报温度，dev 里能看到的 current_temp_c 全部来自 device-simulator 的默认值
            // ⇒ 告警的输入本身是假的，`TEMP_ABNORMAL` 只能对模拟器编造的读数报警。
            // 保留的是「设备真报了就把这条读数记下来」——自有柜 MQTT 协议仍有 current_temp_c 通道；
            // 若日后有可信温度源，按新证据把告警接回来，而不是现在留一个恒假的旋钮。
        }
        device.markHeartbeatReceived();
        deviceRepository.save(device);
        opsExceptionService.resolveSystem("DEVICE_OFFLINE", deviceId, "设备心跳恢复，已自动上线");
        // 边沿触发：离线→在线的确切时刻清除「已告警」标记，使下次再离线重新计一次告警（恢复静默）。
        if (!wasOnline) {
            safeClearIncidentAlert(deviceId, MerchantDeviceIncidentNotifyService.ALERT_DEVICE_OFFLINE);
        }
        // 已在线且未锁机时关闭滞后的「离线超时自动停售」待办（人工已解锁或从未锁机）
        if (!device.salesLockedEnabled()) {
            opsExceptionService.resolveOfflineAutoLockFault(deviceId,
                    "设备已在线且未锁机，关闭离线超时停售待办");
        }
        cabinetMetrics.refreshDeviceGauges(deviceRepository);
        log.debug("device heartbeat device={} app={} temp={}", deviceId, appVersion, currentTempC);
    }

    @Scheduled(fixedRate = 60_000, initialDelay = 20000)
    @Transactional
    public void markStaleDevicesOffline() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(DEVICE_PRESENCE, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无设备状态变更";
        try {
        // MA-390（设备 #11）：阈值改运行期可配；一次扫描只解析一次，避免同一批设备
        // 用到两个不同的 cutoff（配置在扫描途中被改会造成「前面判离线、后面判在线」）。
        long offlineAfterMinutes = offlineThresholdMinutes();
        Instant cutoff = Instant.now().minus(offlineAfterMinutes, ChronoUnit.MINUTES);
        var stale = deviceRepository.findByOnlineStatusAndUpdatedAtBefore(CabinetConstants.DEVICE_ONLINE, cutoff);
        stale.forEach(d -> runWithPresenceLock(d.getDeviceId(), () -> {
            markDeviceOffline(d.getDeviceId(), offlineAfterMinutes, cutoff);
            return null;
        }));
        int reported = reportPersistentOfflineDevices(offlineAfterMinutes);
        int locked = autoLockLongOfflineDevices();
        int unlocked = autoUnlockStableOnlineDevices();
        cabinetMetrics.refreshDeviceGauges(deviceRepository);
        summary = "标记离线 " + stale.size() + " 台，补报离线 " + reported + " 台，自动锁机 " + locked
                + " 台，稳定在线自动解锁 " + unlocked + " 台";
        } catch (Exception e) {
            failed = true;
            taskService.finish(DEVICE_PRESENCE, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(DEVICE_PRESENCE, "SUCCESS", summary, start);
            }
        }
    }

    /**
     * 将邑开门柜 WS 在线态（CB-022，2026-10-09 联调缺陷⑥）：与 MQTT 心跳相互独立的
     * 存活通道，只动 online_status/online_since/updated_at——不打 last_heartbeat_at。
     * 断开时立即置离线，异常/通知由巡检在超过阈值后补报，避免瞬时断网刷告警。
     * 开门校验 ensureDeviceOnline 查的是 device_info.online_status，离线巡检按 updated_at 判活。
     */
    public void setWsPresence(String deviceId, boolean online) {
        deviceRepository.findByIdForUpdate(deviceId).ifPresent(d -> {
            if (online) {
                d.setOnlineStatus(CabinetConstants.DEVICE_ONLINE);
                if (d.getOnlineSince() == null) {
                    d.setOnlineSince(Instant.now());
                }
            } else {
                d.setOnlineStatus("OFFLINE");
                d.setOnlineSince(null);
                d.setLastOfflineAt(Instant.now());
                // 成因（2026-10-23）：MP 默认 NOT_NULL 更新策略不把 null 上库，下方 save()
                // 后库里 online_since 仍是旧值 ⇒ 重连后 ws-online 见非空不重置，「最近上线」
                // 停留在断线前（实证 EG943322621391：断开 36 秒重连仍显示前一天）；
                // 且污染「稳定在线自动解锁」的判据（重连即视为已在线很久）。
                // 与 markDeviceOffline 的 MQTT 巡检路径同款修复：wrapper 显式写 null。
                deviceRepository.clearOnlineSince(deviceId);
            }
            d.setUpdatedAt(Instant.now());
            deviceRepository.save(d);
            if (online) {
                // 2026-10-27：WS 重连 = 存活证据，自动结案未决的「设备离线」待办。
                // 将邑柜不产生 MQTT 心跳，此前 10-22 的 DEVICE_OFFLINE 异常因「心跳恢复
                // 才结案」永远挂着——柜子明明在线，待办里仍说离线（用户实测）。
                opsExceptionService.resolveSystem("DEVICE_OFFLINE", deviceId, "设备已上线，自动结案");
                // 边沿触发：WS 上线同样清除离线「已告警」标记，下次再离线重新计一次告警。
                safeClearIncidentAlert(deviceId, MerchantDeviceIncidentNotifyService.ALERT_DEVICE_OFFLINE);
            }
        });
    }

    /**
     * 将邑信号强度落库（V363，图2 对照）：getDeviceSimInfo 上报 signalStrength 0-4。
     * 越界值静默丢弃（设备固件口径异常不该污染档案），设备不存在 no-op。
     */
    @Transactional
    public void updateSignal(String deviceId, Integer signalStrength) {
        if (signalStrength == null || signalStrength < 0 || signalStrength > 4) {
            return;
        }
        deviceRepository.findByIdForUpdate(deviceId).ifPresent(d -> {
            d.setSignalStrength(signalStrength);
            d.setSignalReportedAt(Instant.now());
            d.setUpdatedAt(Instant.now());
            deviceRepository.save(d);
        });
    }

    /**
     * 当前生效的「心跳超时判离线」分钟数（MA-390）。
     *
     * <p>0/负数/超过 {@link SystemConfigService#MAX_DEVICE_OFFLINE_THRESHOLD_MINUTES} 一律回落默认 2：
     * 阈值填 0 或极大值时「离线」永不成立 ⇒ 死机会长时间显示在线、待办与告警全不触发（fail-open）。
     * 这里刻意不做「0=不限制」解释——设备状态判定没有「不限制」这种合法语义。
     */
    private long offlineThresholdMinutes() {
        int configured = systemConfigService.getInt(
                SystemConfigService.DEVICE_OFFLINE_THRESHOLD_MINUTES,
                SystemConfigService.DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES);
        if (configured <= 0 || configured > SystemConfigService.MAX_DEVICE_OFFLINE_THRESHOLD_MINUTES) {
            log.warn("CONFIG {} = {} 非法（1-{}），按默认 {} 分钟处理",
                    SystemConfigService.DEVICE_OFFLINE_THRESHOLD_MINUTES, configured,
                    SystemConfigService.MAX_DEVICE_OFFLINE_THRESHOLD_MINUTES,
                    SystemConfigService.DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES);
            return SystemConfigService.DEFAULT_DEVICE_OFFLINE_THRESHOLD_MINUTES;
        }
        return configured;
    }

    private void markDeviceOffline(String deviceId, long offlineAfterMinutes, Instant cutoff) {
        DeviceInfo d = deviceRepository.findByIdForUpdate(deviceId).orElse(null);
        if (d == null || !CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(d.getOnlineStatus())) {
            return;
        }
        // A10：候选扫描到拿锁之间可能已收到新心跳（同锁 bump updated_at 且保持 ONLINE），
        // 锁内按同一 cutoff 重校验，避免把刚恢复的设备误标 OFFLINE 并触发 CRITICAL 告警。
        if (d.getUpdatedAt() != null && !d.getUpdatedAt().isBefore(cutoff)) {
            return;
        }
        d.setOnlineStatus("OFFLINE");
        d.setOnlineSince(null);
        d.setLastOfflineAt(Instant.now());
        deviceRepository.save(d);
        deviceRepository.clearOnlineSince(deviceId);
        opsExceptionService.report("DEVICE_OFFLINE", "CRITICAL", new OpsExceptionService.ExceptionReport.ExceptionRefs(deviceId, null, null, null), "设备离线", "连续 " + offlineAfterMinutes + " 分钟未收到心跳");
        log.info("device marked offline device={} thresholdMinutes={}", deviceId, offlineAfterMinutes);
        safeIncidentNotify(() -> incidentNotifyService.notifyDeviceOffline(deviceId,
                "连续 " + offlineAfterMinutes + " 分钟未收到心跳"));
    }

    /** WS 断开只改状态，超过阈值后由巡检补报离线异常与通知。 */
    private int reportPersistentOfflineDevices(long offlineAfterMinutes) {
        Instant cutoff = Instant.now().minus(offlineAfterMinutes, ChronoUnit.MINUTES);
        var offline = deviceRepository.findOfflineUpdatedBefore(cutoff);
        int reported = 0;
        for (DeviceInfo candidate : offline) {
            Boolean applied = runWithPresenceLock(candidate.getDeviceId(), () -> {
                DeviceInfo device = deviceRepository.findByIdForUpdate(candidate.getDeviceId()).orElse(null);
                if (device == null || !"OFFLINE".equalsIgnoreCase(device.getOnlineStatus())
                        || device.getUpdatedAt() == null || !device.getUpdatedAt().isBefore(cutoff)
                        // MA-535：与 MA-534 同根因——将邑柜走 WS 通道无 MQTT 心跳，ws-offline 会写
                        // last_offline_at 但 online_since 被清成 null ⇒ 单看「onlineSince/心跳皆空」
                        // 会把将邑柜误判为从未在线的幽灵设备而跳过补报，运维侧看不到离线告警。
                        // 判据收紧为「在线证据三字段皆空才跳过」：只跳过从未有过任何在线证据的幽灵设备
                        // （markDeviceOffline / setWsPresence 离线都会写 last_offline_at），有离线证据=曾经在线，纳入补报。
                        || (device.getOnlineSince() == null && device.getLastHeartbeatAt() == null
                                && device.getLastOfflineAt() == null)) {
                    return false;
                }
                String detail = device.getLastHeartbeatAt() == null
                        ? "连续 " + offlineAfterMinutes + " 分钟未收到 WS 心跳"
                        : "连续 " + offlineAfterMinutes + " 分钟未收到心跳";
                opsExceptionService.report("DEVICE_OFFLINE", "CRITICAL",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(device.getDeviceId(), null, null, null),
                        "设备离线", detail);
                safeIncidentNotify(() -> incidentNotifyService.notifyDeviceOffline(device.getDeviceId(), detail));
                return true;
            });
            if (Boolean.TRUE.equals(applied)) {
                reported++;
            }
        }
        return reported;
    }

    /** 离线超过配置分钟数后自动锁机停售（需运营手动解锁）。返回本次锁机台数。 */
    private int autoLockLongOfflineDevices() {
        int lockAfterMinutes = systemConfigService.getInt(
                SystemConfigService.DEVICE_OFFLINE_AUTO_LOCK_MINUTES, 10);
        if (lockAfterMinutes <= 0) {
            return 0;
        }
        int graceMinutes = systemConfigService.getInt(
                SystemConfigService.DEVICE_OFFLINE_MANUAL_UNLOCK_GRACE_MINUTES, 45);
        Instant now = Instant.now();
        Instant lockCutoff = now.minus(lockAfterMinutes, ChronoUnit.MINUTES);
        Instant graceCutoff = graceMinutes > 0 ? now.minus(graceMinutes, ChronoUnit.MINUTES) : null;
        int locked = 0;
        for (DeviceInfo candidate : deviceRepository.findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse(
                "OFFLINE", lockCutoff)) {
            Boolean applied = runWithDeviceSalesLock(candidate.getDeviceId(), () -> {
                DeviceInfo d = deviceRepository.findByIdForUpdate(candidate.getDeviceId()).orElse(null);
                if (d == null || d.salesLockedEnabled()) {
                    return false;
                }
                // 与 markDeviceOffline 同族 TOCTOU：候选到拿锁之间若已恢复在线或刚有心跳，不得误锁机
                if (!"OFFLINE".equalsIgnoreCase(d.getOnlineStatus())
                        || d.getUpdatedAt() == null || !d.getUpdatedAt().isBefore(lockCutoff)) {
                    return false;
                }
                // MA-534：只跳过「从未有过任何在线证据」的设备（V263 初衷：防刚注册未联调的
                // 幽灵设备被误锁）。判据从单看 last_heartbeat_at 收紧为心跳/WS 离线证据皆空：
                // 将邑柜走 WS 通道无 MQTT 心跳，但 ws-offline 会写 last_offline_at，属「曾经在线」，
                // 应纳入离线超时停售；否则将邑柜离线永不锁机、上线也无从触发自动复机。
                if (d.getLastHeartbeatAt() == null && d.getLastOfflineAt() == null) {
                    log.debug("skip auto-lock never-online device={}", d.getDeviceId());
                    return false;
                }
                if (graceCutoff != null
                        && d.getSalesUnlockedAt() != null
                        && d.getSalesUnlockedAt().isAfter(graceCutoff)) {
                    log.debug("skip auto-lock within unlock grace device={} unlockedAt={}",
                            d.getDeviceId(), d.getSalesUnlockedAt());
                    return false;
                }
                d.setSalesLocked(true);
                d.setSalesLockReason("离线超时自动停售（超 " + lockAfterMinutes + " 分钟）");
                // 离线自愈判据单源：reasonCode=OFFLINE 是「稳定在线自动解锁」唯一认的系统锁因
                // （维修 MAINTENANCE/人工 MANUAL/生命周期 LIFECYCLE 永不自动解）。
                d.setSalesLockReasonCode(OFFLINE_LOCK_REASON_CODE);
                d.setSalesLockExpectedRecoveryAt(null);
                d.setSalesUnlockedAt(null);
                deviceRepository.save(d);
                deviceRepository.clearSalesUnlockedAt(d.getDeviceId());
                deviceRepository.clearSalesLockExpectedRecoveryAt(d.getDeviceId());
                opsExceptionService.report("DEVICE_FAULT", "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(d.getDeviceId(), null, null, null),
                        OpsExceptionService.OFFLINE_AUTO_LOCK_TITLE,
                        "设备离线超过 " + lockAfterMinutes + " 分钟，已自动锁机（故障码：离线超时）");
                auditService.appendLog(0L, "DEVICE_AUTO_LOCK_OFFLINE", "DEVICE", d.getDeviceId(),
                        "离线超过 " + lockAfterMinutes + " 分钟，已自动锁机停售");
                log.info("device auto sales-locked after offline device={} minutes={}",
                        d.getDeviceId(), lockAfterMinutes);
                String lockReason = "离线超时自动停售（超 " + lockAfterMinutes + " 分钟）";
                safeIncidentNotify(() -> incidentNotifyService.notifySalesLocked(d.getDeviceId(), lockReason));
                return true;
            });
            if (Boolean.TRUE.equals(applied)) {
                locked++;
            }
        }
        return locked;
    }

    /**
     * 是否「离线自动锁」——自动解锁的唯一放行判据（正向白名单，fail-closed）：
     * reasonCode=OFFLINE；或存量锁 code 为空且文案为系统离线锁前缀。
     * MAINTENANCE/MANUAL/LIFECYCLE 及商户/策略等其它锁一律不认，新增锁因忘了归类
     * 表现为「解不开」（可见）而非误解（静默越权）。
     */
    static boolean isOfflineAutoLock(DeviceInfo d) {
        if (d == null || !d.salesLockedEnabled()) {
            return false;
        }
        String code = d.getSalesLockReasonCode();
        if (code != null && !code.isBlank()) {
            return OFFLINE_LOCK_REASON_CODE.equalsIgnoreCase(code.trim());
        }
        String reason = d.getSalesLockReason();
        return reason != null && reason.trim().startsWith(LEGACY_OFFLINE_LOCK_REASON_PREFIX);
    }

    /**
     * 稳定在线自动解锁（离线自愈）：离线锁柜机恢复在线且连续稳定达到配置分钟数
     * （默认 5，{@code device.offline.auto_unlock_stable_minutes}）后自动恢复营业。
     * <p>抖动抑制：判据是 {@code onlineSince}（离线→在线边沿写入、离线即清）距今的时长，
     * 期间任何一次离线都会清掉 onlineSince 重新计时，闪断重连不会误解。
     * <p>只解离线锁（{@link #isOfflineAutoLock}）；平台禁售（saleForbidden）与非投放
     * 生命周期（INBOUND/RETURNING/RETIRED 等）不解——那两类不是「离线」问题。
     * 返回本次解锁台数。
     */
    int autoUnlockStableOnlineDevices() {
        if (!systemConfigService.getBoolean(
                SystemConfigService.DEVICE_STABLE_ONLINE_AUTO_UNLOCK_ENABLED, true)) {
            return 0;
        }
        int stableMinutes = systemConfigService.getInt(
                SystemConfigService.DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES,
                SystemConfigService.DEFAULT_DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES);
        if (stableMinutes <= 0) {
            // 0/负数不解释为「立即解锁」：抖动抑制被关掉等于闪断即复机，回落默认 5。
            log.warn("CONFIG {} = {} 非法（须 >0），按默认 {} 分钟处理",
                    SystemConfigService.DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES, stableMinutes,
                    SystemConfigService.DEFAULT_DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES);
            stableMinutes = SystemConfigService.DEFAULT_DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES;
        }
        final int stable = stableMinutes;
        Instant cutoff = Instant.now().minus(stable, ChronoUnit.MINUTES);
        int unlocked = 0;
        for (DeviceInfo candidate : deviceRepository
                .findByOnlineStatusAndSalesLockedTrueAndOnlineSinceBefore(
                        CabinetConstants.DEVICE_ONLINE, cutoff, 500)) {
            Boolean applied = runWithDeviceSalesLock(candidate.getDeviceId(), () -> {
                DeviceInfo d = deviceRepository.findByIdForUpdate(candidate.getDeviceId()).orElse(null);
                // 锁内复读：候选到拿锁之间可能又离线（onlineSince 已清/重置）、被人工改锁因
                // 或被平台禁售，任一成立都不得自动解锁。
                if (d == null || !isOfflineAutoLock(d)
                        || !CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(d.getOnlineStatus())
                        || d.getOnlineSince() == null || d.getOnlineSince().isAfter(cutoff)
                        || Boolean.TRUE.equals(d.getSaleForbidden())
                        || !isDeployedLifecycle(d.getLifecycleStatus())) {
                    return false;
                }
                d.setSalesLocked(false);
                d.setSalesLockReason(null);
                d.setSalesLockReasonCode(null);
                d.setSalesLockExpectedRecoveryAt(null);
                d.setSalesUnlockedAt(Instant.now());
                deviceRepository.save(d);
                // updateById 跳 null：显式清锁因文案与枚举，防残留与 sales_locked=false 自相矛盾。
                deviceRepository.clearSalesLockReason(d.getDeviceId());
                deviceRepository.clearSalesLockMeta(d.getDeviceId());
                opsExceptionService.resolveOfflineAutoLockFault(d.getDeviceId(),
                        "设备稳定在线满 " + stable + " 分钟，自动解锁恢复营业");
                auditService.appendLog(0L, "DEVICE_AUTO_UNLOCK_STABLE_ONLINE", "DEVICE", d.getDeviceId(),
                        "稳定在线满 " + stable + " 分钟，离线锁自动解除");
                log.info("device auto sales-unlocked after stable online device={} minutes={}",
                        d.getDeviceId(), stable);
                safeClearIncidentAlert(d.getDeviceId(),
                        MerchantDeviceIncidentNotifyService.ALERT_SALES_LOCKED);
                return true;
            });
            if (Boolean.TRUE.equals(applied)) {
                unlocked++;
            }
        }
        return unlocked;
    }

    /** 投放态判据：null 为历史行按 DEPLOYED 处理（与 DeviceAssetService.normalizeLifecycle 同口径）。 */
    private static boolean isDeployedLifecycle(String lifecycleStatus) {
        return lifecycleStatus == null || lifecycleStatus.isBlank()
                || "DEPLOYED".equalsIgnoreCase(lifecycleStatus.trim());
    }

    private DeviceInfo registerUnknown(String deviceId) {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId(deviceId);
        device.setDeviceName(deviceId);
        device.setDeviceType("AI_CABINET_V1");
        device.setOnlineStatus(CabinetConstants.DEVICE_ONLINE);
        device.setOnlineSince(Instant.now());
        device.setLifecycleStatus("INBOUND");
        device.setSalesLocked(false);
        return deviceRepository.save(device);
    }

    private void bindHardwareFingerprint(DeviceInfo device, String imei, String boardSn) {
        String fingerprint = firstNonBlank(trimToNull(imei), trimToNull(boardSn));
        if (fingerprint == null) {
            return;
        }
        deviceRepository.findByImei(fingerprint).ifPresent(other -> {
            if (!other.getDeviceId().equals(device.getDeviceId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "硬件指纹已绑定设备 " + other.getDeviceId());
            }
        });
        if (device.getImei() == null || device.getImei().isBlank()) {
            device.setImei(fingerprint);
            log.info("device hardware bound device={} fingerprint={}", device.getDeviceId(), fingerprint);
        } else if (!fingerprint.equals(device.getImei())) {
            log.warn("device hardware fingerprint mismatch device={} stored={} reported={}",
                    device.getDeviceId(), device.getImei(), fingerprint);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstNonBlank(String first, String second) {
        return first != null ? first : second;
    }

    private void safeIncidentNotify(Runnable action) {
        if (incidentNotifyService == null || action == null) {
            return;
        }
        try {
            action.run();
        } catch (Exception ex) {
            log.warn("device incident notify failed", ex);
        }
    }

    /** 恢复时清除事件「已告警」标记（失败只记日志，不抛）。incidentNotifyService 为 null 时静默跳过。 */
    private void safeClearIncidentAlert(String deviceId, String alertType) {
        if (incidentNotifyService == null) {
            return;
        }
        try {
            incidentNotifyService.clearIncidentAlert(deviceId, alertType);
        } catch (Exception ex) {
            log.warn("device incident clear failed device={} type={}", deviceId, alertType, ex);
        }
    }

    static String devicePresenceLockKey(String deviceId) {
        return "device:presence:" + deviceId;
    }

    private <T> T runWithPresenceLock(String deviceId, Supplier<T> action) {
        return runWithLock(devicePresenceLockKey(deviceId), action);
    }

    private <T> T runWithDeviceSalesLock(String deviceId, Supplier<T> action) {
        return runWithLock(DeviceSalesLockService.deviceSalesLockKey(deviceId), action);
    }

    private <T> T runWithLock(String lockKey, Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备在线状态处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }
}

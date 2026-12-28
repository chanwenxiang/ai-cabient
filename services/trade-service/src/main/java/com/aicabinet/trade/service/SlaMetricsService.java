package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.SlaMetricsDto;
import com.aicabinet.common.dto.SlaRealtimeDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.SlaDailySnapshot;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SlaDailySnapshotMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

@Service
public class SlaMetricsService {
    private static final String SLA_SNAPSHOT = "sla-snapshot";


    private static final Logger log = LoggerFactory.getLogger(SlaMetricsService.class);

    private static final List<SessionState> DOOR_SUCCESS_STATES =
            List.of(SessionState.COMPLETED, SessionState.DISPUTED);

    private final ShoppingSessionMapper sessionRepository;
    private final DeviceInfoMapper deviceRepository;
    private final SlaDailySnapshotMapper snapshotRepository;
    private final MerchantScopeService merchantScopeService;
    private final DisputeTicketMapper disputeRepository;
    private final DisputeSlaService disputeSlaService;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final SlaMetricsService self;
    private final ScheduledTaskService taskService;

    public SlaMetricsService(ShoppingSessionMapper sessionRepository,
                             DeviceInfoMapper deviceRepository,
                             SlaDailySnapshotMapper snapshotRepository,
                             MerchantScopeService merchantScopeService,
                             DisputeTicketMapper disputeRepository,
                             DisputeSlaService disputeSlaService,
                             DistributedLockService distributedLockService,
                             @Lazy SlaMetricsService self,
                             ScheduledTaskService taskService) {
        this.sessionRepository = sessionRepository;
        this.deviceRepository = deviceRepository;
        this.snapshotRepository = snapshotRepository;
        this.merchantScopeService = merchantScopeService;
        this.disputeRepository = disputeRepository;
        this.disputeSlaService = disputeSlaService;
        this.distributedLockService = distributedLockService;
        this.self = self;
        this.taskService = taskService;
    }

    @Transactional(readOnly = true)
    public SlaMetricsDto current(Long operatorId) {
        SlaRealtimeDto realtime = self.realtimeMetrics(operatorId);
        // 在线率与工作台 KPI 对齐：仅投放柜（#194/#198）；商户范围操作员只计本域，
        // 此前上方卡片恒为全站数、与下方范围版实时混排且泄漏全站规模
        Set<String> scoped = merchantScopeService.allowedDeviceIds(operatorId);
        DeviceCounts deployed = scoped == null ? countDeployedOnline()
                : countDeployedOnline(merchantScopeService.allowedDevices(operatorId));
        boolean isScoped = scoped != null;
        int currentOnline = deployed.online();
        int deviceTotal = deployed.total();
        return snapshotRepository.findFirstByOrderBySnapshotDateDesc()
                .map(s -> {
                    int snapPeak = s.getDeviceOnlinePeak();
                    // OBS-011：峰值至少不低于当前在线；范围版快照峰值是全站口径，不得混入（可大于本域总数）
                    int peak = isScoped ? currentOnline : Math.max(snapPeak, currentOnline);
                    // 在线率/设备总数一律用当前投放口径（快照里可能仍含历史入库柜）；
                    // 批次3 去假值：无投放柜/无尝试/无时长样本一律 null（未统计），禁止假 0。
                    // 历史快照行可能已落假 0：尝试=0 时成功率按未知处理，不回放假值。
                    Double onlineRate = deviceTotal == 0 ? null
                            : (double) currentOnline / deviceTotal;
                    Double doorRate = s.getDoorOpenAttempts() > 0 && s.getDoorSuccessRate() != null
                            ? s.getDoorSuccessRate().doubleValue() : null;
                    return new SlaMetricsDto(
                            s.getSnapshotDate(),
                            s.getDoorOpenAttempts(),
                            s.getDoorOpenSuccess(),
                            doorRate,
                            s.getDoorOpenAttempts() > 0 ? s.getAvgRecognizeMs() : null,
                            s.getDoorOpenAttempts() > 0 ? s.getP95RecognizeMs() : null,
                            deviceTotal,
                            peak,
                            onlineRate,
                            realtime,
                            com.aicabinet.common.dto.ReportBasis.DEPLOYED_POINT_IN_TIME_ONLINE,
                            Instant.now()
                    );
                })
                .orElseGet(() -> new SlaMetricsDto(
                        // 无快照：日期/尝试/成功/率/时长未知（null），只报当前投放与在线峰值实测；
                        // 尝试/成功回 0 会与「快照日确实 0 次」不可区分（假 0/0）
                        null, null, null, null, null, null,
                        deviceTotal, currentOnline, realtime.deviceOnlineRateNow(), realtime,
                        com.aicabinet.common.dto.ReportBasis.DEPLOYED_POINT_IN_TIME_ONLINE,
                        Instant.now()
                ));
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    @Transactional
    public void snapshotDaily() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(SLA_SNAPSHOT, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无 SLA 快照";
        try {
            LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
            SlaDailySnapshot snap = self.buildSnapshot(yesterday);
            if (!persistSnapshot(yesterday, snap)) {
                // 锁忙未落库此前仍报 SUCCESS「已写入」=假成功，快照缺口无人知
                throw new IllegalStateException("SLA 快照锁忙未写入 " + yesterday);
            }
            summary = "已写入 " + yesterday + " SLA 快照，开门成功 "
                    + snap.getDoorOpenSuccess() + "/" + snap.getDoorOpenAttempts();
        } catch (Exception e) {
            failed = true;
            taskService.finish(SLA_SNAPSHOT, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(SLA_SNAPSHOT, "SUCCESS", summary, start);
            }
        }
    }

    @Transactional
    public SlaDailySnapshot buildSnapshot(LocalDate date) {
        ZoneId zone = ScheduleZones.ZONE;
        Instant start = date.atStartOfDay(zone).toInstant();
        Instant end = date.plusDays(1).atStartOfDay(zone).toInstant();

        int attempts = (int) sessionRepository.countCreatedBetween(start, end);
        int success = (int) sessionRepository.countCreatedBetweenAndStateIn(start, end, DOOR_SUCCESS_STATES);
        // 批次3 去假值：无样本的率/均值落 null（未知），禁止落假 0 供日后回放
        Long avgMs = attempts > 0 ? sessionRepository.avgDoorOpenMsBetween(start, end) : null;
        Long p95 = attempts > 0 ? sessionRepository.p95DoorOpenMsBetween(start, end) : null;

        DeviceCounts deployed = countDeployedOnline();
        SlaDailySnapshot snap = new SlaDailySnapshot();
        snap.setSnapshotDate(date);
        snap.setDoorOpenAttempts(attempts);
        snap.setDoorOpenSuccess(success);
        snap.setDoorSuccessRate(attempts > 0 ? (float) success / attempts : null);
        snap.setAvgRecognizeMs(avgMs);
        snap.setP95RecognizeMs(p95);
        snap.setDeviceTotal(deployed.total());
        snap.setDeviceOnlinePeak(deployed.online());
        // 时点在线率（快照时刻），非时长加权可用率；无投放柜为 null
        snap.setDeviceOnlineRate(deployed.total() == 0 ? null
                : (float) deployed.online() / deployed.total());
        return snap;
    }

    static String slaSnapshotDailyLockKey(LocalDate date) {
        return "sla:snapshot:daily:" + date;
    }

    private boolean persistSnapshot(LocalDate date, SlaDailySnapshot snap) {
        if (!distributedLockService.tryLock(slaSnapshotDailyLockKey(date), 60, 5)) {
            log.warn("sla snapshot lock busy date={}", date);
            return false;
        }
        try {
            SlaDailySnapshot row = snapshotRepository.findByIdForUpdate(date).orElseGet(() -> {
                SlaDailySnapshot fresh = new SlaDailySnapshot();
                fresh.setSnapshotDate(date);
                return fresh;
            });
            row.setDoorOpenAttempts(snap.getDoorOpenAttempts());
            row.setDoorOpenSuccess(snap.getDoorOpenSuccess());
            row.setDoorSuccessRate(snap.getDoorSuccessRate());
            row.setAvgRecognizeMs(snap.getAvgRecognizeMs());
            row.setP95RecognizeMs(snap.getP95RecognizeMs());
            row.setDeviceTotal(snap.getDeviceTotal());
            row.setDeviceOnlinePeak(snap.getDeviceOnlinePeak());
            row.setDeviceOnlineRate(snap.getDeviceOnlineRate());
            row.setCreatedAt(Instant.now());
            if (snapshotRepository.selectById(date) == null) {
                snapshotRepository.insert(row);
            } else {
                // updateById 跳 null：重算为无样本(null)时旧率/旧时长会残留成假值，显式整行 set
                snapshotRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<SlaDailySnapshot>lambdaUpdate()
                        .eq(SlaDailySnapshot::getSnapshotDate, date)
                        .set(SlaDailySnapshot::getDoorOpenAttempts, row.getDoorOpenAttempts())
                        .set(SlaDailySnapshot::getDoorOpenSuccess, row.getDoorOpenSuccess())
                        .set(SlaDailySnapshot::getDoorSuccessRate, row.getDoorSuccessRate())
                        .set(SlaDailySnapshot::getAvgRecognizeMs, row.getAvgRecognizeMs())
                        .set(SlaDailySnapshot::getP95RecognizeMs, row.getP95RecognizeMs())
                        .set(SlaDailySnapshot::getDeviceTotal, row.getDeviceTotal())
                        .set(SlaDailySnapshot::getDeviceOnlinePeak, row.getDeviceOnlinePeak())
                        .set(SlaDailySnapshot::getDeviceOnlineRate, row.getDeviceOnlineRate())
                        .set(SlaDailySnapshot::getCreatedAt, row.getCreatedAt()));
            }
            return true;
        } finally {
            distributedLockService.unlock(slaSnapshotDailyLockKey(date));
        }
    }

    @Transactional(readOnly = true)
    public SlaRealtimeDto realtimeMetrics() {
        return computeRealtime(null, null);
    }

    @Transactional(readOnly = true)
    public SlaRealtimeDto realtimeMetrics(Long operatorId) {
        Set<String> scopedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            // 设备范围为空 → 无可统计样本：率与均值一律 null（未统计），禁止假 0；
            // 前端以 null 渲染为「未统计/—」，避免零数据被误读为 0% 成功率。
            return new SlaRealtimeDto(null, null, null, 0, 0, 0, null);
        }
        List<DeviceInfo> devices = scopedDevices == null
                ? null
                : merchantScopeService.allowedDevices(operatorId);
        return computeRealtime(scopedDevices, devices);
    }

    private SlaRealtimeDto computeRealtime(Set<String> scopedDevices, List<DeviceInfo> scopedDeviceList) {
        Instant since24h = Instant.now().minus(24, ChronoUnit.HOURS);

        long attempts;
        long success;
        Long avg;
        if (scopedDevices == null) {
            attempts = sessionRepository.countByCreatedAtAfter(since24h);
            success = sessionRepository.countCreatedAfterAndStateIn(since24h, DOOR_SUCCESS_STATES);
            avg = sessionRepository.avgDoorOpenMsCreatedAfter(since24h);
        } else {
            attempts = sessionRepository.countByDeviceIdInAndCreatedAtAfter(scopedDevices, since24h);
            success = sessionRepository.countCreatedAfterAndStateInForDevices(
                    since24h, DOOR_SUCCESS_STATES, scopedDevices);
            avg = sessionRepository.avgDoorOpenMsCreatedAfterForDevices(since24h, scopedDevices);
        }
        if (attempts == 0) {
            avg = null; // 无样本均值未知，禁止假 0ms
        }

        // OBS-011：无开门尝试时返回 null，避免 0/0 被展示成 100% 或硬凑 0%
        Double doorRate = attempts > 0 ? (double) success / attempts : null;

        long online;
        long totalDevices;
        if (scopedDeviceList != null) {
            List<DeviceInfo> deployedOnly = scopedDeviceList.stream()
                    .filter(SlaMetricsService::isDeployedDevice)
                    .toList();
            totalDevices = deployedOnly.size();
            online = deployedOnly.stream()
                    .filter(d -> CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(d.getOnlineStatus()))
                    .count();
        } else {
            DeviceCounts deployed = countDeployedOnline();
            totalDevices = deployed.total();
            online = deployed.online();
        }
        // 投放柜时点在线率；无投放柜为 null（未统计），非 0% 可用
        Double onlineRate = totalDevices == 0 ? null : (double) online / totalDevices;

        // 争议开放/逾期与开门/在线同范围：商户范围操作员只看本域设备工单，
        // 原全局计数会与同页范围指标混排误导。已解决/达标率暂无范围版查询，
        // 仍为全站口径，前端标签已明示（待拍板是否补范围版 SQL）。
        long disputeOpen = scopedDevices == null
                ? disputeRepository.countByStatus("OPEN")
                : disputeRepository.countOpenByDeviceIds(scopedDevices);
        long disputeOverdue = disputeSlaService.countOverdue(scopedDevices);
        long disputeResolved24h = disputeRepository.countResolvedSince(since24h);
        Double disputeSlaCompliance = disputeSlaService.slaComplianceRate24h();

        return new SlaRealtimeDto(doorRate, avg, onlineRate, disputeOpen, disputeOverdue,
                disputeResolved24h, disputeSlaCompliance);
    }

    private record DeviceCounts(int total, int online) {}

    private DeviceCounts countDeployedOnline(List<DeviceInfo> devices) {
        List<DeviceInfo> deployed = devices.stream()
                .filter(SlaMetricsService::isDeployedDevice)
                .toList();
        int online = (int) deployed.stream()
                .filter(d -> CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(d.getOnlineStatus()))
                .count();
        return new DeviceCounts(deployed.size(), online);
    }

    private DeviceCounts countDeployedOnline() {
        List<DeviceInfo> deployed = deviceRepository.findAllOrderByDeviceIdAsc().stream()
                .filter(SlaMetricsService::isDeployedDevice)
                .toList();
        int online = (int) deployed.stream()
                .filter(d -> CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(d.getOnlineStatus()))
                .count();
        return new DeviceCounts(deployed.size(), online);
    }

    /** 与工作台设备 KPI 一致：仅投放柜。 */
    static boolean isDeployedDevice(DeviceInfo device) {
        return OpsWorkbenchQueryService.isDeployedDevice(device);
    }

}

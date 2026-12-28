package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 异常卡 SLA 扫描（V620 路B，每 15 分钟）：
 * <ul>
 *   <li>临期提醒：距 SLA 截止 ≤ 配置分钟数且未提醒过 → 告警一次并落 sla_reminder_at；</li>
 *   <li>超时升级：已过截止且未升级 → severity 升一级（保留 sla_started_at/created_at 与原截止，
 *       不重置违约事实），告警并落 sla_escalated_at，只升一次；</li>
 *   <li>周期催办：超时后每配置小时催办一次（last_reminded_at 节流）；</li>
 *   <li>积压告警：未关闭数超阈值 → 聚合告警（同进程内按催办间隔节流，防刷）；</li>
 *   <li>低级摘要：MEDIUM/LOW 且从未告警的卡按类型聚合一条摘要并标记 last_alerted_at
 *       （仅 DIGEST 模式；OFF 不发也不标记，切回 DIGEST 后仍可补发）。</li>
 * </ul>
 * 逐卡独立事务、逐条 catch，单卡失败不回滚整批（同 DisputeSlaScheduler 范式）。
 */
@Service
public class OpsExceptionSlaScheduler {

    private static final Logger log = LoggerFactory.getLogger(OpsExceptionSlaScheduler.class);
    private static final String TASK = "ops-exception-sla";
    private static final int SCAN_BATCH = 500;

    private final OpsExceptionMapper repository;
    private final OpsAlertDispatcher alertDispatcher;
    private final SystemConfigService systemConfigService;
    private final ScheduledTaskService taskService;
    private final OpsExceptionSlaScheduler self;
    /** 积压告警节流（进程内；多实例最多每间隔各发一条，extra 带 dedupKey 供渠道侧去重）。 */
    private volatile Instant lastBacklogAlertAt;

    public OpsExceptionSlaScheduler(OpsExceptionMapper repository,
                                    OpsAlertDispatcher alertDispatcher,
                                    SystemConfigService systemConfigService,
                                    ScheduledTaskService taskService,
                                    @Lazy OpsExceptionSlaScheduler self) {
        this.repository = repository;
        this.alertDispatcher = alertDispatcher;
        this.systemConfigService = systemConfigService;
        this.taskService = taskService;
        this.self = self != null ? self : this;
    }

    @Scheduled(fixedRate = 900_000)
    public void scan() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK, 600)) {
            return;
        }
        int failures = 0;
        String summary;
        try {
            Instant now = Instant.now();
            List<OpsException> open = repository.findOpenForSlaScan(SCAN_BATCH);
            int reminded = 0;
            int escalated = 0;
            int chased = 0;
            for (OpsException item : open) {
                try {
                    ScanOutcome outcome = self.scanOne(item.getExceptionId(), now);
                    reminded += outcome.reminded();
                    escalated += outcome.escalated();
                    chased += outcome.chased();
                } catch (Exception one) {
                    failures++;
                    log.error("ops exception sla scan failed id={}", item.getExceptionId(), one);
                }
            }
            int digest = self.flushLowSeverityDigest(now);
            boolean backlog = checkBacklog(now);
            summary = "扫描 " + open.size() + " 张，临期提醒 " + reminded
                    + "，超时升级 " + escalated + "，催办 " + chased
                    + "，摘要 " + digest + "，积压告警 " + backlog
                    + (failures > 0 ? "，failures=" + failures : "");
            taskService.finish(TASK,
                    failures > 0 ? ScheduledTaskService.RESULT_FAILED
                            : ScheduledTaskService.RESULT_SUCCESS,
                    summary, start);
        } catch (Exception e) {
            taskService.finish(TASK, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        }
    }

    /** 单卡扫描事务体（经 self 代理）。判定抽为纯函数 {@link #decide} 便于单测。 */
    @Transactional
    public ScanOutcome scanOne(String exceptionId, Instant now) {
        OpsException item = repository.findByIdForUpdate(exceptionId).orElse(null);
        if (item == null || !("OPEN".equals(item.getStatus())
                || "PROCESSING".equals(item.getStatus()))
                || Boolean.TRUE.equals(item.getArchived())) {
            return ScanOutcome.NONE;
        }
        int reminderMinutes = Math.max(0, systemConfigService.getInt(
                SystemConfigService.OPS_EXCEPTION_SLA_REMINDER_MINUTES, 60));
        int chaseHours = Math.max(1, systemConfigService.getInt(
                SystemConfigService.OPS_EXCEPTION_SLA_REMIND_INTERVAL_HOURS, 4));
        Decision decision = decide(item, now, reminderMinutes, chaseHours);
        boolean dirty = false;
        boolean remindedSent = false;
        boolean chasedSent = false;
        // 提醒/催办时间戳只在真外发时落：告警开关关/渠道未配时此前也标记已提醒，
        // 之后配好渠道也不会补发，等于提醒被静默吞掉。
        if (decision.remind() && alert("OPS_EXCEPTION_SLA_REMINDER", item, "SLA 临期提醒")) {
            item.setSlaReminderAt(now);
            dirty = true;
            remindedSent = true;
        }
        if (decision.escalate()) {
            OpsExceptionSeverity from = OpsExceptionSeverity.normalize(item.getSeverity());
            item.setSeverity(from.escalated().name());
            item.setSlaEscalatedAt(now);
            dirty = true;
            if (alert("OPS_EXCEPTION_SLA_ESCALATED", item,
                    "SLA 超时升级 " + from.name() + "→" + item.getSeverity())) {
                item.setLastRemindedAt(now);
            }
        } else if (decision.chase()
                && alert("OPS_EXCEPTION_SLA_CHASE", item, "SLA 超时催办")) {
            item.setLastRemindedAt(now);
            dirty = true;
            chasedSent = true;
        }
        if (dirty) {
            repository.save(item);
        }
        return new ScanOutcome(remindedSent ? 1 : 0,
                decision.escalate() ? 1 : 0, chasedSent ? 1 : 0);
    }

    /** 纯判定：临期（未提醒）/ 超时升级（未升级）/ 周期催办（已升级且距上次催办 ≥ 间隔）。 */
    static Decision decide(OpsException item, Instant now, int reminderMinutes, int chaseHours) {
        Instant due = item.getSlaDueAt();
        if (due == null) {
            return Decision.NONE;
        }
        boolean overdue = !due.isAfter(now);
        boolean remind = !overdue && item.getSlaReminderAt() == null
                && !due.isAfter(now.plus(reminderMinutes, ChronoUnit.MINUTES));
        boolean escalate = overdue && item.getSlaEscalatedAt() == null;
        boolean chase = overdue && !escalate && (item.getLastRemindedAt() == null
                || !item.getLastRemindedAt().plus(chaseHours, ChronoUnit.HOURS).isAfter(now));
        return new Decision(remind, escalate, chase);
    }

    /** MEDIUM/LOW 摘要聚合（DIGEST 模式）：一条消息汇总并标记，返回纳入张数。 */
    @Transactional
    public int flushLowSeverityDigest(Instant now) {
        String mode = systemConfigService.getValue(
                SystemConfigService.OPS_EXCEPTION_ALERT_LOW_MODE, "DIGEST");
        if (!"DIGEST".equalsIgnoreCase(mode == null ? "" : mode.trim())) {
            return 0;
        }
        if (!systemConfigService.getBoolean(SystemConfigService.OPS_EXCEPTION_ALERT_ENABLED, true)) {
            return 0;
        }
        if (!channelReady()) {
            // 渠道未配时不标记 lastAlertedAt，配好后仍可补发摘要
            return 0;
        }
        List<OpsException> pending = repository.findOpenUnalertedLowSeverity(SCAN_BATCH);
        if (pending.isEmpty()) {
            return 0;
        }
        Map<String, Long> byType = pending.stream().collect(Collectors.groupingBy(
                i -> i.getExceptionType() + "/" + i.getSeverity(), Collectors.counting()));
        String message = byType.entrySet().stream()
                .map(e -> e.getKey() + " ×" + e.getValue())
                .collect(Collectors.joining("，"))
                + (pending.size() >= SCAN_BATCH
                        ? "（单批上限 " + SCAN_BATCH + " 张，可能还有未纳入摘要的卡）" : "");
        for (OpsException item : pending) {
            item.setLastAlertedAt(now);
            repository.save(item);
        }
        alertDispatcher.sendAfterCommit("OPS_EXCEPTION_DIGEST",
                "【异常卡摘要】新增 " + pending.size() + " 张 MEDIUM/LOW 异常",
                message, Map.of("dedupKey", "ops-exception-digest:" + now.toEpochMilli() / 900_000));
        return pending.size();
    }

    private boolean checkBacklog(Instant now) {
        int threshold = systemConfigService.getInt(
                SystemConfigService.OPS_EXCEPTION_BACKLOG_THRESHOLD, 100);
        if (threshold <= 0) {
            return false;
        }
        long open = repository.countOpen();
        if (open <= threshold) {
            return false;
        }
        int chaseHours = Math.max(1, systemConfigService.getInt(
                SystemConfigService.OPS_EXCEPTION_SLA_REMIND_INTERVAL_HOURS, 4));
        if (lastBacklogAlertAt != null
                && lastBacklogAlertAt.plus(chaseHours, ChronoUnit.HOURS).isAfter(now)) {
            return false;
        }
        if (!channelReady()) {
            return false;
        }
        lastBacklogAlertAt = now;
        alertDispatcher.sendAfterCommit("OPS_EXCEPTION_BACKLOG",
                "【异常卡积压】未关闭 " + open + " 张，超过阈值 " + threshold,
                "请到运营台异常中心处理积压（优先 CRITICAL/HIGH 与已超时卡）。",
                Map.of("dedupKey", "ops-exception-backlog", "openCount", open));
        return true;
    }

    private boolean channelReady() {
        OpsAlertDispatcher.ChannelStatus status = alertDispatcher.channelStatus();
        return status == null || status.anyConfigured();
    }

    private boolean alert(String type, OpsException item, String label) {
        if (!systemConfigService.getBoolean(SystemConfigService.OPS_EXCEPTION_ALERT_ENABLED, true)
                || !channelReady()) {
            return false;
        }
        alertDispatcher.sendAfterCommit(type,
                "【" + label + "】" + item.getTitle(),
                "类型=" + item.getExceptionType() + " 严重度=" + item.getSeverity()
                        + " 异常ID=" + item.getExceptionId()
                        + " SLA起点=" + item.getSlaStartedAt() + " SLA截止=" + item.getSlaDueAt()
                        + " 出现次数=" + item.getOccurrenceCount(),
                Map.of("dedupKey", String.valueOf(item.getDedupKey()),
                        "exceptionId", item.getExceptionId()));
        return true;
    }

    record Decision(boolean remind, boolean escalate, boolean chase) {
        static final Decision NONE = new Decision(false, false, false);
    }

    record ScanOutcome(int reminded, int escalated, int chased) {
        static final ScanOutcome NONE = new ScanOutcome(0, 0, 0);
    }
}

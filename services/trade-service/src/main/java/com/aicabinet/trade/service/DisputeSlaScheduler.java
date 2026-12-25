package com.aicabinet.trade.service;

import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.support.CustomerServicePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
public class DisputeSlaScheduler {
    private static final String DISPUTE_SLA = "dispute-sla";


    private static final Logger log = LoggerFactory.getLogger(DisputeSlaScheduler.class);
    private static final int SCAN_BATCH = 500;

    private final DisputeSlaProperties disputeSlaProperties;
    private final DisputeTicketMapper disputeRepository;
    private final DisputeSlaAlertService alertService;
    private final ScheduledTaskService taskService;
    private final SystemConfigService systemConfigService;
    /**
     * 经 Spring 代理调用本类的逐工单事务方法（2026-12-15 审查：清扫范式残留）。
     *
     * <p>清扫循环**不再**带方法级 {@code @Transactional}：共享一个事务时，任一张工单抛错
     * 会把前面已提醒/已落标记的工单一起回滚，整批下一轮重演。
     */
    private final DisputeSlaScheduler self;

    public DisputeSlaScheduler(DisputeSlaProperties disputeSlaProperties,
                                 DisputeTicketMapper disputeRepository,
                                 DisputeSlaAlertService alertService,
                                 ScheduledTaskService taskService,
                                 SystemConfigService systemConfigService,
                                 @Lazy DisputeSlaScheduler self) {
        this.disputeSlaProperties = disputeSlaProperties;
        this.disputeRepository = disputeRepository;
        this.alertService = alertService;
        this.taskService = taskService;
        this.systemConfigService = systemConfigService;
        this.self = self != null ? self : this;
    }

    @Scheduled(fixedRate = 900_000)
    public void checkDisputeSla() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(DISPUTE_SLA, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "争议 SLA 扫描未启用";
        int failures = 0;
        try {
        if (!disputeSlaProperties.schedulerEnabled()) {
            summary = "争议 SLA 调度未启用";
            return;
        }
        Instant now = Instant.now();
        Instant reminderThreshold = now.plus(
                systemConfigService.getInt(SystemConfigService.DISPUTE_SLA_REMINDER_HOURS,
                        disputeSlaProperties.reminderHoursBefore()),
                ChronoUnit.HOURS);

        List<DisputeTicket> openTickets = disputeRepository.findOpenNeedingSlaScan(SCAN_BATCH);
        int reminders = 0;
        int overdue = 0;
        for (DisputeTicket ticket : openTickets) {
            // 逐工单独立事务 + 逐条 catch：单张失败不得回滚整批。
            try {
                SlaScanResult result = self.scanOneTicket(ticket, now, reminderThreshold);
                reminders += result.reminders();
                overdue += result.overdue();
            } catch (Exception one) {
                failures++;
                log.error("dispute sla scan failed ticket={}", ticket.getTicketId(), one);
            }
        }
        // V625：等待时长优先级升级（≥24h 至少 P1，≥48h P0）+ RESOLVED 超期自动 CLOSED
        int escalated = 0;
        for (DisputeTicket ticket : disputeRepository.findOpenForPriorityEscalation(
                now.minus(24, ChronoUnit.HOURS), SCAN_BATCH)) {
            try {
                if (self.escalateOneTicket(ticket, now)) {
                    escalated++;
                }
            } catch (Exception one) {
                failures++;
                log.error("dispute priority escalation failed ticket={}", ticket.getTicketId(), one);
            }
        }
        int autoClosed = self.autoCloseResolved(now);
        summary = "扫描 " + openTickets.size() + " 张，提醒 " + reminders + "，逾期 " + overdue
                + "，优先级升级 " + escalated + "，自动关闭 " + autoClosed;
        if (failures > 0) {
            summary += ", failures=" + failures;
        }
        if (reminders > 0 || overdue > 0) {
            log.info("dispute sla scan reminders={} overdue={} scanned={}", reminders, overdue, openTickets.size());
        }
        } catch (Exception e) {
            failed = true;
            taskService.finish(DISPUTE_SLA, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(DISPUTE_SLA,
                        failures > 0 ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS,
                        summary, start);
            }
        }
    }

    /** 单张工单的 SLA 扫描事务体：必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public SlaScanResult scanOneTicket(DisputeTicket ticket, Instant now, Instant reminderThreshold) {
        SlaScanResult result = processTicketSla(ticket, now, reminderThreshold);
        if (result.dirty()) {
            // 🔴 只写 SLA 三列：整实体 save 会把并发读到的旧 status 写回去，
            // 踩掉同时段的结案（2026-10-01 dev 实测踩掉 dispute-auto-waive 的 RESOLVED）
            disputeRepository.updateSlaMarkers(ticket.getTicketId(),
                    ticket.getSlaDueAt(), ticket.getSlaReminderAt(), ticket.getSlaAlertedAt());
        }
        return result;
    }

    /** V625 等待升级单张事务体：只写 priority/sla_due_at 两列，CAS 限定仍 OPEN。 */
    @Transactional
    public boolean escalateOneTicket(DisputeTicket ticket, Instant now) {
        String escalated = CustomerServicePolicy.escalateByWaiting(
                ticket.getPriority(), ticket.getCreatedAt(), now);
        if (escalated.equals(CustomerServicePolicy.normalizePriority(ticket.getPriority()))) {
            return false;
        }
        int updated = disputeRepository.update(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<DisputeTicket>lambdaUpdate()
                        .eq(DisputeTicket::getTicketId, ticket.getTicketId())
                        .eq(DisputeTicket::getStatus, "OPEN")
                        .set(DisputeTicket::getPriority, escalated)
                        .set(DisputeTicket::getSlaDueAt,
                                CustomerServicePolicy.slaDueAt(escalated, ticket.getCreatedAt())));
        return updated > 0;
    }

    /** V625 RESOLVED 超 N 天（默认 7，cs.dispute.auto_close_days）自动 CLOSED，使录像可删。 */
    @Transactional
    public int autoCloseResolved(Instant now) {
        int days = systemConfigService.getPositiveLimit(
                SystemConfigService.CS_DISPUTE_AUTO_CLOSE_DAYS, 7);
        int closed = disputeRepository.closeResolvedBefore(now.minus(days, ChronoUnit.DAYS), now);
        if (closed > 0) {
            log.info("dispute auto-closed resolved>{}d count={}", days, closed);
        }
        return closed;
    }

    SlaScanResult processTicketSla(DisputeTicket ticket, Instant now, Instant reminderThreshold) {
        boolean dirty = false;
        int reminders = 0;
        int overdue = 0;
        if (ticket.getSlaDueAt() == null) {
            // V625 统一分档 P0 4h/P1 24h/P2 48h/P3 72h（旧 dispute.sla.hours 不再决定截止）
            ticket.setSlaDueAt(CustomerServicePolicy.slaDueAt(
                    ticket.getPriority(), ticket.getCreatedAt()));
            dirty = true;
        }
        // H37：仅发送成功（至少一个渠道成功）才落 SLA 标记；失败时本轮不标记，下轮扫描重试
        if (ticket.getSlaReminderAt() == null
                && !ticket.getSlaDueAt().isAfter(reminderThreshold)
                && ticket.getSlaDueAt().isAfter(now)) {
            if (alertService.trySendReminder(ticket)) {
                ticket.setSlaReminderAt(now);
                dirty = true;
                reminders = 1;
            } else {
                log.error("dispute sla reminder dispatch failed, will retry ticket={}", ticket.getTicketId());
            }
        }
        if (ticket.getSlaAlertedAt() == null && !ticket.getSlaDueAt().isAfter(now)) {
            if (alertService.trySendOverdue(ticket)) {
                ticket.setSlaAlertedAt(now);
                dirty = true;
                overdue = 1;
            } else {
                log.error("dispute sla overdue dispatch failed, will retry ticket={}", ticket.getTicketId());
            }
        }
        return new SlaScanResult(dirty, reminders, overdue);
    }

    record SlaScanResult(boolean dirty, int reminders, int overdue) {}
}

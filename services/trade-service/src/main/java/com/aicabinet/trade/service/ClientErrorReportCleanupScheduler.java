package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * 前端异常聚合保留期清理（V597）：每日删 last_seen_at 超 90 天的行。
 * 多实例互斥走既有 {@link ScheduledTaskService} 任务锁（同 outbox 调度口径）。
 */
@Service
public class ClientErrorReportCleanupScheduler {

    private static final Logger log =
            LoggerFactory.getLogger(ClientErrorReportCleanupScheduler.class);
    private static final String TASK_KEY = "client-error-report-cleanup";

    private final ClientErrorReportService reportService;
    private final ScheduledTaskService taskService;

    public ClientErrorReportCleanupScheduler(ClientErrorReportService reportService,
                                             ScheduledTaskService taskService) {
        this.reportService = reportService;
        this.taskService = taskService;
    }

    @Scheduled(cron = "${aicabinet.client-error.cleanup-cron:0 30 4 * * *}",
            zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void cleanup() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 300)) {
            return;
        }
        try {
            int deleted = reportService.purgeExpired(Instant.now());
            taskService.finish(TASK_KEY, "SUCCESS",
                    "前端异常聚合清理 " + deleted + " 行（保留 90 天）", start);
        } catch (Exception e) {
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("client-error report cleanup failed", e);
        }
    }
}

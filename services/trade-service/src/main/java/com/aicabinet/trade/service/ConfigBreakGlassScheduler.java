package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 危险配置破窗延迟生效扫描（V639）：每分钟扫到期 BREAK_GLASS_PENDING 单并生效。
 * Spring 常驻（同 device-event-outbox-retry 先例）：延迟窗口只有 1 小时，
 * 不进 XXL 托管以免调度中心停摆时破窗单永不生效；多实例互斥走
 * {@link ScheduledTaskService} 任务锁，单单生效本身还有 CAS 兜底。
 */
@Service
public class ConfigBreakGlassScheduler {

    private static final Logger log = LoggerFactory.getLogger(ConfigBreakGlassScheduler.class);
    private static final String TASK_KEY = "config-break-glass-apply";

    private final SystemConfigChangeReviewService reviewService;
    private final ScheduledTaskService taskService;

    public ConfigBreakGlassScheduler(SystemConfigChangeReviewService reviewService,
                                     ScheduledTaskService taskService) {
        this.reviewService = reviewService;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.config-break-glass.scan-delay-ms:60000}")
    public void applyDue() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 300)) {
            return;
        }
        boolean failed = false;
        try {
            int applied = reviewService.applyDueBreakGlass();
            taskService.finish(TASK_KEY, "SUCCESS",
                    applied == 0 ? "破窗待生效单无到期" : "破窗延迟生效 " + applied + " 单", start);
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("config break-glass apply scan failed", e);
        } finally {
            if (failed) {
                log.warn("config break-glass apply scan round failed; next round retries");
            }
        }
    }
}

package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * 活动日折扣额熔断调度：默认每 10 分钟扫描 ACTIVE 的 SKU 定价活动。
 * 多实例互斥走既有 {@link ScheduledTaskService} 任务锁；种子行随 V619 落库。
 */
@Service
public class PromotionDailyDiscountCircuitScheduler {

    private static final Logger log = LoggerFactory.getLogger(PromotionDailyDiscountCircuitScheduler.class);
    static final String TASK_KEY = "promotion-daily-discount-circuit";

    private final PromotionDailyDiscountCircuitService circuitService;
    private final ScheduledTaskService taskService;

    public PromotionDailyDiscountCircuitScheduler(PromotionDailyDiscountCircuitService circuitService,
                                                  ScheduledTaskService taskService) {
        this.circuitService = circuitService;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.promotion.daily-discount-circuit-ms:600000}",
            initialDelayString = "${aicabinet.promotion.daily-discount-circuit-initial-ms:180000}")
    public void scan() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "活动日折扣熔断扫描完成";
        try {
            PromotionDailyDiscountCircuitService.Result result = circuitService.runOnce(Instant.now());
            summary = "活动日折扣熔断：评估 " + result.evaluated() + " 个活动，自动暂停 "
                    + result.paused() + " 个，阈值 " + result.capCents() + " 分";
            if (result.paused() > 0) {
                log.warn(summary);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            log.error("promotion daily discount circuit failed", e);
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_SUCCESS, summary, start);
            }
        }
    }
}

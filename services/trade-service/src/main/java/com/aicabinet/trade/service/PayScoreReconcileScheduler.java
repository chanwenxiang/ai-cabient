package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/** 支付分查单对账调度（V611 种子 payscore-order-reconcile）：每 5 分钟补偿 UNKNOWN/超时 USER_PAYING。 */
@Service
public class PayScoreReconcileScheduler {

    private static final Logger log = LoggerFactory.getLogger(PayScoreReconcileScheduler.class);
    private static final String TASK_KEY = "payscore-order-reconcile";

    private final PayScoreReconcileService reconcileService;
    private final ScheduledTaskService taskService;

    public PayScoreReconcileScheduler(PayScoreReconcileService reconcileService,
                                      ScheduledTaskService taskService) {
        this.reconcileService = reconcileService;
        this.taskService = taskService;
    }

    @Scheduled(cron = "${aicabinet.payscore.reconcile-cron:0 */5 * * * *}", zone = "${aicabinet.schedule.zone:Asia/Shanghai}") 
    public void reconcile() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 300)) {
            return;
        }
        try {
            int handled = reconcileService.reconcileOnce(Instant.now());
            taskService.finish(TASK_KEY, "SUCCESS", "支付分查单对账 " + handled + " 张", start);
        } catch (Exception e) {
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("payscore reconcile failed", e);
        }
    }
}

package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RechargeOrderScheduler {
    private static final String RECHARGE_CANCEL = "recharge-cancel";


    private static final Logger log = LoggerFactory.getLogger(RechargeOrderScheduler.class);

    private final PaymentService paymentService;
    private final ScheduledTaskService taskService;

    public RechargeOrderScheduler(PaymentService paymentService,
                                  ScheduledTaskService taskService) {
        this.paymentService = paymentService;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.recharge.auto-cancel-interval-ms:300000}", initialDelay = 120_000)
    public void autoCancelExpired() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(RECHARGE_CANCEL, 600)) {
            return;
        }
        boolean failed = false;
        boolean partial = false;
        String summary = "本次无超时充值单";
        try {
            PaymentService.AutoCancelResult result = paymentService.autoCancelExpiredPending();
            int n = result.cancelled();
            summary = n <= 0 ? "本次无超时充值单" : "取消超时充值单 " + n + " 笔";
            if (result.failed() > 0) {
                // 2026-12-15 审查 P2：有单处理失败 ⇒ 仍有超期单挂着，任务不能记 SUCCESS
                partial = true;
                summary = summary + "，失败 " + result.failed() + " 笔（仍 PENDING，下轮轮转重扫）";
            }
            if (n > 0) {
                log.info("recharge auto-cancel finished count={}", n);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(RECHARGE_CANCEL, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            log.warn("recharge auto-cancel failed", e);
        } finally {
            if (!failed) {
                taskService.finish(RECHARGE_CANCEL,
                        partial ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS,
                        summary, start);
            }
        }
    }
}

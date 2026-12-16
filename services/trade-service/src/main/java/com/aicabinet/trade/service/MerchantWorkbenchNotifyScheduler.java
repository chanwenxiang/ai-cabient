package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MerchantWorkbenchNotifyScheduler {
    private static final String MERCHANT_NOTIFY = "merchant-notify";


    private static final Logger log = LoggerFactory.getLogger(MerchantWorkbenchNotifyScheduler.class);

    private final MerchantNotifyService merchantNotifyService;
    private final ScheduledTaskService taskService;

    public MerchantWorkbenchNotifyScheduler(MerchantNotifyService merchantNotifyService,
                                            ScheduledTaskService taskService) {
        this.merchantNotifyService = merchantNotifyService;
        this.taskService = taskService;
    }

    /** 每 15 分钟检查一次商户待办并推送订阅消息（已绑定微信且开启偏好） */
    @Scheduled(fixedRate = 900_000, initialDelay = 120_000)
    public void pushWorkbenchAlerts() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(MERCHANT_NOTIFY, 600)) {
            return;
        }
        boolean failed = false;
        boolean partial = false;
        String summary = "本次无商户待办推送";
        try {
            MerchantNotifyService.DispatchResult result = merchantNotifyService.dispatchWorkbenchAlerts();
            int sent = result.sent();
            summary = sent <= 0 ? "本次无商户待办推送" : "推送商户待办 " + sent + " 条";
            if (result.failed() > 0) {
                // 2026-12-15 审查 P3：逐用户失败只 warn ⇒ 调度台恒绿，失败被掩盖
                partial = true;
                summary = summary + "，失败 " + result.failed() + " 个用户（下一轮重试）";
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(MERCHANT_NOTIFY, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            log.warn("merchant workbench notify scheduler failed", e);
        } finally {
            if (!failed) {
                taskService.finish(MERCHANT_NOTIFY,
                        partial ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS,
                        summary, start);
            }
        }
    }
}

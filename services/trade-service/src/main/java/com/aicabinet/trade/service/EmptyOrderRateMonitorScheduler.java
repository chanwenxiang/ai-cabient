package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 柜机空单率监控定时入口（2026-12-24 拍板）：
 * {@link ScheduledTaskService#tryBegin}（启停开关 + 分布式锁 + 看护记录），
 * XXL 托管（2026-12-24 落码自审 A3 七处接线）。任务登记行见 V599 种子（纯告警、不动库存/资金，默认启用）。
 */
@Service
public class EmptyOrderRateMonitorScheduler {

    private static final Logger log = LoggerFactory.getLogger(EmptyOrderRateMonitorScheduler.class);
    static final String TASK_KEY = "empty-order-rate-monitor";

    private final EmptyOrderRateMonitorService service;
    private final ScheduledTaskService taskService;

    public EmptyOrderRateMonitorScheduler(EmptyOrderRateMonitorService service,
                                          ScheduledTaskService taskService) {
        this.service = service;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.empty-order-rate.monitor-ms:3600000}",
            initialDelayString = "${aicabinet.empty-order-rate.monitor-initial-ms:180000}")
    public void monitorEmptyOrderRate() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无柜机空单率异常";
        try {
            EmptyOrderRateMonitorService.Result result = service.runOnce();
            summary = "空单率评估 " + result.evaluatedDevices() + " 柜日，告警 "
                    + result.alertedDevices() + " 柜日";
            if (result.alertedDevices() > 0) {
                log.warn("empty order rate monitor result: {}", summary);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("empty order rate monitor job failed", e);
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, "SUCCESS", summary, start);
            }
        }
    }
}

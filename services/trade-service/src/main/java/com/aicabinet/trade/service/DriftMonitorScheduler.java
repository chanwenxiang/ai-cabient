package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 漂移监控定时入口（V614）：ScheduledTaskService.tryBegin（启停 + 分布式锁 + 看护记录），
 * XXL 托管（2026-12-24 落码自审 A3 七处接线），任务种子见 V614。
 */
@Service
public class DriftMonitorScheduler {

    private static final Logger log = LoggerFactory.getLogger(DriftMonitorScheduler.class);
    static final String TASK_KEY = "recognition-drift-monitor";

    private final DriftMonitorService service;
    private final ScheduledTaskService taskService;

    public DriftMonitorScheduler(DriftMonitorService service, ScheduledTaskService taskService) {
        this.service = service;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.drift-monitor.monitor-ms:3600000}",
            initialDelayString = "${aicabinet.drift-monitor.monitor-initial-ms:240000}")
    public void monitorDrift() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无漂移异常";
        try {
            DriftMonitorService.Result result = service.runOnce();
            summary = "漂移评估柜日 " + result.evaluatedDevices() + "，SKU柜日 "
                    + result.evaluatedSkus() + "，告警 " + result.alerted();
            if (result.alerted() > 0) {
                log.warn("drift monitor result: {}", summary);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("drift monitor job failed", e);
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, "SUCCESS", summary, start);
            }
        }
    }
}

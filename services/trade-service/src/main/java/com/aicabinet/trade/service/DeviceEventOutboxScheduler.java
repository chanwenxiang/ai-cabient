package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 设备事件 outbox 定时投递（V596）。间隔默认 15s：识别类须赶在 gateway 300s CLOSE
 * watchdog 转 DISPUTED 前送达，退避节奏见 {@link DeviceEventOutboxService#backoff}。
 * 多实例互斥走既有 {@link ScheduledTaskService} 任务锁（同通知 outbox 调度口径）。
 */
@Service
public class DeviceEventOutboxScheduler {

    private static final Logger log = LoggerFactory.getLogger(DeviceEventOutboxScheduler.class);
    private static final String TASK_KEY = "device-event-outbox-retry";

    private final DeviceEventOutboxService outboxService;
    private final ScheduledTaskService taskService;

    public DeviceEventOutboxScheduler(DeviceEventOutboxService outboxService,
                                      ScheduledTaskService taskService) {
        this.outboxService = outboxService;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.device-event-outbox.retry-delay-ms:15000}")
    public void retry() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 300)) {
            return;
        }
        boolean failed = false;
        try {
            int sent = outboxService.dispatchDue();
            taskService.finish(TASK_KEY, "SUCCESS",
                    sent == 0 ? "设备事件 outbox 无待办" : "设备事件 outbox 投递 " + sent + " 条", start);
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("device-event outbox retry failed", e);
        } finally {
            if (failed) {
                log.warn("device-event outbox retry round failed; next round retries");
            }
        }
    }
}

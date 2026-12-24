package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * P0 事件告警补报巡检（V626）：每 5 分钟重试未送达的离线/停售告警，
 * 并对未确认超阈事件走短信兜底。多实例安全靠台账 CAS 认领
 * （claimAttempt / claimSms），任务锁只做启停开关 + 看护记录 + 单实例收敛。
 * XXL 托管（见 XxlJobManagedTasks 七处接线）；种子行见 V629。
 */
@Service
public class MerchantIncidentAlertScheduler {

    private static final Logger log = LoggerFactory.getLogger(MerchantIncidentAlertScheduler.class);
    static final String TASK_KEY = "merchant-incident-alert-retry";

    private final MerchantDeviceIncidentNotifyService incidentNotifyService;
    private final ScheduledTaskService taskService;

    @Autowired
    public MerchantIncidentAlertScheduler(MerchantDeviceIncidentNotifyService incidentNotifyService,
                                          ScheduledTaskService taskService) {
        this.incidentNotifyService = incidentNotifyService;
        this.taskService = taskService;
    }

    /** 单测直构入口（无任务锁/看护记录）；生产走 Spring 构造器。 */
    MerchantIncidentAlertScheduler(MerchantDeviceIncidentNotifyService incidentNotifyService) {
        this(incidentNotifyService, null);
    }

    @Scheduled(fixedRate = 300_000, initialDelay = 60_000)
    public void retryUnacked() {
        long start = System.nanoTime();
        if (taskService != null && !taskService.tryBegin(TASK_KEY, 300)) {
            return;
        }
        try {
            int actions = incidentNotifyService.retryUnackedIncidents();
            if (actions > 0) {
                log.info("incident alert retry actions={}", actions);
            }
            if (taskService != null) {
                taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_SUCCESS,
                        "P0事件告警补报动作 " + actions + " 个", start);
            }
        } catch (Exception e) {
            if (taskService != null) {
                taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            }
            log.warn("incident alert retry scan failed", e);
        }
    }
}

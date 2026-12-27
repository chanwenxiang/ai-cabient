package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * V612 每日扫描供应商证照：到期前 30 天/宽限期内/已失效均落异常卡（dedup 去重）。
 * XXL 托管（见 XxlJobManagedTasks 七处接线）；种子行见 V629。
 */
@Service
public class SupplierCredentialAlertScheduler {

    private static final Logger log = LoggerFactory.getLogger(SupplierCredentialAlertScheduler.class);
    static final String TASK_KEY = "supplier-credential-alert";

    private final SupplierCredentialService credentialService;
    private final ScheduledTaskService taskService;

    @Autowired
    public SupplierCredentialAlertScheduler(SupplierCredentialService credentialService,
                                            ScheduledTaskService taskService) {
        this.credentialService = credentialService;
        this.taskService = taskService;
    }

    /** 单测直构入口（无任务锁/看护记录）；生产走 Spring 构造器。 */
    SupplierCredentialAlertScheduler(SupplierCredentialService credentialService) {
        this(credentialService, null);
    }

    @Scheduled(cron = "0 30 8 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}") 
    public void scanDaily() {
        long start = System.nanoTime();
        if (taskService != null && !taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        try {
            int warned = credentialService.scanAll();
            if (warned > 0) {
                log.info("supplier credential scan warned={}", warned);
            }
            if (taskService != null) {
                taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_SUCCESS,
                        "供应商证照扫描告警 " + warned + " 张", start);
            }
        } catch (Exception e) {
            if (taskService != null) {
                taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            }
            log.warn("supplier credential scan failed", e);
        }
    }
}

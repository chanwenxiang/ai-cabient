package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * C10 调拨在途超时扫描：每小时查发运超 72h 未结清在途，落异常卡（种子见 V617）。
 *
 * <p>入口刻意不开事务：扫描本体 {@code WarehouseTransferService.scanOverdueInTransit}
 * 自带 @Transactional，看护记录 {@code ScheduledTaskService.finish} 为 REQUIRES_NEW
 * 独立提交。若入口再套 @Transactional，SUCCESS 看护记录会先于扫描事务提交而落库
 * （扫描提交失败时台账误报成功），且长事务横跨取锁/扫描白占连接。</p>
 */
@Service
public class WarehouseTransferInTransitScheduler {
    private static final String TASK_KEY = "transfer-in-transit-overdue";
    private static final Logger log = LoggerFactory.getLogger(WarehouseTransferInTransitScheduler.class);

    private final WarehouseTransferService transferService;
    private final ScheduledTaskService taskService;

    public WarehouseTransferInTransitScheduler(WarehouseTransferService transferService,
                                               ScheduledTaskService taskService) {
        this.transferService = transferService;
        this.taskService = taskService;
    }

    @Scheduled(fixedRate = 3_600_000)
    public void scanOverdue() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无在途超时";
        try {
            int hit = transferService.scanOverdueInTransit();
            summary = hit <= 0 ? "本次无在途超时" : "在途超时 " + hit + " 行已落异常卡";
            if (hit > 0) {
                log.warn("transfer in-transit overdue rows={}", hit);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, "SUCCESS", summary, start);
            }
        }
    }
}

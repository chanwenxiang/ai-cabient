package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.PrepOrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 备货单终态补偿（CB-104 / V568 / V569，2026-12-15 第二轮审查）。
 *
 * <p>正常收口在补货任务完成的事务内由 {@code ReplenishmentService.markPrepOrderCompleted} 完成
 * （按 task_id CAS，失败只 WARN，避免把「任务已完成」判成失败）。但那次 WARN 之后事务照样提交：
 * 任务 COMPLETED、单据停在 LOCKED，而 LOCKED 仍在汇总/拣货清单里 ⇒ 这笔会永久重复计数。
 *
 * <p>这里按同一判据做兜底巡检（一条 UPDATE…FROM，不是 N 次回查）：
 * 「关联补货任务已 COMPLETED 且单据仍 LOCKED」⇒ 收口为 COMPLETED。
 * 覆盖两种漂移：①上述回写失败；②V568 回填之后才完成的任务因故没回写。
 */
@Component
public class PrepOrderCompletionSweeper {

    private static final Logger log = LoggerFactory.getLogger(PrepOrderCompletionSweeper.class);
    static final String TASK_KEY = "prep-order-completion-sweep";

    private final PrepOrderMapper prepOrderMapper;
    private final ScheduledTaskService taskService;

    public PrepOrderCompletionSweeper(PrepOrderMapper prepOrderMapper, ScheduledTaskService taskService) {
        this.prepOrderMapper = prepOrderMapper;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.prep-order.completion-sweep-ms:600000}",
            initialDelayString = "${aicabinet.prep-order.completion-sweep-initial-ms:120000}")
    public void sweep() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 300)) {
            return;
        }
        boolean failed = false;
        String summary = "无待收口的备货单";
        try {
            int rows = prepOrderMapper.markCompletedByFinishedTasks();
            if (rows > 0) {
                summary = "补偿收口备货单 " + rows + " 张";
                log.warn("备货单终态补偿收口 {} 张（说明有完成链路回写失败或历史漂移）", rows);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("prep order completion sweep failed", e);
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, "SUCCESS", summary, start);
            }
        }
    }
}

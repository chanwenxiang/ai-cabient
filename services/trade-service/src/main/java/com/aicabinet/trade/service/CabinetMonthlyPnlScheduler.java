package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 单柜 P&amp;L 连续 3 月为负预警调度：每日 02:30（Asia/Shanghai）以最近完整月为终点评估。
 * 每日跑而非每月跑，是为了租金账单/分账迟到落账后能补开卡、数据修正后能自动关卡；
 * 同柜去重与恢复关卡在 CabinetMonthlyPnlService 内复用运营异常卡机制，不会刷屏。
 *
 * <p>scheduled_task 种子行已随 V610 落库（2026-12-24 迁移收口）。</p>
 */
@Service
public class CabinetMonthlyPnlScheduler {

    private static final Logger log = LoggerFactory.getLogger(CabinetMonthlyPnlScheduler.class);
    private static final String TASK_KEY = "cabinet-monthly-pnl-negative-streak";

    private final CabinetMonthlyPnlService pnlService;
    private final ScheduledTaskService taskService;

    public CabinetMonthlyPnlScheduler(CabinetMonthlyPnlService pnlService,
                                      ScheduledTaskService taskService) {
        this.pnlService = pnlService;
        this.taskService = taskService;
    }

    // R19-B：zone 走统一占位（此前硬编码，改 aicabinet.schedule.zone 时本任务不跟随）
    @Scheduled(cron = "0 30 2 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void scan() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 1800)) {
            return;
        }
        try {
            var month = CabinetMonthlyPnlService.lastCompleteMonth();
            var result = pnlService.evaluateNegativeStreakAlerts(month);
            String summary = "month=" + month + " 检查柜机 " + result.devicesChecked()
                    + "，连续负月预警 " + result.alertsOpen() + "，恢复关卡 " + result.alertsResolved();
            log.info("cabinet monthly pnl streak scan {}", summary);
            taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_SUCCESS, summary, start);
        } catch (Exception e) {
            taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        }
    }
}

package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * N-001（测试计划 §21）定时入口：过期批次自动报废 + 配套告警。
 *
 * <p><b>默认停用</b>：V573 种子行 {@code enabled = FALSE}（同 refund-retry / V376 先例），
 * {@link ScheduledTaskService#tryBegin} 遇到 disabled 直接 recordSkip 返回 false；
 * 运营台「定时任务」可一键启用（{@code PUT /api/v2/ops/admin/scheduled-tasks/{taskKey}/enabled}）
 * 或「立即执行」。</p>
 *
 * <p><b>为什么留在 Spring 常驻、不进 XXL KEYS</b>：与 {@code prep-order-completion-sweep} /
 * {@code refund-retry} 先例一致 —— 任务体自带 tryBegin/finish（启停开关 + 分布式锁 + 看护记录），
 * 不进 XXL 托管清单则无需调度中心配套接线，也不存在「让位给 XXL 后停跑」的风险。</p>
 */
@Service
public class ExpiryAutoWriteOffScheduler {

    private static final Logger log = LoggerFactory.getLogger(ExpiryAutoWriteOffScheduler.class);
    static final String TASK_KEY = "expiry-auto-writeoff";

    private final ExpiryAutoWriteOffService service;
    private final ScheduledTaskService taskService;

    public ExpiryAutoWriteOffScheduler(ExpiryAutoWriteOffService service,
                                       ScheduledTaskService taskService) {
        this.service = service;
        this.taskService = taskService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.expiry.auto-writeoff-ms:3600000}",
            initialDelayString = "${aicabinet.expiry.auto-writeoff-initial-ms:120000}")
    public void expireWriteOff() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无过期待报废批次";
        try {
            ExpiryAutoWriteOffService.Result result = service.runOnce();
            summary = "过期自动报废 " + result.writtenOff() + " 批，跳过 " + result.skipped()
                    + " 批，失败 " + result.failed() + " 批；超期下架告警 "
                    + result.overdueTasks() + " 条，无批次效期 " + result.untrackedSkus()
                    + " 项（本轮新增自动停售 " + result.untrackedStopped() + " 项）";
            if (result.failed() > 0) {
                failed = true;
                taskService.finish(TASK_KEY, "FAILED", summary, start);
            } else if (result.writtenOff() > 0 || result.overdueTasks() > 0 || result.untrackedSkus() > 0) {
                log.warn("expiry auto write-off result: {}", summary);
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(TASK_KEY, "FAILED", e.getMessage(), start);
            log.error("expiry auto write-off job failed", e);
        } finally {
            if (!failed) {
                taskService.finish(TASK_KEY, "SUCCESS", summary, start);
            }
        }
    }
}

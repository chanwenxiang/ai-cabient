package com.aicabinet.trade.service;

import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.ReconciliationProperties;
import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

@Component
public class ReconciliationScheduler {
    private static final String RECONCILIATION = "reconciliation";
    /** 提现 PAYING 超时兜底扫描任务 key（H38）。 */
    private static final String WITHDRAW_PAYING_TIMEOUT = "withdraw-paying-timeout";
    /** 备付不足/NOT_ENOUGH 提现单恢复重试。 */
    private static final String WITHDRAW_FUNDING_RETRY = "withdraw-funding-retry";

    private static final Logger log = LoggerFactory.getLogger(ReconciliationScheduler.class);

    private final ReconciliationService reconciliationService;
    private final ReconciliationProperties properties;
    private final ScheduledTaskService taskService;
    private final WeChatRefundReconciler weChatRefundReconciler;
    private final MerchantWithdrawService merchantWithdrawService;
    private final LineWithdrawService lineWithdrawService;
    private final PlatformFundBillReconciler platformFundBillReconciler;

    public ReconciliationScheduler(ReconciliationService reconciliationService,
                                   ReconciliationProperties properties,
                                   ScheduledTaskService taskService,
                                   WeChatRefundReconciler weChatRefundReconciler,
                                   MerchantWithdrawService merchantWithdrawService,
                                   LineWithdrawService lineWithdrawService,
                                   PlatformFundBillReconciler platformFundBillReconciler) {
        this.reconciliationService = reconciliationService;
        this.properties = properties;
        this.taskService = taskService;
        this.weChatRefundReconciler = weChatRefundReconciler;
        this.merchantWithdrawService = merchantWithdrawService;
        this.lineWithdrawService = lineWithdrawService;
        this.platformFundBillReconciler = platformFundBillReconciler;
    }

    /**
     * 支付宝可用性判据（可选注入）。
     *
     * <p>走 setter 而非构造参数：本类构造器被现有单测直接 {@code new}，加参数会波及测试桩
     * （同 {@code ReconciliationService#setOpsExceptionService} 的理由）。</p>
     */
    private AlipayProperties alipayProperties;

    @Autowired(required = false)
    public void setAlipayProperties(AlipayProperties alipayProperties) {
        this.alipayProperties = alipayProperties;
    }

    // 2026-11-23 实证：01:30 拉「昨天」的微信 tradebill 会 500（账单次日 9 点后才生成）。
    // 主跑改 10:30；14:30 再跑一次作为失败重试（runDaily 按 (date,channel) 幂等，重跑只更新主行）。
    @Scheduled(
            cron = "${aicabinet.reconciliation.scheduled-cron:0 30 10,14 * * *}",
            zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void runDailyReconciliation() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(RECONCILIATION, 1800)) {
            return;
        }
        boolean failed = false;
        // F1（收敛计划 2026-11-17）：「开关关掉」与「真跑成功」必须落成不同结果。
        // 此前两者都写 SUCCESS，运营台看起来对账每天正常，实际一笔都没对 —— 而它恰恰是
        // 「渠道已扣、本地未记」的唯一日级收口点。结果串改成 SKIPPED 后，运营台/看护能区分；
        // 注意仍走 finish（推进 last_run_at），因为这是**运维有意关闭**，不是停摆，不该报 OVERDUE。
        String summary = "对账调度未启用";
        if (!properties.scheduledEnabled()) {
            summary = "对账调度未启用（aicabinet.reconciliation.scheduled-enabled=false）—— 当日未执行任何对账";
            log.warn("scheduled reconciliation is disabled by config: {}", summary);
            taskService.finish(RECONCILIATION, "SKIPPED", summary, start);
            return;
        }
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        try {
            var dto = reconciliationService.runDaily(null, yesterday, "WECHAT");
            summary = "对账 " + yesterday + " 完成，匹配 " + dto.matchedCount()
                    + " 笔，未匹配 " + dto.unmatchedCount() + " 笔，状态 " + dto.status();
            var fundBill = platformFundBillReconciler.reconcile(yesterday);
            summary += "；运营账户资金账单：" + fundBill.message();
            log.info("scheduled reconciliation completed for date={}", yesterday);
        } catch (Exception e) {
            failed = true;
            summary = "对账失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            log.error("scheduled reconciliation failed", e);
        }
        // 支付宝独立 try/catch：微信那条已先跑完并各自落库，支付宝失败不得回滚或跳过微信侧后续步骤；
        // 失败只写进 summary + 置整体 failed，未配置/未启用则跳过（不抛异常把任务打成 FAILED）。
        try {
            if (properties.mockEnabled()) {
                // 2026-12-12 用户拍板加门：mock 模式下 MockPlatformBillProvider 对**任意渠道**都返回
                // 聚合 mock 账单，跑 ALIPAY 会产出假差异污染对账台账。
                summary += "；支付宝对账跳过：reconciliation mock 模式（mock-enabled=true）";
                log.warn("scheduled alipay reconciliation skipped: reconciliation mock enabled");
            } else if (!alipayReconAvailable()) {
                summary += "；支付宝对账跳过：渠道未启用或证书/密钥未配置（aicabinet.alipay.* 不完整）";
                log.warn("scheduled alipay reconciliation skipped: alipay not configured");
            } else {
                var alipayDto = reconciliationService.runDaily(null, yesterday, "ALIPAY");
                summary += "；支付宝对账 " + yesterday + " 完成，匹配 " + alipayDto.matchedCount()
                        + " 笔，未匹配 " + alipayDto.unmatchedCount() + " 笔，状态 " + alipayDto.status();
            }
        } catch (Exception e) {
            failed = true;
            summary += "；支付宝对账失败："
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            log.error("scheduled alipay reconciliation failed", e);
        }
        try {
            int advanced = weChatRefundReconciler.advanceProcessingRefunds();
            if (advanced > 0) {
                summary += "；推进 PROCESSING 退款 " + advanced + " 笔";
            }
        } catch (Exception e) {
            failed = true;
            summary += "；PROCESSING 退款推进失败：" + e.getMessage();
            log.error("scheduled refund advancement failed", e);
        }
        taskService.finish(RECONCILIATION, failed ? "FAILED" : "SUCCESS", summary, start);
    }

    /**
     * 支付宝是否可跑日级对账：与 {@code AlipayPlatformBillProvider} 同款判据
     * （未配置时 provider 会抛 IllegalStateException，这里前置拦成「跳过 + 写明」，不把任务打成 FAILED）。
     */
    private boolean alipayReconAvailable() {
        return alipayProperties != null && alipayProperties.isConfigured();
    }

    /**
     * 每小时重试备付失败单。渠道结果作为权威，NOT_ENOUGH 自动排下一小时。
     */
    @Scheduled(cron = "0 20 * * * ?", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void retryFundingBlockedWithdraws() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(WITHDRAW_FUNDING_RETRY, 900)) {
            return;
        }
        try {
            int attempted = merchantWithdrawService.retryFundingBlockedWithdraws();
            taskService.finish(WITHDRAW_FUNDING_RETRY, "SUCCESS",
                    "备付恢复自动重试 " + attempted + " 单（渠道结果裁决）", start);
        } catch (Exception e) {
            taskService.finish(WITHDRAW_FUNDING_RETRY, "FAILED", e.getMessage(), start);
            log.error("funding retry sweep failed", e);
        }
    }

    /**
     * 提现打款卡 PAYING 兜底（H38）：PAYING 且 updatedAt 超过 1 小时的提现单
     * 先查渠道终态；查不到时仅 MOCK 置 FAILED 并解冻，真实渠道保持 PAYING。
     */
    @Scheduled(fixedDelay = 600_000, zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void failStalePayingWithdraws() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(WITHDRAW_PAYING_TIMEOUT, 600)) {
            return;
        }
        int merchant = 0;
        int line = 0;
        try {
            merchant = merchantWithdrawService.failStalePayingWithdraws();
            line = lineWithdrawService.failStalePayingWithdraws();
        } catch (Exception e) {
            taskService.finish(WITHDRAW_PAYING_TIMEOUT, "FAILED", e.getMessage(), start);
            log.error("stale PAYING withdraw sweep failed", e);
            return;
        }
        if (merchant > 0 || line > 0) {
            log.info("stale PAYING withdraws advanced: merchant={} line={}", merchant, line);
        }
        taskService.finish(WITHDRAW_PAYING_TIMEOUT, "SUCCESS",
                "商户 " + merchant + " 单，线长 " + line + " 单", start);
    }
}

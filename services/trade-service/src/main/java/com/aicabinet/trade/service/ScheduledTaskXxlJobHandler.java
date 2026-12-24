package com.aicabinet.trade.service;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * XXL-JOB 入口：与 {@link ScheduledTaskRegistry} 同一套 action（含 tryBegin/finish）。
 * <p>业务定时任务全量托管（见 {@link XxlJobManagedTasks}），每个任务一个具名 handler，
 * 便于调度台列表直接可读、且杜绝 {@code executor_param} 被误改导致跑错任务。</p>
 * <p>通用 handler {@code runScheduledTask} 的 JobParam 填 taskKey；具名 handler 是排期的默认入口。</p>
 * <p>新增任务时，这里必须同步补一个具名 handler，否则 {@code scripts/check-xxl-job-wiring.mjs} 失败。</p>
 */
@Component
@ConditionalOnProperty(prefix = "aicabinet.xxljob", name = "enabled", havingValue = "true")
public class ScheduledTaskXxlJobHandler {

    private final ScheduledTaskRegistry registry;
    private final ScheduledTaskService taskService;

    public ScheduledTaskXxlJobHandler(ScheduledTaskRegistry registry,
                                      ScheduledTaskService taskService) {
        this.registry = registry;
        this.taskService = taskService;
    }

    /** JobParam = scheduled_task.task_key，例如 unpaid-cancel（具名 handler 未覆盖时的备用入口）。 */
    @XxlJob("runScheduledTask")
    public void runScheduledTask() {
        runKey(XxlJobHelper.getJobParam());
    }

    // ── 交易会话与订单 ──────────────────────────────────────────────────────

    @XxlJob("unpaidCancelJob")
    public void unpaidCancelJob() {
        runKey("unpaid-cancel");
    }

    @XxlJob("rechargeCancelJob")
    public void rechargeCancelJob() {
        runKey("recharge-cancel");
    }

    // ── 2026-10-14 日结/月度三任务（V352/V356/V360） ─────────────────────

    @XxlJob("merchantDailyIncomeNotifyJob")
    public void merchantDailyIncomeNotifyJob() {
        runKey("merchant-daily-income-notify");
    }

    /** MA-377：早间微信经营日报（与日结任务分开，避免凌晨弹窗）。 */
    @XxlJob("merchantDailyReportJob")
    public void merchantDailyReportJob() {
        runKey("merchant-daily-report");
    }

    @XxlJob("machinePayeeBillJob")
    public void machinePayeeBillJob() {
        runKey("machine-payee-bill");
    }

    @XxlJob("depositMonthlyRefundJob")
    public void depositMonthlyRefundJob() {
        runKey("deposit-monthly-refund");
    }

    @XxlJob("sessionOpeningExpireJob")
    public void sessionOpeningExpireJob() {
        runKey("session-opening-expire");
    }

    @XxlJob("sessionRestockExpireJob")
    public void sessionRestockExpireJob() {
        runKey("session-restock-expire");
    }

    @XxlJob("sessionDoorOpenExpireJob")
    public void sessionDoorOpenExpireJob() {
        runKey("session-door-open-expire");
    }

    @XxlJob("sessionRecognizingExpireJob")
    public void sessionRecognizingExpireJob() {
        runKey("session-recognizing-expire");
    }

    // ── 设备 ────────────────────────────────────────────────────────────────

    @XxlJob("devicePresenceOfflineJob")
    public void devicePresenceOfflineJob() {
        runKey("device-presence");
    }

    @XxlJob("deviceStableOnlineAutoUnlockJob")
    public void deviceStableOnlineAutoUnlockJob() {
        runKey("device-auto-unlock");
    }

    @XxlJob("tempPlanApplyJob")
    public void tempPlanApplyJob() {
        runKey("temp-plan");
    }

    // ── 资金 / 财务 ─────────────────────────────────────────────────────────

    @XxlJob("profitSharingRetryJob")
    public void profitSharingRetryJob() {
        runKey("profit-sharing-retry");
    }

    @XxlJob("reconciliationJob")
    public void reconciliationJob() {
        runKey("reconciliation");
    }

    @XxlJob("lineCommissionJob")
    public void lineCommissionJob() {
        runKey("line-commission");
    }

    @XxlJob("financeMarginJob")
    public void financeMarginJob() {
        runKey("finance-margin");
    }

    @XxlJob("opsFeeBillMonthlyJob")
    public void opsFeeBillMonthlyJob() {
        runKey("ops-fee-bill-monthly");
    }

    @XxlJob("withdrawPayingTimeoutJob")
    public void withdrawPayingTimeoutJob() {
        runKey("withdraw-paying-timeout");
    }

    @XxlJob("withdrawFundingRetryJob")
    public void withdrawFundingRetryJob() {
        runKey("withdraw-funding-retry");
    }

    @XxlJob("platformFundDailyJob")
    public void platformFundDailyJob() {
        runKey("platform-fund-daily");
    }

    @XxlJob("deviceRentalDailyJob")
    public void deviceRentalDailyJob() {
        runKey("device-rental-daily");
    }

    @XxlJob("warehouseMonthlyCloseJob")
    public void warehouseMonthlyCloseJob() {
        runKey("warehouse-monthly-close");
    }

    // ── 营销 ────────────────────────────────────────────────────────────────

    @XxlJob("couponExpireJob")
    public void couponExpireJob() {
        runKey("coupon-expire");
    }

    @XxlJob("couponExpiryRemindJob")
    public void couponExpiryRemindJob() {
        runKey("coupon-expiry-remind");
    }

    @XxlJob("pointsExpiryJob")
    public void pointsExpiryJob() {
        runKey("points-expiry");
    }

    @XxlJob("skuReviewDailyJob")
    public void skuReviewDailyJob() {
        runKey("sku-review-daily");
    }

    // ── 运维 / 系统 ─────────────────────────────────────────────────────────

    @XxlJob("dataConsistencyJob")
    public void dataConsistencyJob() {
        runKey("data-consistency");
    }

    @XxlJob("opsExceptionScannerJob")
    public void opsExceptionScannerJob() {
        runKey("ops-exception-scanner");
    }

    @XxlJob("compensationProcessJob")
    public void compensationProcessJob() {
        runKey("compensation-process");
    }

    // L2-3：compensationRetryJob 已随 TCC/分布式事务死代码下线（seed 与 live xxl_job_info 同步移除）

    @XxlJob("merchantNotifyJob")
    public void merchantNotifyJob() {
        runKey("merchant-notify");
    }

    @XxlJob("disputeAutoWaiveJob")
    public void disputeAutoWaiveJob() {
        runKey("dispute-auto-waive");
    }

    @XxlJob("disputeSlaJob")
    public void disputeSlaJob() {
        runKey("dispute-sla");
    }

    @XxlJob("replenishmentTimeoutJob")
    public void replenishmentTimeoutJob() {
        runKey("replenishment-timeout");
    }

    @XxlJob("jiangyiProductStatePollJob")
    public void jiangyiProductStatePollJob() {
        runKey("jiangyi-product-state-poll");
    }

    @XxlJob("expiryAlertJob")
    public void expiryAlertJob() {
        runKey("expiry-alert");
    }

    @XxlJob("growthLogArchiveJob")
    public void growthLogArchiveJob() {
        runKey("growth-log-archive");
    }

    @XxlJob("slaSnapshotJob")
    public void slaSnapshotJob() {
        runKey("sla-snapshot");
    }

    @XxlJob("deviceAvailabilityKpiDailyJob")
    public void deviceAvailabilityKpiDailyJob() {
        runKey("kpi-snapshot");
    }

    @XxlJob("riskAutoDispositionJob")
    public void riskAutoDispositionJob() {
        runKey("risk-auto-disposition");
    }

    // ── 2026-12-24 落码自审 A3 新增托管任务 ────────────────────────────────

    @XxlJob("merchantIncidentAlertRetryJob")
    public void merchantIncidentAlertRetryJob() {
        runKey("merchant-incident-alert-retry");
    }

    @XxlJob("videoRetentionPurgeJob")
    public void videoRetentionPurgeJob() {
        runKey("video-retention-purge");
    }

    @XxlJob("promotionDailyDiscountCircuitJob")
    public void promotionDailyDiscountCircuitJob() {
        runKey("promotion-daily-discount-circuit");
    }

    @XxlJob("opsExceptionSlaJob")
    public void opsExceptionSlaJob() {
        runKey("ops-exception-sla");
    }

    @XxlJob("transferInTransitOverdueJob")
    public void transferInTransitOverdueJob() {
        runKey("transfer-in-transit-overdue");
    }

    @XxlJob("recognitionDriftMonitorJob")
    public void recognitionDriftMonitorJob() {
        runKey("recognition-drift-monitor");
    }

    @XxlJob("supplierCredentialAlertJob")
    public void supplierCredentialAlertJob() {
        runKey("supplier-credential-alert");
    }

    @XxlJob("payscoreOrderReconcileJob")
    public void payscoreOrderReconcileJob() {
        runKey("payscore-order-reconcile");
    }

    @XxlJob("cabinetMonthlyPnlNegativeStreakJob")
    public void cabinetMonthlyPnlNegativeStreakJob() {
        runKey("cabinet-monthly-pnl-negative-streak");
    }

    @XxlJob("approvalTimeoutScanJob")
    public void approvalTimeoutScanJob() {
        runKey("approval-timeout-scan");
    }

    @XxlJob("emptyOrderRateMonitorJob")
    public void emptyOrderRateMonitorJob() {
        runKey("empty-order-rate-monitor");
    }

    @XxlJob("clientErrorReportCleanupJob")
    public void clientErrorReportCleanupJob() {
        runKey("client-error-report-cleanup");
    }

    private void runKey(String taskKey) {
        if (!StringUtils.hasText(taskKey)) {
            XxlJobHelper.handleFail("jobParam / taskKey 为空");
            return;
        }
        String key = taskKey.trim();
        if (!XxlJobManagedTasks.isManaged(key)) {
            XxlJobHelper.handleFail("非 XXL 托管任务: " + key);
            return;
        }
        ScheduledTaskRegistry.TaskDescriptor descriptor = registry.get(key).orElse(null);
        if (descriptor == null) {
            XxlJobHelper.handleFail("任务未注册: " + key);
            return;
        }
        try {
            // R19-8：用「本次结果是否落库为 FAILED」判成败，而不是「action 有没有抛异常」。
            // 8 个任务体 catch 后只 finish(FAILED) 就 return，异常根本不上浮 ⇒ 旧实现恒绿。
            java.time.Instant startedAt = java.time.Instant.now();
            descriptor.action().run();
            // M19：action 内部 tryBegin 失败会静默 return；读取 skip 原因区分「跳过」与「执行成功」
            String skipReason = taskService.consumeLastTryBeginSkip();
            if (skipReason != null) {
                XxlJobHelper.log("scheduled task skipped key={} name={} reason={}",
                        key, descriptor.name(), skipReason);
                try {
                    taskService.markSkipped(key, "skipped: " + skipReason);
                } catch (Exception recordEx) {
                    XxlJobHelper.log("record skip status failed key={}: {}", key, recordEx.toString());
                }
                // P3-69（2026-12-05）：上一轮真实失败（FAILED）不被本轮「跳过」覆盖（markSkipped 已保留
                // FAILED 痕迹），调度侧同样不得把它报成成功——上轮 FAILED 时改报 handleFail，
                // 让调度台看到的是失败而不是 skipped ✓。
                ScheduledTaskService.LastRun lastRunBeforeSkip = taskService.lastRun(key);
                if (lastRunBeforeSkip != null
                        && ScheduledTaskService.RESULT_FAILED.equalsIgnoreCase(lastRunBeforeSkip.result())) {
                    XxlJobHelper.handleFail("failed:" + key
                            + " (last run FAILED; this round skipped: " + skipReason + ")");
                    return;
                }
                XxlJobHelper.handleSuccess("skipped:" + key + " (" + skipReason + ")");
                return;
            }
            ScheduledTaskService.LastRun lastRun = taskService.lastRun(key);
            if (lastRun != null
                    && "FAILED".equalsIgnoreCase(lastRun.result())
                    && lastRun.lastRunAt() != null
                    // 容差 1s：finish 的时间戳由服务端 Instant.now() 生成，读回可能有毫秒级先后差
                    && !lastRun.lastRunAt().isBefore(startedAt.minusSeconds(1))) {
                XxlJobHelper.log("scheduled task reported FAILED key={} name={}", key, descriptor.name());
                XxlJobHelper.handleFail("failed:" + key);
                return;
            }
            XxlJobHelper.log("scheduled task finished key={} name={}", key, descriptor.name());
            XxlJobHelper.handleSuccess("ok:" + key);
        } catch (Exception e) {
            XxlJobHelper.log(e);
            XxlJobHelper.handleFail(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            // 防御：跳过分支异常时也不把残留状态带给同线程的下一个任务
            taskService.consumeLastTryBeginSkip();
        }
    }
}

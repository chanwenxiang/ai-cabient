package com.aicabinet.trade.service;

import com.aicabinet.trade.support.ScheduleZones;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 定时任务注册表：任务元数据与手动触发执行入口。
 * <p>action 指向各定时任务自身（含执行守卫），保证手动触发与自动调度走同一套
 * 启停开关 + 分布式锁 + 执行记录。</p>
 * <p><b>这里是「被看护」的边界，不是「被 XXL 托管」的边界。</b>业务定时任务已全量托管
 * （见 {@link XxlJobManagedTasks}），但仍有 2 个刻意留在 Spring 常驻：超期看护
 * {@code scheduled-task-stale-monitor}（托管后会与调度中心一起停跑）与 {@code cache-purge}
 * （本机缓存清理，每实例自清、通过 {@code LOCK_ONLY_TASKS} 豁免而不进本注册表）。</p>
 */
@Component
public class ScheduledTaskRegistry {
    private static final String MARKETING = "MARKETING";
    private static final String V_15 = "每 15 分钟";
    private static final String FINANCE = "FINANCE";
    private static final String SYSTEM = "SYSTEM";
    private static final String V_30 = "每 30 秒";
    private static final String V_60 = "每 60 秒";
    private static final String V_5 = "每 5 分钟";
    private static final String TRADE = "TRADE";


    /**
     * xxlManaged=true：开启 XXL-JOB 后内置 {@code @Scheduled} 经 tryBegin 让位，
     * 由调度中心统一触发（见 {@link XxlJobManagedTasks}）。
     */
    public record TaskDescriptor(String key, String name, String group, String scheduleDesc,
                                 long leaseSeconds, boolean xxlManaged, Runnable action) {
    }

    private final Map<String, TaskDescriptor> tasks = new LinkedHashMap<>();

    /**
     * 「因为条件装配而有意不注册」的任务 key（当前仅 {@code ops-fee-bill-monthly}）。
     * <p>与「漏注册」区分开：看护对这份名单豁免超期告警，名单之外却查不到 descriptor 的，
     * 一律按缺陷报出（{@code NOT_REGISTERED}）。</p>
     */
    private final Set<String> conditionallyAbsent = new LinkedHashSet<>();

    public ScheduledTaskRegistry(UnpaidOrderScheduler unpaidOrderScheduler,
                                 RechargeOrderScheduler rechargeOrderScheduler,
                                 ProfitSharingRetryScheduler profitSharingRetryScheduler,
                                 ReconciliationScheduler reconciliationScheduler,
                                 RefundRetryScheduler refundRetryScheduler,
                                 LineCommissionJob lineCommissionJob,
                                 FinanceMarginLockScheduler financeMarginLockScheduler,
                                 CouponService couponService,
                                 SlaMetricsService slaMetricsService,
                                 DeviceAvailabilityJobScheduler deviceAvailabilityJobScheduler,
                                 ExpiryAlertScheduler expiryAlertScheduler,
                                 MerchantWorkbenchNotifyScheduler merchantWorkbenchNotifyScheduler,
                                 DisputeSlaScheduler disputeSlaScheduler,
                                 DisputeAutoWaiveScheduler disputeAutoWaiveScheduler,
                                 SmsDeliveryProbeScheduler smsDeliveryProbeScheduler,
                                 ReplenishmentTimeoutScheduler replenishmentTimeoutScheduler,
                                 AutoReplenishmentTaskService autoReplenishmentTaskService,
                                 DataConsistencyService dataConsistencyService,
                                 DevicePresenceService devicePresenceService,
                                 OpsExceptionScannerService opsExceptionScannerService,
                                 SessionExpireService sessionExpireService,
                                 CompensationTaskScheduler compensationTaskScheduler,
                                 PointsExpiryScheduler pointsExpiryScheduler,
                                 CouponExpiryReminderScheduler couponExpiryReminderScheduler,
                                 GrowthLogArchiveScheduler growthLogArchiveScheduler,
                                 SkuReviewScheduler skuReviewScheduler,
                                 RiskAutoDispositionService riskAutoDispositionService,
                                 SplitReversalReplayScheduler splitReversalReplayScheduler,
                                 DeviceTempPlanService deviceTempPlanService,
                                 PlatformFundService platformFundService,
                                 DeviceRentalService deviceRentalService,
                                 WarehouseMonthlyCloseJob warehouseMonthlyCloseJob,
                                 MerchantSettlementBillScheduler merchantSettlementBillScheduler,
                                 ObjectProvider<OpsFeeBillJob> opsFeeBillJobProvider,
                                 MerchantDailyIncomeNotifyScheduler merchantDailyIncomeNotifyScheduler,
                                 MachinePayeeBillJob machinePayeeBillJob,
                                 DepositMonthlyRefundJob depositMonthlyRefundJob,
                                 ScheduledTaskStaleMonitor scheduledTaskStaleMonitor,
                                 JiangyiProductStatePollScheduler jiangyiProductStatePollScheduler,
                                 ChargePendingReconciler chargePendingReconciler,
                                 NotificationDispatchOutboxScheduler notificationDispatchOutboxScheduler,
         PrepOrderCompletionSweeper prepOrderCompletionSweeper,
                                 ExpiryAutoWriteOffScheduler expiryAutoWriteOffScheduler,
                                 ObjectProvider<RestartCatchupJob> restartCatchupJobProvider,
                                 MerchantIncidentAlertScheduler merchantIncidentAlertScheduler,
                                 VideoRetentionScheduler videoRetentionScheduler,
                                 PromotionDailyDiscountCircuitScheduler promotionDailyDiscountCircuitScheduler,
                                 OpsExceptionSlaScheduler opsExceptionSlaScheduler,
                                 WarehouseTransferInTransitScheduler warehouseTransferInTransitScheduler,
                                 DriftMonitorScheduler driftMonitorScheduler,
                                 SupplierCredentialAlertScheduler supplierCredentialAlertScheduler,
                                 PayScoreReconcileScheduler payScoreReconcileScheduler,
                                 CabinetMonthlyPnlScheduler cabinetMonthlyPnlScheduler,
                                 ApprovalTimeoutScheduler approvalTimeoutScheduler,
                                 EmptyOrderRateMonitorScheduler emptyOrderRateMonitorScheduler,
                                 ClientErrorReportCleanupScheduler clientErrorReportCleanupScheduler,
                                 DeviceEventOutboxScheduler deviceEventOutboxScheduler,
                                 ConfigBreakGlassScheduler configBreakGlassScheduler) {
        register("device-presence", "设备离线巡检", "DEVICE", V_60, 600,
                devicePresenceService::markStaleDevicesOffline);
        register("session-opening-expire", "开门超时会话清理", TRADE, V_30, 600,
                sessionExpireService::expireStaleOpeningSessions);
        register("session-restock-expire", "补货会话超时清理", TRADE, V_60, 600,
                sessionExpireService::expireStaleRestockShoppingSessions);
        register("session-door-open-expire", "消费者开门超时清理", TRADE, V_60, 600,
                sessionExpireService::expireStaleConsumerShoppingSessions);
        register("session-recognizing-expire", "识别结算超时升级", TRADE, V_60, 600,
                sessionExpireService::expireStaleRecognizingSessions);
        // R2-E3（2026-11-10）：V306 有种子行却未登记注册表 ⇒ POST /scheduled-tasks/
        // session-failed-hold-clear/run 404，且不进 ScheduledTaskStaleMonitor 扫描
        // （FAILED 会话预授权悬挂清扫停跑无人告警）。同 settlement-bill 的 R19-A1 先例补登记。
        register("session-failed-hold-clear", "FAILED 会话预授权悬挂清扫", TRADE, "每 5 分钟", 600,
                sessionExpireService::releaseStaleFailedSessionHolds);
        register("ops-exception-scanner", "异常卡点扫描", "OPS", V_30, 600,
                opsExceptionScannerService::scan);
        register("compensation-process", "补偿任务处理", SYSTEM, V_30, 600,
                compensationTaskScheduler::processCompensationTasks);
        // L2-3：compensation-retry 注册项已随 TCC/分布式事务死代码下线移除（V288 清 scheduled_task 行）
        register("replenishment-timeout", "补货超时收口", "WAREHOUSE", V_60, 600,
                replenishmentTimeoutScheduler::expireStaleCheckedInTasks);
        register("jiangyi-product-state-poll", "将邑商品状态轮询", TRADE, V_60, 600,
                jiangyiProductStatePollScheduler::pollReviewingProducts);
        register("auto-replenish-task", "缺货自动建补货任务", "WAREHOUSE", "每 30 分钟", 1900,
                autoReplenishmentTaskService::scanAndCreate);
        // 必须走 performConsistencyCheck（含 tryBegin/finish），不能直接 runConsistencyCheck，否则手动触发不写耗时/结果说明
        register("data-consistency", "数据一致性巡检", "OPS", V_5, 900,
                dataConsistencyService::performConsistencyCheck);
        register("unpaid-cancel", "未付订单自动取消", TRADE, V_15, 600,
                unpaidOrderScheduler::autoCancelExpired);
        register("recharge-cancel", "充值单自动取消", TRADE, V_5, 600,
                rechargeOrderScheduler::autoCancelExpired);
        register("device-auto-unlock", "稳定在线自动解锁", "DEVICE", V_5, 600,
                deviceAvailabilityJobScheduler::autoUnlockFallback);
        register("merchant-notify", "商户工作台通知", "MERCHANT", V_15, 600,
                merchantWorkbenchNotifyScheduler::pushWorkbenchAlerts);
        register("dispute-sla", "争议 SLA 巡检", "OPS", V_15, 600,
                disputeSlaScheduler::checkDisputeSla);
        register("dispute-auto-waive", "争议超时自动免单", "OPS", V_15, 600,
                disputeAutoWaiveScheduler::autoWaive);
        // C 档短信到达率巡检：每小时按 (号码,日) 拉阿里云回执做聚合告警（默认关，见 sms.delivery_probe.enabled）
        register("sms-delivery-probe", "短信到达率巡检", "OPS", "每 60 分钟", 600,
                smsDeliveryProbeScheduler::probe);
        register("profit-sharing-retry", "分账重试", FINANCE, V_15, 600,
                profitSharingRetryScheduler::retryFailedSplits);
        register("expiry-alert", "库存临期预警", "WAREHOUSE", "每 60 分钟", 600,
                expiryAlertScheduler::scanExpiry);
        register("reconciliation", "每日对账", FINANCE, ScheduleZones.desc("每日 10:30（14:30 重试）"), 1800,
                reconciliationScheduler::runDailyReconciliation);
        // 退款查单每分钟推进终态；自动重发/耗尽转人工降为每小时，动钱动作降频。
        register("refund-query", "退款查单推进", FINANCE, V_60, 600,
                refundRetryScheduler::runQuery);
        register("refund-retry", "渠道退款重试闭环", FINANCE, "每 1 小时", 600,
                refundRetryScheduler::runRetry);
        register("notification-outbox-retry", "通知外发重试队列", SYSTEM, V_60, 300,
                notificationDispatchOutboxScheduler::retry);
        // CB-104 终态补偿：完成链路回写失败时单据会停在 LOCKED 继续进汇总/拣货清单，
        // 这里每 10 分钟按同一判据兜底收口（WA-027：新建任务必须同时进看护面与注册面）
        register("prep-order-completion-sweep", "备货单终态补偿", TRADE, "每 10 分钟", 300,
                prepOrderCompletionSweeper::sweep);
        // N-001（测试计划 §21）：过期批次自动报废 + 超期下架/无批次效期告警。
        // 默认停用（V573 种子行 enabled=FALSE，同 refund-retry 先例），运营台按需开启；
        // Spring 常驻不进 XXL KEYS（tryBegin/finish 自带启停/锁/执行记录/看护）。
        register("expiry-auto-writeoff", "过期批次自动报废", "WAREHOUSE", "每 60 分钟", 600,
                expiryAutoWriteOffScheduler::expireWriteOff);
        // B1-B2：CHARGE_PENDING 对账（分钟级，Spring 常驻不进 XXL，同 refund-retry）
        register("charge-pending-reconcile", "扣款回执对账", FINANCE, "每 2 分钟", 300,
                chargePendingReconciler::run);
        // H38 提现打款超时兜底：原先只有 @Scheduled(fixedDelay) 且**未登记** —— 执行记录被
        // finish() 静默丢弃，运营台看不见、不能启停、不能手动触发（门禁 Rule 4 已拦下）。
        register("withdraw-paying-timeout", "提现打款超时兜底", FINANCE, "每 10 分钟", 600,
                reconciliationScheduler::failStalePayingWithdraws);
        register("withdraw-funding-retry", "提现备付恢复重试", FINANCE, "每小时 20 分", 900,
                reconciliationScheduler::retryFundingBlockedWithdraws);
        // CB-033 平台资金日检：备付金缺口推送 + 归集交叉核对（每渠道余额由人工登记/打款流水推进）
        register("platform-fund-daily", "平台资金日检", FINANCE, ScheduleZones.desc("每日 08:10"), 1800,
                platformFundService::runDailyCheck);
        // CB-034 租赁日检：月租幂等出账 + 欠租逾期锁柜/结清解锁（锁柜复用 DeviceSalesLockService）
        register("device-rental-daily", "租赁账单日检", FINANCE, ScheduleZones.desc("每日 08:20"), 1800,
                deviceRentalService::runDailyCheck);
        // 月结自动生成（V348 账期制，拍板 A=每日 02:10 幂等）：刚结束账期(26~25)无草稿则生成，
        // DRAFT 不重生成（保护手工补录）；系统只算差异明细不扣款，详见 WarehouseMonthlyCloseJob。
        register("warehouse-monthly-close", "仓库月结草稿生成", "WAREHOUSE",
                ScheduleZones.desc("每日 02:10"), 1800,
                warehouseMonthlyCloseJob::ensureLastClosedPeriodSheets);
        // R19-A1（2026-11-08）：settlement-bill 原仅有 @Scheduled、缺登记 ⇒ 运营台无「立即执行」、
        // POST /scheduled-tasks/settlement-bill/run 404（V334 有种子行却无注册，R19 方案 A1）。
        // 补登记即复用通用触发面（tryBegin 启停/锁/执行记录/审计），保持 Spring 常驻不进 XXL（同 refund-retry 先例）。
        register("settlement-bill", "商户月度结算单重建", TRADE, ScheduleZones.desc("每日 02:40"), 1800,
                merchantSettlementBillScheduler::rebuildMonthlyBills);
        register("line-commission", "线长佣金入账", FINANCE, ScheduleZones.desc("每日 00:20"), 1800,
                lineCommissionJob::postDailyCommission);
        register("finance-margin", "财务保证金固化", FINANCE, ScheduleZones.desc("每日 00:05"), 1800,
                financeMarginLockScheduler::solidifyYesterday);
        // 条件注册：OpsFeeBillJob 带 @ConditionalOnProperty(auto-generate-enabled, matchIfMissing=true)，
        // 关闭时不建 bean；直接构造注入会让整个服务起不来，故用 ObjectProvider 探测。
        // 未注册时运营台「立即执行」与 XXL 触发都会明确报「任务未注册」，而不是静默不跑。
        //
        // 「有意关闭」与「漏注册」必须分开记账：前者要豁免看护超期告警（否则关一个开关换来
        // XXL 每月 handleFail + 看护 32 天后误报 OVERDUE 两处噪音）；后者是真缺陷，必须照报。
        // 故这里显式登记到 {@link #conditionallyAbsent}，看护只豁免这一份名单。
        // 2026-10-14 日结/月度三任务（V352/V356/V360，七处同步补齐）
        register("merchant-daily-income-notify", "商户日结通知（T+1）", FINANCE,
                ScheduleZones.desc("每日 00:20"), 1800,
                merchantDailyIncomeNotifyScheduler::notifyYesterdayIncome);
        // MA-377：早间微信经营日报（昨日销售额/笔数/客单价）。与 00:20 日结分开，
        // 因为站内信静默、微信是真弹窗——凌晨弹窗只会让商户关掉提醒。
        register("merchant-daily-report", "商户经营日报（微信）", FINANCE,
                ScheduleZones.desc("每日 07:30"), 600,
                merchantDailyIncomeNotifyScheduler::notifyYesterdayReport);
        // 2026-12-01：补跑任务在 WA-027 就进了超期看护名单（ScheduledTaskStaleMonitor
        // 的 SPRING_RESIDENT_TASK_KEYS），却**从来没有 register 过**。看护扫到「名单里有、
        // 注册表查不到」的 key 会直接判 NOT_REGISTERED 并 return——**这一步在阈值判断之前**，
        // 于是：ScheduleZones 里配的 26h 阈值运行期完全不生效、每轮巡检恒报超期、
        // SCHEDULED_TASK_STALE:GLOBAL 那张单自 2026-11-30 起永远结不了案。
        // 危害不止噪音：看护从此无法用「有没有 OPEN 单」判断健康，真停摆会被淹掉。
        // 运营台的「立即执行」对它同样报「任务未注册」。与 settlement-bill（R19-A1）同族，
        // 现由 check-scheduled-task-watched 的 R4（看护面 → 注册面）静态兜住。
        register("merchant-daily-report-retry", "商户经营日报补跑（微信）", FINANCE,
                ScheduleZones.desc("每日 09:40"), 600,
                merchantDailyIncomeNotifyScheduler::retryYesterdayReport);
        register("machine-payee-bill", "机器账单出账（付场地方）", FINANCE,
                ScheduleZones.desc("每月 1 日 01:10"), 1800,
                machinePayeeBillJob::generateMonthlyBills);
        register("deposit-monthly-refund", "押金按月退还（对齐老系统）", FINANCE,
                ScheduleZones.desc("每月 1 日 01:30"), 1800,
                depositMonthlyRefundJob::refundMonthly);
        OpsFeeBillJob feeBillJob = opsFeeBillJobProvider.getIfAvailable();
        if (feeBillJob != null) {
            register("ops-fee-bill-monthly", "周期费用月结出账", FINANCE,
                    ScheduleZones.desc("每月 1 日 01:30"), 1800, feeBillJob::generateMonthlyFees);
        } else {
            conditionallyAbsent.add("ops-fee-bill-monthly");
        }
        register("coupon-expire", "优惠券过期处理", MARKETING, ScheduleZones.desc("每日 02:00"), 600,
                couponService::expireOverdueCoupons);
        register("points-expiry", "积分过期管理", MARKETING,
                ScheduleZones.desc("每日 00:05、06:05、12:05、18:05"), 600,
                pointsExpiryScheduler::scan);
        register("coupon-expiry-remind", "优惠券临期提醒", MARKETING,
                ScheduleZones.desc("每日 00:05、06:05、12:05、18:05"), 600,
                couponExpiryReminderScheduler::scan);
        register("growth-log-archive", "增长日志归档", SYSTEM, ScheduleZones.desc("每日 03:00"), 600,
                growthLogArchiveScheduler::archive);
        register("sku-review-daily", "选品诊断每日刷新", MARKETING, ScheduleZones.desc("每日 04:00"), 600,
                skuReviewScheduler::scan);
        register("sla-snapshot", "SLA 日快照", "OPS", ScheduleZones.desc("每日 00:05"), 600,
                slaMetricsService::snapshotDaily);
        register("kpi-snapshot", "设备可用性 KPI 快照", "OPS", ScheduleZones.desc("每日 01:10"), 600,
                deviceAvailabilityJobScheduler::kpiSnapshotFallback);
        register("risk-auto-disposition", "风控事件自动处置", "OPS", "每 15 分钟", 600,
                riskAutoDispositionService::runScheduled);
        // 2026-12-02（外部审查 P2）：分账冲回欠账重放——WA-060/061 转人工的欠账此前
        // 只有「之后再发生全额退款」一个自动消化点，订单不再全退即永久挂账；本任务
        // 每 30 分钟用 debitIfAbsentGuarded 重放（守卫保证冻结未释放时不动账、下轮再试）。
        // 🔴 key 必须写字面量：check-scheduled-task-watched/seed 静态解析 register(...) 只认字面量
        register("split-reversal-replay", "分账冲回欠账重放", "TRADE", "每 30 分钟", 600,
                splitReversalReplayScheduler::replayDeferredReversals);
        register("temp-plan", "温控计划下发", "DEVICE", V_60, 600,
                deviceTempPlanService::scheduledApply);
        // 托管任务停跑的唯一兜底：刻意不列入 XxlJobManagedTasks（否则会跟着一起让位，等于没看护）
        register("scheduled-task-stale-monitor", "定时任务超期看护", "SYSTEM", V_5, 600,
                scheduledTaskStaleMonitor::check);
        // 重启补跑：补回 XXL 执行器未注册窗口内触发失败的一次性日/月任务（2026-12-17）。
        // 同样刻意不进 XxlJobManagedTasks——它是「检测/补回 XXL 漏跑」的兜底，托管会让它同生共死。
        // 用 ObjectProvider 打破与 RestartCatchupJob（本类反向依赖）的构造器循环。
        // R19-B：描述原为「每 5 分钟」，实际是每日 12:00 补扫 + 启动延迟一次，运营台展示须与实跑一致。
        register("restart-catchup", "重启漏跑补跑", "SYSTEM", ScheduleZones.desc("每日 12:00 + 启动补扫"), 600,
                () -> restartCatchupJobProvider.getIfAvailable().runOnce());
        // 2026-12-24 落码自审 A3：13 个新调度器接线（12 个 XXL 托管 +
        // device-event-outbox-retry Spring 常驻）。key 必须写字面量（门禁静态解析）。
        register("merchant-incident-alert-retry", "商户P0事件告警补报", "OPS", V_5, 300,
                merchantIncidentAlertScheduler::retryUnacked);
        register("video-retention-purge", "录像90天到期删除", "DEVICE",
                ScheduleZones.desc("每日 03:40"), 1800, videoRetentionScheduler::purge);
        register("promotion-daily-discount-circuit", "活动日折扣额熔断", TRADE, "每 10 分钟", 600,
                promotionDailyDiscountCircuitScheduler::scan);
        register("ops-exception-sla", "异常卡SLA扫描", "OPS", V_15, 600,
                opsExceptionSlaScheduler::scan);
        register("transfer-in-transit-overdue", "调拨在途超时异常扫描", "WAREHOUSE", "每 60 分钟", 600,
                warehouseTransferInTransitScheduler::scanOverdue);
        register("recognition-drift-monitor", "库存/识别漂移监控", TRADE, "每 60 分钟", 600,
                driftMonitorScheduler::monitorDrift);
        register("supplier-credential-alert", "供应商证照到期扫描", "WAREHOUSE",
                ScheduleZones.desc("每日 08:30"), 600, supplierCredentialAlertScheduler::scanDaily);
        register("payscore-order-reconcile", "微信支付分查单对账", FINANCE, V_5, 300,
                payScoreReconcileScheduler::reconcile);
        register("cabinet-monthly-pnl-negative-streak", "单柜P&L连续负月预警", FINANCE,
                ScheduleZones.desc("每日 02:30"), 1800, cabinetMonthlyPnlScheduler::scan);
        register("approval-timeout-scan", "审批超时提醒扫描", "OPS", "每 60 分钟", 600,
                approvalTimeoutScheduler::scanApprovalTimeouts);
        register("empty-order-rate-monitor", "柜机空单率监控", TRADE, "每 60 分钟", 600,
                emptyOrderRateMonitorScheduler::monitorEmptyOrderRate);
        register("client-error-report-cleanup", "前端异常聚合清理", SYSTEM,
                ScheduleZones.desc("每日 04:30"), 300, clientErrorReportCleanupScheduler::cleanup);
        register("device-event-outbox-retry", "设备事件outbox投递", SYSTEM, "每 15 秒", 300,
                deviceEventOutboxScheduler::retry);
        // V639：破窗延迟生效扫描，Spring 常驻（同 device-event-outbox-retry 先例，不进 XXL KEYS）
        register("config-break-glass-apply", "危险配置破窗延迟生效", "OPS", V_60, 300,
                configBreakGlassScheduler::applyDue);
    }

    public Optional<TaskDescriptor> get(String key) {
        return Optional.ofNullable(tasks.get(key));
    }

    /**
     * 该 key 是否因条件装配（如 {@code aicabinet.fee-bill.auto-generate-enabled=false}）而有意未注册。
     * <p>看护据此豁免：「关掉一个开关」不应换来持续的超期告警。</p>
     */
    public boolean isConditionallyAbsent(String key) {
        return conditionallyAbsent.contains(key);
    }

    public Collection<TaskDescriptor> all() {
        return tasks.values();
    }

    private void register(String key, String name, String group, String scheduleDesc,
                          long leaseSeconds, Runnable action) {
        // 重复 key 此前静默覆盖：手动触发会跑错任务体、看护按错名告警。启动即报错。
        if (tasks.containsKey(key)) {
            throw new IllegalStateException("duplicate scheduled task key: " + key);
        }
        tasks.put(key, new TaskDescriptor(
                key, name, group, scheduleDesc, leaseSeconds, XxlJobManagedTasks.isManaged(key), action));
    }
}

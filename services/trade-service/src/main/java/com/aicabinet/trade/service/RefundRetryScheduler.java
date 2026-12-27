package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/**
 * 渠道退款闭环：只读查单/终态推进每分钟执行；重发与耗尽转人工每小时执行。
 *
 * <p>拆频目的：退款状态应尽快跟随渠道事实，但自动重发会动真钱，降为小时级减少风险。
 * 微信 ABNORMAL 不自动重发；支付宝同步接口无中间态，仍按原 out_request_no 重发。</p>
 */
@Component
public class RefundRetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RefundRetryScheduler.class);
    static final String REFUND_QUERY = "refund-query";
    static final String REFUND_RETRY = "refund-retry";
    /** 痕迹创建超过该时长仍无终态 ⇒ 耗尽转人工。 */
    static final long EXHAUST_AFTER_MINUTES = 30;
    /** 痕迹静默期：HTTP 正常链路最长几十秒，2 分钟内不动（防与主链并发双发）。 */
    static final long QUIET_MINUTES = 2;
    /** 悬挂痕迹告警的分页大小与单轮上限（触顶留断点，下一轮续扫）。 */
    static final int ALERT_PAGE_SIZE = 50;
    static final int ALERT_MAX_ROWS = 500;
    /** 告警轮转游标（operation_id 升序 + 队尾回绕）。 */
    private final java.util.concurrent.atomic.AtomicReference<String> alertRotationCursor =
            new java.util.concurrent.atomic.AtomicReference<>();

    private final PaymentOperationMapper paymentOperationMapper;
    private final OrderPaymentService orderPaymentService;
    private final WeChatRefundReconciler weChatRefundReconciler;
    private final ScheduledTaskService taskService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RefundResumeService refundResumeService;

    public RefundRetryScheduler(PaymentOperationMapper paymentOperationMapper,
                                OrderPaymentService orderPaymentService,
                                WeChatRefundReconciler weChatRefundReconciler,
                                ScheduledTaskService taskService) {
        this.paymentOperationMapper = paymentOperationMapper;
        this.orderPaymentService = orderPaymentService;
        this.weChatRefundReconciler = weChatRefundReconciler;
        this.taskService = taskService;
    }

    /** 只读查单与本地终态推进：每分钟，不重发渠道退款。 */
    @Scheduled(fixedRate = 60_000, initialDelay = 58_000)
    public void runQuery() {
        if (!taskService.tryBegin(REFUND_QUERY, 600)) {
            return;
        }
        run(REFUND_QUERY, () -> {
            int advanced = weChatRefundReconciler.advanceProcessingRefunds();
            int resumed = refundResumeService == null ? 0 : refundResumeService.resumePendingCompletedRefunds(20);
            int[] alert = alertStaleInitiated();
            return new Counts(0, advanced, resumed, 0, alert[0], alert[1]);
        });
    }

    /** 自动重发与耗尽转人工：每小时，动钱动作降频。 */
    @Scheduled(fixedRate = 3_600_000, initialDelay = 58_000)
    public void runRetry() {
        if (!taskService.tryBegin(REFUND_RETRY, 600)) {
            return;
        }
        run(REFUND_RETRY, () -> {
            int[] closed = closeStaleInitiated();
            int[] exhausted = exhaustOverdue();
            return new Counts(closed[0], 0, 0, exhausted[0], 0, closed[1] + exhausted[1]);
        });
    }

    private void run(String taskKey, Supplier<Counts> action) {
        long start = System.nanoTime();
        boolean failed = false;
        boolean finished = false;
        String summary = "无待闭环退款";
        try {
            Counts counts = action.get();
            // R19-B：逐笔失败此前只打日志、任务恒 SUCCESS——20 笔全失败时 summary 甚至是
            // 「无待闭环退款」。失败计数进 summary 并记 FAILED。
            failed = counts.failed() > 0;
            if (!failed && counts.closed() <= 0 && counts.advanced() <= 0
                    && counts.resumed() <= 0 && counts.exhausted() <= 0 && counts.alerted() <= 0) {
                return;
            }
            summary = "退款闭环 重发 " + counts.closed() + " 笔，查单推进 " + counts.advanced()
                    + " 笔，下游补跑 " + counts.resumed() + " 笔，耗尽转人工 " + counts.exhausted()
                    + " 笔，超时未收口告警 " + counts.alerted() + " 笔，失败 " + counts.failed() + " 笔";
            log.info("refund task={} closed={} advanced={} resumed={} exhausted={}", taskKey,
                    counts.closed(), counts.advanced(), counts.resumed(), counts.exhausted());
        } catch (Exception e) {
            failed = true;
            finished = true;
            taskService.finish(taskKey, "FAILED", e.getMessage(), start);
            throw e;
        } finally {
            if (!finished) {
                taskService.finish(taskKey, failed ? "FAILED" : "SUCCESS", summary, start);
            }
        }
    }

    /** 扫超时 REFUND_INITIATED → 查单/重发闭环；单笔失败不阻断。@return [闭环数, 失败数] */
    private int[] closeStaleInitiated() {
        Instant quietBefore = Instant.now().minusSeconds(QUIET_MINUTES * 60);
        List<PaymentOperation> stale = paymentOperationMapper.selectList(
                Wrappers.<PaymentOperation>lambdaQuery()
                        .eq(PaymentOperation::getStatus, "REFUND_INITIATED")
                        .isNotNull(PaymentOperation::getGatewayTradeNo)
                        .lt(PaymentOperation::getUpdatedAt, quietBefore)
                        .orderByAsc(PaymentOperation::getUpdatedAt)
                        .last("LIMIT 20"));
        int closed = 0;
        int failures = 0;
        for (PaymentOperation trace : stale) {
            try {
                if (orderPaymentService.retryFromInitiatedTrace(trace)) {
                    closed++;
                } else {
                    touch(trace);
                }
            } catch (Exception e) {
                // 2026-12-15 审查 P2：异常也要推后（updated_at 排序下的队头），
                // 否则这笔每轮都占窗口前排，把后面的痕迹永久饿死。
                failures++;
                touch(trace);
                log.warn("refund retry failed orderId={}: {}", trace.getOrderId(), e.getMessage());
            }
        }
        return new int[]{closed, failures};
    }

    /** 痕迹创建超 30 分钟仍无终态 ⇒ REFUND_FAILED + 告警转人工（按 created_at：touch 推后的 updated_at 不影响耗尽判定）。 */
    /** @return [耗尽数, 失败数] */
    private int[] exhaustOverdue() {
        Instant deadline = Instant.now().minusSeconds(EXHAUST_AFTER_MINUTES * 60);
        List<PaymentOperation> overdue = paymentOperationMapper.selectList(
                Wrappers.<PaymentOperation>lambdaQuery()
                        .eq(PaymentOperation::getStatus, "REFUND_INITIATED")
                        .lt(PaymentOperation::getCreatedAt, deadline)
                        .orderByAsc(PaymentOperation::getUpdatedAt)
                        .last("LIMIT 20"));
        int exhausted = 0;
        int failures = 0;
        for (PaymentOperation trace : overdue) {
            try {
                // BR4：先查渠道再置失败。SUCCESS ⇒ 走闭环而不是转人工；UNKNOWN ⇒ 本轮跳过，
                // 等下轮查单明确后再判，避免把「已退款成功但本地未收口」误标成失败。
                String channelStatus = orderPaymentService.queryInitiatedRefundStatus(trace);
                if ("UNKNOWN".equalsIgnoreCase(channelStatus)) {
                    // 2026-12-15 审查 P2：跳过前必须 touch —— 本方法按 updated_at 升序取 20 条，
                    // 不推后则这批 UNKNOWN 痕迹每轮都占满窗口，第 21 条起永远轮不到。
                    // 耗尽判定按 created_at，推后不影响它下轮仍会被扫到。
                    touch(trace);
                    log.warn("refund exhaust deferred: channel status unknown orderId={}", trace.getOrderId());
                    continue;
                }
                if ("SUCCESS".equalsIgnoreCase(channelStatus)
                        && orderPaymentService.retryFromInitiatedTrace(trace)) {
                    exhausted++;
                    continue;
                }
                orderPaymentService.markRefundFailed(trace, "超 " + EXHAUST_AFTER_MINUTES + " 分钟无终态");
                exhausted++;
            } catch (Exception e) {
                failures++;
                touch(trace);
                log.warn("refund exhaust failed orderId={}: {}", trace.getOrderId(), e.getMessage());
            }
        }
        return new int[]{exhausted, failures};
    }

    /** 处理过仍无终态的痕迹推后（updated_at 静默期重新计时；耗尽判定按 created_at 不受影响）。 */
    private void touch(PaymentOperation trace) {
        // F5：只对仍是 REFUND_INITIATED 的痕迹续命；已闭环/已失败的不许改回中间态。
        Instant now = Instant.now();
        if (paymentOperationMapper.touchIfInitiated(trace.getOperationId(), now) > 0) {
            trace.setUpdatedAt(now);
        }
    }

    /** 可选注入：超时未收口的退款痕迹走 ops_exception 去重告警（OPEN 期间不重发）。 */
    private OpsExceptionService opsExceptionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }

    /**
     * 只读巡检：{@code REFUND_INITIATED} 超 30 分钟仍无终态 ⇒ 报异常卡点。
     *
     * <p>🔴 2026-12-12 审查：{@code refund-retry} 任务按 DC-29（V376）默认停用，而 {@code refund-query}
     * 的扫描集不含 {@code REFUND_INITIATED} ⇒ 渠道退款超时/进程崩溃留下的痕迹**既不重发也不告警**，
     * 永久悬挂。这里只补「有人看得见」这一半：**不改任何资金状态、不重发渠道退款**，
     * 也不把痕迹置失败（置失败仍由 refund-retry 的 exhaustOverdue 负责，需运营台显式开启）。
     *
     * <p>2026-12-15 审查 P2：原先固定取 created_at 最旧 50 条，这 50 条只要一直未收口就每分钟
     * 占满窗口，第 51 条起永不告警。改为按 operation_id 轮转分页：触顶留断点、队尾回绕，
     * 单轮最多扫 {@link #ALERT_MAX_ROWS} 条，保证每条痕迹都能报到。
     */
    /** @return [告警数, 失败数] */
    private int[] alertStaleInitiated() {
        Instant deadline = Instant.now().minusSeconds(EXHAUST_AFTER_MINUTES * 60);
        String cursor = alertRotationCursor.get();
        boolean wrapped = false;
        int alerted = 0;
        int failures = 0;
        int scanned = 0;
        while (true) {
            String after = cursor;
            List<PaymentOperation> page = paymentOperationMapper.selectList(
                    Wrappers.<PaymentOperation>lambdaQuery()
                            .eq(PaymentOperation::getStatus, "REFUND_INITIATED")
                            .lt(PaymentOperation::getCreatedAt, deadline)
                            .gt(after != null && !after.isBlank(), PaymentOperation::getOperationId, after)
                            .orderByAsc(PaymentOperation::getOperationId)
                            .last("LIMIT " + ALERT_PAGE_SIZE));
            if (page.isEmpty()) {
                if (after == null || wrapped) {
                    cursor = null;
                    break;
                }
                // 游标已到队尾：回绕队首
                cursor = null;
                wrapped = true;
                continue;
            }
            for (PaymentOperation trace : page) {
                try {
                    if (opsExceptionService == null) {
                        failures++;
                        log.error("refund initiated trace unresolved opId={} orderId={} channel={}",
                                trace.getOperationId(), trace.getOrderId(), trace.getChannel());
                        continue;
                    }
                    opsExceptionService.report("REFUND_INITIATED_UNRESOLVED", "HIGH",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                    null, null, trace.getOrderId(), trace.getUserId()),
                            trace.getOperationId(),
                            "退款痕迹超 30 分钟无终态",
                            "opId=" + trace.getOperationId() + " 订单=" + trace.getOrderId()
                                    + " 渠道=" + trace.getChannel() + " 金额(分)=" + trace.getAmountCents()
                                    + "；refund-retry 任务默认停用（DC-29），该退款既未重发也未转人工，请人工核对渠道结果");
                    alerted++;
                } catch (Exception e) {
                    failures++;
                    log.warn("refund initiated alert failed opId={}: {}", trace.getOperationId(), e.toString());
                }
            }
            scanned += page.size();
            cursor = page.get(page.size() - 1).getOperationId();
            if (page.size() < ALERT_PAGE_SIZE) {
                // 本轮已到队尾：下轮从队首重扫
                cursor = null;
                break;
            }
            if (scanned >= ALERT_MAX_ROWS) {
                log.warn("refund initiated alert 触及单轮上限 {} 条，剩余痕迹下一轮从 opId={} 续扫",
                        ALERT_MAX_ROWS, cursor);
                break;
            }
        }
        alertRotationCursor.set(cursor);
        return new int[]{alerted, failures};
    }

    private record Counts(int closed, int advanced, int resumed, int exhausted, int alerted, int failed) {}
}

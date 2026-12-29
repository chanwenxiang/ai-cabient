package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 批次C上帝类增量拆分第一刀：自 {@link OrderPaymentService} 纯搬移的「已完成流水账本读面 +
 * 按行部分退款指纹查询/标记」方法簇。行为等价：事务边界、幂等键、金额口径、异常逐字不变；
 * {@link OrderPaymentService} 保留同名委托入口，调用方零改动。
 * 唯一依赖 {@link PaymentOperationMapper}，无状态。
 */
@Service
public class OrderPaymentLedgerService {
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String REFUND = "REFUND";

    private final PaymentOperationMapper paymentOperationRepository;

    public OrderPaymentLedgerService(PaymentOperationMapper paymentOperationRepository) {
        this.paymentOperationRepository = paymentOperationRepository;
    }

    /** 订单已完成支付流水的净入账（分），供争议免单等场景使用。 */
    public int netCompletedCents(String orderId) {
        return paymentOperationRepository.netCompletedCents(orderId);
    }

    /** 已完成扣款合计（分），不含退款。 */
    public int chargedCompletedCents(String orderId) {
        return paymentOperationRepository.chargedCompletedCents(orderId);
    }

    /**
     * F-9（CB-057）：把「这张单当初实际收到多少」冻结进 {@code paidAmountCents}。
     * 必须在**扣款成功之后**调用；退款、按行部分退、争议改单都不得再改写它，
     * 否则佣金基数会把同一笔退款扣两遍（{@link CommissionBaseCalc#netCents}）。
     * 冻结值定义与 V384 回填一致（COMPLETED 的 CHARGE/ADJUST_CHARGE/PREAUTH_CAPTURE 之和）；
     * 唯一差异见 {@link com.aicabinet.trade.mapper.PaymentOperationMapper#chargedCompletedCents}：
     * 本路径逐行 clamp、V384 原样求和，只影响历史上的负入账行（现网不产生）。
     * 只增不减：收入行只会被追加，重放本方法不会把已冻结的值改小。调用方负责 save。
     */
    public void freezePaidAmount(CabinetOrder order) {
        int gross = chargedCompletedCents(order.getOrderId());
        if (gross > order.getPaidAmountCents()) {
            order.setPaidAmountCents(gross);
        }
    }

    /** 已完成退款合计（分）。 */
    public int refundedCompletedCents(String orderId) {
        return paymentOperationRepository.refundedCompletedCents(orderId);
    }

    /**
     * C-03：整页批量聚合订单支付流水（一次查询），供列表/汇总读面与详情同一口径过账本。
     * 聚合规则严格复用 chargedCompletedCents/refundedCompletedCents 的逐行 clamp 语义。
     */
    public Map<String, OrderPaymentService.LedgerTotals> completedLedgerByOrderIds(Collection<String> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return new HashMap<>();
        }
        Map<String, int[]> acc = new HashMap<>();
        for (PaymentOperation op : paymentOperationRepository.findCompletedPaymentOpsByOrderIds(orderIds)) {
            if (op.getOrderId() == null || op.getOrderId().isBlank()) {
                continue;
            }
            int[] totals = acc.computeIfAbsent(op.getOrderId(), k -> new int[2]);
            if ("CHARGE".equals(op.getOperationType())
                    || "ADJUST_CHARGE".equals(op.getOperationType())
                    || "PREAUTH_CAPTURE".equals(op.getOperationType())) {
                totals[0] += Math.max(0, op.getAmountCents());
            } else if ("REFUND".equals(op.getOperationType())) {
                totals[1] += Math.max(0, op.getAmountCents());
            }
        }
        Map<String, OrderPaymentService.LedgerTotals> out = new HashMap<>();
        acc.forEach((orderId, totals) -> out.put(orderId, new OrderPaymentService.LedgerTotals(totals[0], totals[1])));
        return out;
    }

    /**
     * 按「订单 + 退款行集指纹」查已完成的退款流水（部分退重试恢复用）。
     *
     * <p>按行部分退款的幂等键是 {@code REFUND:<orderId>:<amount>:L:<fingerprint>}；
     * 重试时当前行集可能已被本地 prepare 扣减，无法先算出 amount，故用指纹前缀反查。</p>
     */
    public Optional<PaymentOperation> findCompletedRefundByFingerprint(String orderId, String fingerprint) {
        return findCompletedRefunds(orderId, fingerprint, null).stream().findFirst();
    }

    public Optional<PaymentOperation> findCompletedRefundByOperation(String orderId, String fingerprint,
                                                                     String clientRefundId) {
        return findCompletedRefunds(orderId, fingerprint, clientRefundId).stream().findFirst();
    }

    /**
     * 同一指纹最近一次退款请求的已完成金额合计（分）。组合支付会按渠道腿/余额腿分别落流水，
     * 重试判据必须汇总各腿，不能把最新一条渠道腿金额当成请求总额。
     */
    public int findCompletedRefundCentsByFingerprint(String orderId, String fingerprint) {
        return findCompletedRefundCentsByOperation(orderId, fingerprint, null);
    }

    public int findCompletedRefundCentsByOperation(String orderId, String fingerprint, String clientRefundId) {
        List<PaymentOperation> operations = findCompletedRefunds(orderId, fingerprint, clientRefundId).stream()
                .sorted(java.util.Comparator.comparing(
                        PaymentOperation::getCreatedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())))
                .toList();
        if (operations.isEmpty()) {
            return 0;
        }
        String latestBaseKey = baseRefundIdempotencyKey(operations.get(0).getIdempotencyKey());
        return operations.stream()
                .filter(op -> latestBaseKey.equals(baseRefundIdempotencyKey(op.getIdempotencyKey())))
                .mapToInt(PaymentOperation::getAmountCents)
                .sum();
    }

    private List<PaymentOperation> findCompletedRefunds(String orderId, String fingerprint,
                                                         String clientRefundId) {
        if (orderId == null || orderId.isBlank() || fingerprint == null || fingerprint.isBlank()) {
            return List.of();
        }
        var query = Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getOrderId, orderId)
                .eq(PaymentOperation::getOperationType, REFUND)
                .eq(PaymentOperation::getStatus, STATUS_COMPLETED)
                .likeRight(PaymentOperation::getIdempotencyKey, "REFUND:" + orderId + ":")
                .like(PaymentOperation::getIdempotencyKey, ":L:" + fingerprint)
                .orderByDesc(PaymentOperation::getCreatedAt);
        List<PaymentOperation> operations = paymentOperationRepository.selectList(query);
        if (clientRefundId == null || clientRefundId.isBlank()) {
            return operations;
        }
        List<String> exactSuffixes = RefundIdempotencyKeys.candidateClientSuffixes(clientRefundId);
        return operations.stream()
                .filter(op -> {
                    String baseKey = baseRefundIdempotencyKey(op.getIdempotencyKey());
                    return baseKey != null && exactSuffixes.stream().anyMatch(baseKey::endsWith);
                })
                .toList();
    }

    private static String baseRefundIdempotencyKey(String idempotencyKey) {
        return idempotencyKey == null ? null
                : idempotencyKey.replaceAll(":(BALANCE|WECHAT|ALIPAY)$", "");
    }

    /** 部分退 prepare 已提交的本地标记（与 prepare 同事务写入，用于重试时跳过二次扣行）。 */
    public static final String PARTIAL_REFUND_PREPARED_MARKER = "[LOCAL_PREPARED]";

    @Transactional
    public void markPartialRefundPrepared(String orderId, String fingerprint) {
        markPartialRefundPrepared(orderId, fingerprint, null);
    }

    @Transactional
    public void markPartialRefundPrepared(String orderId, String fingerprint, String clientRefundId) {
        // CONCURRENCY: 调用方在 prepare 事务持订单 FOR UPDATE；按稳定操作号定位唯一完成流水，重复标记幂等。
        findCompletedRefundByOperation(orderId, fingerprint, clientRefundId).ifPresent(op -> {
            String reason = op.getReason() == null ? "" : op.getReason();
            if (!reason.contains(PARTIAL_REFUND_PREPARED_MARKER)) {
                op.setReason(reason + " " + PARTIAL_REFUND_PREPARED_MARKER);
                paymentOperationRepository.updateById(op);
            }
        });
    }

    public boolean isPartialRefundPrepared(String orderId, String fingerprint) {
        return isPartialRefundPrepared(orderId, fingerprint, null);
    }

    public boolean isPartialRefundPrepared(String orderId, String fingerprint, String clientRefundId) {
        return findCompletedRefundByOperation(orderId, fingerprint, clientRefundId)
                .map(op -> op.getReason() != null
                        && op.getReason().contains(PARTIAL_REFUND_PREPARED_MARKER))
                .orElse(false);
    }

    /** 本笔按行部分退款是否已完成本地下游收尾（以该笔流水的 refundContextJson.downstreamStatus=DONE 为准，兼容组合支付多腿）。 */
    public boolean isPartialRefundFinalized(String orderId, String fingerprint, String clientRefundId) {
        List<PaymentOperation> operations = findCompletedRefunds(orderId, fingerprint, clientRefundId).stream()
                .sorted(java.util.Comparator.comparing(
                        PaymentOperation::getCreatedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())))
                .toList();
        if (operations.isEmpty()) {
            return false;
        }
        String latestBaseKey = baseRefundIdempotencyKey(operations.get(0).getIdempotencyKey());
        return operations.stream()
                .filter(op -> latestBaseKey.equals(baseRefundIdempotencyKey(op.getIdempotencyKey())))
                .map(PaymentOperation::getRefundContextJson)
                .map(RefundResumeService::parseOrderContext)
                .flatMap(Optional::stream)
                .anyMatch(ctx -> "DONE".equals(ctx.downstreamStatus()));
    }

    /** 已完成部分退款的续跑上下文（异参重放校验用：责任方/reasonCode/回库口径）。 */
    public Optional<RefundResumeService.OrderRefundContext> findPartialRefundContext(
            String orderId, String fingerprint, String clientRefundId) {
        return findCompletedRefundByOperation(orderId, fingerprint, clientRefundId)
                .map(PaymentOperation::getRefundContextJson)
                .flatMap(RefundResumeService::parseOrderContext);
    }

    /** 按 resumeToken 查续跑上下文（finalize 成本归属以首次落库上下文为准，不读可被重放改写的订单戳记）。 */
    public Optional<RefundResumeService.OrderRefundContext> findRefundContextByToken(
            String orderId, String resumeToken) {
        if (orderId == null || orderId.isBlank() || resumeToken == null || resumeToken.isBlank()) {
            return Optional.empty();
        }
        List<PaymentOperation> operations = paymentOperationRepository.selectList(
                Wrappers.<PaymentOperation>lambdaQuery()
                        .eq(PaymentOperation::getOrderId, orderId)
                        .eq(PaymentOperation::getOperationType, REFUND)
                        .isNotNull(PaymentOperation::getRefundContextJson)
                        .orderByDesc(PaymentOperation::getCreatedAt)
                        .last("LIMIT 20"));
        return operations.stream()
                .map(PaymentOperation::getRefundContextJson)
                .map(RefundResumeService::parseOrderContext)
                .flatMap(Optional::stream)
                .filter(ctx -> resumeToken.equals(ctx.resumeToken()))
                .findFirst();
    }

    /** L2-1：卡单痕迹查询（CHARGE_PENDING 超时告警巡检用）。 */
    public java.util.List<PaymentOperation> findStaleChargePending(java.time.Instant cutoff, int limit) {
        return paymentOperationRepository.findStaleChargePending(cutoff, limit);
    }

    /** MA-284：退款同步已扣账（账本 RECHARGE_REFUND 流水）但订单 refunded_cents 未推进的单，供告警巡检。 */
    public java.util.List<java.util.Map<String, Object>> findRefundSyncNotAdvanced(int limit) {
        return paymentOperationRepository.findRefundSyncNotAdvanced(limit);
    }

    /** F3：渠道已扣（痕迹带渠道单号已 FINALIZED）但本地无 COMPLETED 扣款流水的单，供告警巡检。 */
    public java.util.List<PaymentOperation> findSettledButUnbooked(int limit) {
        return paymentOperationRepository.findSettledButUnbooked(limit);
    }
}

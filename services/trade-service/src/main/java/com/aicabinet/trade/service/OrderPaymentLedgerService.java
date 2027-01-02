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
     * 显式「历史冻结基数」标记行的 operation_type（只作来源标记，**不计入任何金额口径**：
     * netCompletedCents / chargedCompletedCents / refundedCompletedCents 都按显式类型集合过滤，
     * 不含本类型）。由人工核验后的修复路径写入（{@link #recordHistoricalBase}）。
     */
    public static final String HISTORICAL_BASE = "HISTORICAL_BASE";

    /**
     * F-9（CB-057）：把「这张单当初实际收到多少」冻结进 {@code paidAmountCents}。
     * 必须在**扣款成功之后**调用；退款、按行部分退、争议改单都不得再改写它，
     * 否则佣金基数会把同一笔退款扣两遍（{@link CommissionBaseCalc#netCents}）。
     * 冻结值只由**显式来源**推进：流水毛额 + 显式历史基数（{@link #HISTORICAL_BASE} 标记行）。
     * 只增不减：收入行只会被追加，重放本方法不会把已冻结的值改小。调用方负责 save。
     */
    public void freezePaidAmount(CabinetOrder order) {
        int gross = Math.max(0, chargedCompletedCents(order.getOrderId()));
        int base = Math.max(0, historicalBaseCents(order.getOrderId()));
        int target = frozenPaidAfter(order.getPaidAmountCents(), gross, base);
        if (target > order.getPaidAmountCents()) {
            order.setPaidAmountCents(target);
        }
    }

    /**
     * 冻结毛额推进规则（纯函数；{@code PayScoreOrderNotifyService} 内联等价复用，避免它依赖本服务）。
     *
     * <p>P1-2（2026-12-31 复审）：<b>不再做「paid + gross」推断式叠加</b>——那种叠加分不清
     * 哪个数是历史冻结基数、哪个是本次入账毛额（来源不可区分 ⇒ finalize 拿同一个计算结果自证足额）。
     * 现在只认两类**显式来源**：已完成扣款流水毛额、显式历史基数标记行（{@link #HISTORICAL_BASE}），
     * 两者互斥不相交（标记行不进任何金额口径），所以 {@code gross + base} 就是独立来源的毛额实收。
     * 既有冻结值（旧版本写入的 paid）只做「只增不减」的保留，不参与推进计算。
     *
     * @param currentPaidCents     当前 {@code paid_amount_cents}
     * @param ledgerGrossCents     已完成扣款流水毛额（CHARGE/ADJUST_CHARGE/PREAUTH_CAPTURE）
     * @param historicalBaseCents  显式历史基数标记行之和
     * @return 推进后的冻结毛额（≥ currentPaidCents，只增不减）
     */
    public static int frozenPaidAfter(int currentPaidCents, int ledgerGrossCents, int historicalBaseCents) {
        int explicit = Math.max(0, ledgerGrossCents) + Math.max(0, historicalBaseCents);
        return Math.max(Math.max(0, currentPaidCents), explicit);
    }

    /**
     * 显式历史冻结基数（分）：人工核验后补记的 {@code HISTORICAL_BASE} 行之和。
     * 仅限修复路径（{@link #recordHistoricalBase} / 恢复 SQL）写入；只读路径拿它做**独立来源**核验。
     */
    public int historicalBaseCents(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return 0;
        }
        List<PaymentOperation> rows = paymentOperationRepository.selectList(
                Wrappers.<PaymentOperation>lambdaQuery()
                        .eq(PaymentOperation::getOrderId, orderId)
                        .eq(PaymentOperation::getOperationType, HISTORICAL_BASE)
                        .eq(PaymentOperation::getStatus, STATUS_COMPLETED));
        if (rows == null) {
            return 0;
        }
        int sum = 0;
        for (PaymentOperation op : rows) {
            // 防御式再过滤一遍（查询条件已带三列；若上游返回未过滤的行也不能把别的类型算进来）
            if (!HISTORICAL_BASE.equals(op.getOperationType())
                    || !STATUS_COMPLETED.equals(op.getStatus())
                    || !orderId.equals(op.getOrderId())) {
                continue;
            }
            Integer amount = op.getAmountCents();
            sum += Math.max(0, amount == null ? 0 : amount);
        }
        return sum;
    }

    /**
     * 记一条显式历史基数标记（幂等键 {@code HISTORICAL_BASE:<orderId>}，重复调用只落一行）。
     * 只允许人工核验后的修复路径调用（运营改单/恢复 SQL），金额必须与冻结实收的「无流水部分」一致。
     */
    public void recordHistoricalBase(String orderId, int amountCents, String reason) {
        if (orderId == null || orderId.isBlank() || amountCents <= 0) {
            return;
        }
        String idemKey = HISTORICAL_BASE + ":" + orderId;
        if (paymentOperationRepository.findByIdempotencyKey(idemKey).isPresent()) {
            return;
        }
        PaymentOperation op = new PaymentOperation();
        op.setOperationId(com.aicabinet.trade.util.BizIds.nextNumeric());
        op.setOrderId(orderId);
        op.setOperationType(HISTORICAL_BASE);
        op.setAmountCents(amountCents);
        op.setChannel("HISTORICAL");
        op.setStatus(STATUS_COMPLETED);
        op.setIdempotencyKey(idemKey);
        op.setReason(reason == null ? "历史无流水已付基数（人工核验补记）" : reason);
        paymentOperationRepository.save(op);
    }

    /**
     * 独立来源的毛额实收（分）= 流水毛额 + 显式历史基数标记行。
     * <b>finalize（置 PAID）只认这一口径</b>：它是从行记录算出来的，不是「本事务刚写进
     * paid_amount_cents 的那个数」，因此不会被同一计算结果自证足额。
     */
    public int independentGrossReceivedCents(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return 0;
        }
        return Math.max(0, chargedCompletedCents(orderId)) + Math.max(0, historicalBaseCents(orderId));
    }

    /** 已退总额（分）= max(流水退款合计, 订单 refunded_cents)。 */
    public int refundedTotalCents(CabinetOrder order) {
        if (order == null) {
            return 0;
        }
        int ledgerRefunded = Math.max(0, refundedCompletedCents(order.getOrderId()));
        return Math.max(ledgerRefunded, Math.max(0, order.getRefundedCents()));
    }

    /** 独立来源的净实收（分）= max(0, 独立毛额实收 − 已退总额)。finalize 的足额判据。 */
    public int independentNetReceivedCents(CabinetOrder order) {
        if (order == null) {
            return 0;
        }
        return Math.max(0, independentGrossReceivedCents(order.getOrderId()) - refundedTotalCents(order));
    }

    /**
     * 可原路退金额（分）= max(0, 流水毛额 − 已退总额)。
     * 免单/全额退的「应退总额」必须用它（流水腿能真退回去的钱），不能拿有效实收（含无流水冻结基数）。
     */
    public int refundableCents(CabinetOrder order) {
        if (order == null) {
            return 0;
        }
        return Math.max(0, Math.max(0, chargedCompletedCents(order.getOrderId())) - refundedTotalCents(order));
    }

    /** 未物化的冻结基数（分）= 冻结实收 超出 独立来源毛额 的部分（来源不明，需人工核验补记）。 */
    public int unmaterializedBaseCents(CabinetOrder order) {
        if (order == null) {
            return 0;
        }
        return Math.max(0, order.getPaidAmountCents() - independentGrossReceivedCents(order.getOrderId()));
    }

    /**
     * 已全额退款：毛额收过钱（独立来源毛额 或 冻结实收）且已退 ≥ 毛额。
     * 该状态下不得再扣款、不得再走支付分全额完结（P1-4，2026-12-31 复审）。
     */
    public boolean fullyRefunded(CabinetOrder order) {
        if (order == null) {
            return false;
        }
        int gross = Math.max(independentGrossReceivedCents(order.getOrderId()),
                Math.max(0, order.getPaidAmountCents()));
        return gross > 0 && refundedTotalCents(order) >= gross;
    }

    /**
     * 有效实收净额（分）——状态对齐/报价口径（P1-2，2026-12-31；P1-4 复审补来源）：
     * {@code max(0, max(独立来源毛额, 冻结实收) − 已退总额)}（**取 max 不取 sum**；
     * 不再与「流水净额」取 max——见方法内 A 注释）。
     *
     * <p>为什么取 max 不取 sum：同一笔钱常常既落了 {@code payment_operation} 又冻结进
     * {@code paid_amount_cents}，相加会把一笔钱算两遍（多扣/误催/误关单的根因）。
     * 冻结实收是历史支付事实（P0-2 的状态对齐要靠它）；但**收口置 PAID 的证据**走
     * {@link #independentNetReceivedCents(CabinetOrder)}，不拿本方法的结果自证。
     *
     * <p>覆盖面：补缴差额（prepare/remainingChargeCents）、争议结案对齐、撤回报价、
     * ASYNC 复检、关单守卫、催缴金额、退款预估、免单退款金额。
     */
    public int effectivePaidNetCents(CabinetOrder order) {
        if (order == null) {
            return 0;
        }
        // A（2026-12-31 第三轮复审）：只保留单一公式 max(0, 毛额基准 − 已退总额)。
        // 旧实现 max(流水净额, 毛额基准 − 已退) 里「流水净额」不扣订单列 excess 已退
        // （流水 CHARGE 1000、订单 refunded_cents=300、流水无 REFUND 行 ⇒ 流水净额 1000），
        // max 取到 1000 ⇒ 报价少收 / 催缴少报 / 免单 waived 虚高。
        // 毛额基准 ≥ 流水毛额、已退总额 ≥ 流水退款 恒成立，故本式单调覆盖两者，不再需要 max。
        int gross = Math.max(independentGrossReceivedCents(order.getOrderId()),
                Math.max(0, order.getPaidAmountCents()));
        return Math.max(0, gross - refundedTotalCents(order));
    }

    /** 已完成退款合计（分）。 */
    public int refundedCompletedCents(String orderId) {
        return paymentOperationRepository.refundedCompletedCents(orderId);
    }

    /**
     * 未收金额（分）——催缴**单一口径**（A3，2027-01-02 复审）：{@code max(0, 应付 − 有效实收)}。
     *
     * <p>小程序订阅（含回退模板）/公众号/自动短信/电话档/批量催缴都必须用它，
     * 不得各自按应付全额算（已付足/部分已付单会被误催、金额报高）。</p>
     */
    public int unpaidCents(CabinetOrder order) {
        if (order == null) {
            return 0;
        }
        return Math.max(0, Math.max(0, order.getTotalAmountCents()) - effectivePaidNetCents(order));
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

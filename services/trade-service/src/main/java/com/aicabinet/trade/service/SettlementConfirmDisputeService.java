package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 争议确认清单（从 {@link SettlementService} 拆出，降低上帝类体积）。
 * 锁/落单委托 {@link SettlementService}；行改/DTO 委托 {@link SettlementOrderSupport}。
 */
@Service
public class SettlementConfirmDisputeService {

    private static final Logger log = LoggerFactory.getLogger(SettlementConfirmDisputeService.class);

    /** R20-6：可改单的订单状态白名单（钱收到且未退款）。 */
    private static final Set<String> ADJUSTABLE_STATUS = Set.of("PAID", "PENDING", "DISPUTED");

    /** U-B2：服务商分账退款回退（setter 可选注入；开关关时 markRefundReturn 直接返回空）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProviderProfitSharingService providerProfitSharingService;

    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final OrderPaymentService orderPaymentService;
    private final InventoryService inventoryService;
    private final UserValidationService userValidationService;
    private final RevenueSplitService revenueSplitService;
    private final SettlementService settlement;
    private final SettlementOrderSupport orderSupport;
    private final OpsAlertDispatcher alertDispatcher;
    private final OpsExceptionService opsExceptionService;
    private final CouponService couponService;
    /** N-002：争议改单重算券抵扣后同步平台券成本台账。 */
    private final PlatformCouponCostLedgerService platformCouponCostLedgerService;
    private final SettlementConfirmDisputeService self;

    public SettlementConfirmDisputeService(ShoppingSessionMapper sessionRepository,
                                           CabinetOrderMapper orderRepository,
                                           OrderPaymentService orderPaymentService,
                                           InventoryService inventoryService,
                                           UserValidationService userValidationService,
                                           RevenueSplitService revenueSplitService,
                                           OpsAlertDispatcher alertDispatcher,
                                           OpsExceptionService opsExceptionService,
                                           @Lazy SettlementService settlement,
                                           SettlementOrderSupport orderSupport,
                                           CouponService couponService,
                                           PlatformCouponCostLedgerService platformCouponCostLedgerService,
                                           @Lazy SettlementConfirmDisputeService self) {
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.orderPaymentService = orderPaymentService;
        this.inventoryService = inventoryService;
        this.userValidationService = userValidationService;
        this.revenueSplitService = revenueSplitService;
        this.settlement = settlement;
        this.orderSupport = orderSupport;
        this.alertDispatcher = alertDispatcher;
        this.opsExceptionService = opsExceptionService;
        this.couponService = couponService;
        this.platformCouponCostLedgerService = platformCouponCostLedgerService;
        this.self = self;
    }

    /**
     * 争议确认清单。无外层长事务包裹支付渠道：
     * 首次落单仍同事务 {@code chargeOrder}；改单为库存短事务 → 支付差额 → 状态短事务。
     *
     * <p>审计 P2-3：{@code applyPaymentDelta} 内含独立短事务（渠道差额已扣/退即落账），若随后
     * {@code finalizeConfirmDispute} 失败，出现「钱已动、订单行/状态未对齐」——此时必须发 HIGH
     * 告警转人工，不能只把异常往上抛（原实现无任何告警，账实漂移隐形）。告警失败不影响异常传播。</p>
     */
    public SettlementService.ConfirmDisputeResult confirmDisputedItems(
            ShoppingSession session,
            List<RecognizedItem> items) {
        return settlement.runWithSessionSettleLock(session.getSessionId(), () -> {
            ConfirmDisputePrep prep = self.prepareConfirmDispute(session.getSessionId(), items);
            if (prep.firstChargeDone() || prep.noChange()) {
                return prep.result();
            }
            if (prep.paymentDelta() != 0) {
                try {
                    orderPaymentService.applyPaymentDelta(prep.order(), prep.paymentDelta());
                    return self.finalizeConfirmDispute(prep);
                } catch (RuntimeException e) {
                    alertOnAdjustMismatch(prep, e);
                    throw e;
                }
            }
            return self.finalizeConfirmDispute(prep);
        });
    }

    /** 渠道差额已落账后的收尾失败：检账并告警（ADJUST_CHARGE:FINALIZED 存在即「钱已动」）。 */
    private void alertOnAdjustMismatch(ConfirmDisputePrep prep, RuntimeException cause) {
        try {
            orderSupport.hydrateOrderLines(prep.order());
            String summary = "争议确认补差后收尾失败，需人工对账：orderId=" + prep.order().getOrderId()
                    + " sessionId=" + prep.session().getSessionId()
                    + " delta=" + prep.paymentDelta() + "分"
                    + " original=" + prep.originalPayable() + "分"
                    + " final=" + prep.finalTotal() + "分"
                    + " cause=" + cause.getMessage();
            log.error("dispute confirm finalize failed after payment delta applied {}", summary, cause);
            // 审计 P2-3 复核修正：除渠道广播外必须落 ops 异常留痕（HIGH），保证运营台可见可认领
            opsExceptionService.report("DISPUTE_ADJUST_MISMATCH", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, prep.session().getSessionId(), prep.order().getOrderId(), null),
                    "争议补差账实漂移待人工", summary);
            alertDispatcher.send("DISPUTE", "争议补差账实漂移待人工", summary);
        } catch (RuntimeException alertEx) {
            log.warn("dispute adjust mismatch alert dispatch failed orderId={}: {}",
                    prep.order().getOrderId(), alertEx.toString());
        }
    }

    record ConfirmDisputePrep(
            boolean firstChargeDone,
            SettlementService.ConfirmDisputeResult result,
            CabinetOrder order,
            int originalPayable,
            int finalTotal,
            int paymentDelta,
            ShoppingSession session,
            List<RecognizedItem> oldItems,
            List<RecognizedItem> newItems,
            java.util.Map<String, String> batchBySku,
            boolean noChange) {
        static ConfirmDisputePrep firstCharge(SettlementService.ConfirmDisputeResult result) {
            return new ConfirmDisputePrep(true, result, null, 0, 0, 0,
                    null, null, null, null, false);
        }

        static ConfirmDisputePrep adjust(CabinetOrder order, int originalPayable, int finalTotal, int paymentDelta,
                                         ShoppingSession session,
                                         List<RecognizedItem> oldItems,
                                         List<RecognizedItem> newItems,
                                         java.util.Map<String, String> batchBySku) {
            return new ConfirmDisputePrep(false, null, order, originalPayable, finalTotal, paymentDelta,
                    session, oldItems, newItems, batchBySku, false);
        }

        /** 审计 §10#61：货集与库中一致 = 无实质变更（重放），直接回当前订单、不动钱不动行。 */
        static ConfirmDisputePrep noop(SettlementService.ConfirmDisputeResult result) {
            return new ConfirmDisputePrep(false, result, null, 0, 0, 0,
                    null, null, null, null, true);
        }
    }

    /**
     * F3b：首扣腿不再包在外层事务里——先做一次无锁读判定，无订单直接交给
     * {@link SettlementService#finalizeOrder}（它自己 prepare → charge → finalize）；
     * 有订单才进 {@link #prepareAdjustInTx} 短事务做 forUpdate 计算。
     */
    public ConfirmDisputePrep prepareConfirmDispute(String sessionId,
                                                    List<RecognizedItem> items) {
        if (items == null || items.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DISPUTE_ITEMS_REQUIRED);
        }
        ShoppingSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (DeviceValidationService.isNonConsumerSession(session)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.NON_CONSUMER_SESSION_NOT_SETTLEABLE);
        }
        var existing = orderRepository.findBySessionId(sessionId);
        if (existing.isEmpty()) {
            OrderReadModel order = settlement.finalizeOrder(session, items);
            int amount = order.totalAmountCents();
            return ConfirmDisputePrep.firstCharge(
                    new SettlementService.ConfirmDisputeResult(order, 0, amount, amount));
        }
        return self.prepareAdjustInTx(sessionId, items);
    }

    /** 改单准备（短事务）：只做 forUpdate 读取与纯计算，不写库存/订单。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
            noRollbackFor = {BalanceInsufficientException.class})
    public ConfirmDisputePrep prepareAdjustInTx(String sessionId, List<RecognizedItem> items) {
        sessionRepository.findByIdForUpdate(sessionId);
        ShoppingSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (DeviceValidationService.isNonConsumerSession(session)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.NON_CONSUMER_SESSION_NOT_SETTLEABLE);
        }
        CabinetOrder order = orderRepository.findBySessionId(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "订单已被并发处理，请刷新后重试"));
        orderSupport.hydrateOrderLines(order);
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_ALREADY_REFUNDED);
        }
        requireAdjustableStatus(order);

        List<RecognizedItem> oldItems = order.getLines().stream()
                .map(l -> new RecognizedItem(l.getSkuId(), l.getQuantity(),
                        l.getConfidence() != null ? l.getConfidence() : 1f))
                .toList();
        var batchBySku = order.getLines().stream()
                .filter(l -> l.getBatchNo() != null && !l.getBatchNo().isBlank())
                .collect(Collectors.toMap(com.aicabinet.trade.domain.CabinetOrderLine::getSkuId, com.aicabinet.trade.domain.CabinetOrderLine::getBatchNo, (a, b) -> a, java.util.HashMap::new));

        int originalPayable = order.getTotalAmountCents();
        // A1 残留1（2027-01-02 复审）：delta 口径看**有效实收净额**，不是「新应付 − 原应付」——
        // 部分已付/历史冻结实收的订单按原价差算会少收（实付 400 的单改价到 1600 只补 600 ⇒
        // 实收 1000 ≠ 应付 1600）。必须在 applyItemsToOrder 改 total 之前读。
        int effectivePaidCents = Math.max(0, orderPaymentService.effectivePaidNetCents(order));
        // 审计 §10#61：重放同一次争议确认时货集与库中完全一致 ⇒ 无实质变更。原实现仍会走
        // 「按当前目录价/券规则重算 → delta → ADJUST_CHARGE:{orderId}:{delta}」：价格或券一变
        // 就算出**新的** delta（新幂等键），重放即二次扣款。货集未变直接早退，不 charge 不改行。
        // ⚠️ DISPUTED 除外：该状态还要靠 finalize 落到 PAID（关单），不能早退。
        if (!"DISPUTED".equals(order.getStatus()) && sameItemSet(order.getLines(), items)) {
            log.info("dispute confirm no change, skip adjust session={} order={} total={}",
                    sessionId, order.getOrderId(), originalPayable);
            return ConfirmDisputePrep.noop(new SettlementService.ConfirmDisputeResult(
                    orderSupport.toDto(order), originalPayable, originalPayable, 0));
        }
        // 成交即定价：原单已有行沿用其活动决策，改单不读当前活动（P2-4 的根因）
        orderSupport.applyItemsToOrder(order, items,
                SettlementOrderSupport.preservedActivityFromLines(order.getLines()));
        orderSupport.recalculatePayableAfterLineChange(order);
        int finalTotal = order.getTotalAmountCents();
        int delta = finalTotal - effectivePaidCents;
        // A1 残留1：改单加价且订单冻结实收含**未物化基数**（无流水也无 HISTORICAL_BASE 标记）⇒
        // 扣款前拦截（用**新应付**判足额）：一分未扣 + HIGH 转人工，不再先扣 ADJUST_CHARGE 再 409。
        if (delta > 0) {
            orderPaymentService.guardUnmaterializedBaseBeforeCharge(order, finalTotal);
        }

        // 先校验余额再动库存/支付，避免 412 触发 UnexpectedRollbackException（BUG-007）
        if (delta > 0 && !userValidationService.canChargeViaPasswordFree(
                session.getUserId(), session.getEntryChannel())) {
            userValidationService.validateSufficientBalanceForCharge(session.getUserId(), delta);
        }

        log.info("dispute confirm prepare session={} order={} original={} final={} delta={}",
                sessionId, order.getOrderId(), originalPayable, finalTotal, delta);
        return ConfirmDisputePrep.adjust(order, originalPayable, finalTotal, delta,
                session, oldItems, items, batchBySku);
    }

    /**
     * 请求货集是否与库中现有行完全一致（按 SKU 汇总数量比较、忽略顺序）。
     *
     * <p>审计 §10#61：这是「同一次改单重放」的判据——货没变就说明这次确认没有实质变更，
     * 不该再按当前价格重算差额（那正是重放二次扣款的入口）。空集/无行一律视为「有变更」，
     * 交给后续校验按 400/409 报出。</p>
     */
    static boolean sameItemSet(java.util.List<com.aicabinet.trade.domain.CabinetOrderLine> lines,
                               java.util.List<RecognizedItem> items) {
        if (lines == null || lines.isEmpty() || items == null || items.isEmpty()) {
            return false;
        }
        java.util.Map<String, Integer> persisted = new java.util.HashMap<>();
        for (var line : lines) {
            if (line.getSkuId() != null) {
                persisted.merge(line.getSkuId(), line.getQuantity(), Integer::sum);
            }
        }
        java.util.Map<String, Integer> requested = new java.util.HashMap<>();
        for (RecognizedItem item : items) {
            if (item == null || item.skuId() == null) {
                return false;
            }
            requested.merge(item.skuId(), Math.max(0, item.quantity()), Integer::sum);
        }
        return !persisted.isEmpty() && persisted.equals(requested);
    }

    /**
     * R20-6（2026-11-12）：改单只对「钱收过、且没退过」的订单成立。
     *
     * <p>原实现只挡 REFUNDED，于是两条真实资损路径能走通：
     * ① CANCELLED 单确认改单 → 差额扣款成功但订单仍是 CANCELLED（收入消失、货已出）；
     * ② PARTIAL_REFUNDED 单确认改单 → 差额 ≈ 已退额（因为 total 是全量重算），**重复收款**。
     * 白名单与「refundedCents=0」双条件：改单是纠正金额，不是二次收款通道。</p>
     */
    private static void requireAdjustableStatus(CabinetOrder order) {
        String status = order.getStatus() == null ? "" : order.getStatus().toUpperCase(Locale.ROOT);
        int refunded = Math.max(0, order.getRefundedCents());
        if (!ADJUSTABLE_STATUS.contains(status) || refunded > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "订单当前状态不支持争议改单（status=" + status + "，已退 " + refunded + " 分）");
        }
    }

    @Transactional
    public SettlementService.ConfirmDisputeResult finalizeConfirmDispute(ConfirmDisputePrep prep) {
        CabinetOrder order = orderRepository.findByIdForUpdate(prep.order().getOrderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        orderSupport.hydrateOrderLines(order);
        // 重放行改（与 prepare 同口径；结算分布式锁期间数据不变），再执行库存调整（C06）
        orderSupport.applyItemsToOrder(order, prep.newItems(),
                SettlementOrderSupport.preservedActivityFromLines(order.getLines()));
        orderSupport.recalculatePayableAfterLineChange(order);
        // P3-待定①（口径 B，拍板材料 docs/PENDING_DECISIONS_5_2026-11-13.md，2026-11-13）：
        // 改单后券未产生任何折扣（被活动覆盖——CB-082，或跌破门槛）→ 返还券并清订单券链接；
        // 已产生折扣的维持 USED（CB-045 已享受不退）。放在 finalize（写路径）；prepare 只读不动券。
        // 金额基线不受影响：折扣本就为 0，返还只改券状态与订单链接。
        couponService.restoreUnappliedCouponOnOrder(order);
        if ("DISPUTED".equals(order.getStatus())) {
            // A1 残留1（2027-01-02 复审）：DISPUTED→PAID 必须有**足额实收证据**（独立来源净实收
            // = 流水毛额 + 显式 HISTORICAL_BASE − 已退 ≥ 应付）；证据不足不得置 PAID、不得分账
            // （旧实现直接 setStatus(PAID) + 分账：少收 600 的单也被落成已支付并冻结分账）。
            int payable = Math.max(0, order.getTotalAmountCents());
            int netEvidence = orderPaymentService.independentNetReceivedCents(order);
            if (payable > 0 && netEvidence < payable) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "争议改单收口证据不足（独立来源净实收 " + netEvidence + " 分 < 应付 " + payable
                                + " 分），订单保持 DISPUTED，不置已支付、不分账；请先补足实收或核验历史基数");
            }
            order.setStatus("PAID");
        }
        if (order.isInventoryDeducted()) {
            var adjustedBatches = inventoryService.adjustForOrder(
                    prep.session().getDeviceId(), prep.oldItems(), prep.newItems(), prep.batchBySku(),
                    order.getOrderId());
            SettlementOrderSupport.applyBatchNos(order, adjustedBatches);
        } else {
            var deductedBatches = inventoryService.deductForOrder(
                    prep.session().getDeviceId(), prep.newItems(), order.getOrderId());
            SettlementOrderSupport.applyBatchNos(order, deductedBatches);
            order.setInventoryDeducted(true);
        }
        if (prep.paymentDelta() != 0) {
            // V605：责任方读订单行戳记（争议 prepare 阶段落库）。
            revenueSplitService.adjustSplitAfterOrderChange(order, prep.originalPayable(),
                    order.getRefundResponsibilityParty());
        }
        // U-B2：改单退差（delta<0，渠道退款已在 applyPaymentDelta 成功）时平台抽成
        // 按退差比例回退，与 finalize 同事务落台账、渠道回退 afterCommit。事件键含
        // 原价→新价：改单要求 refundedCents=0，退差后不可再改单，同键重放即同一事件。
        // delta>0 补扣的新增平台费不在此处理（分账指令总额口径待服务商联调拍板）。
        if (providerProfitSharingService != null && prep.paymentDelta() < 0) {
            providerProfitSharingService.markRefundReturn(order.getOrderId(),
                    "ADJUST:" + order.getOrderId() + ":" + prep.originalPayable()
                            + "->" + prep.finalTotal(),
                    -prep.paymentDelta());
        }
        orderRepository.save(order);
        // N-002：改单后券抵扣已按门槛重算（或清零返还），同步平台券成本台账。
        platformCouponCostLedgerService.syncCostForOrder(order);
        orderSupport.replaceOrderLines(order);
        log.info("dispute confirm finalize order={} original={} final={} delta={}",
                order.getOrderId(), prep.originalPayable(), prep.finalTotal(), prep.paymentDelta());
        return new SettlementService.ConfirmDisputeResult(
                orderSupport.toDto(order), prep.originalPayable(), prep.finalTotal(), prep.paymentDelta());
    }
}

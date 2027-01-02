package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 微信支付分「订单事件」回调处理（CB-064 四步之④的收尾）。
 *
 * <p>完结后微信进入 {@code USER_PAYING} 异步扣款并自动催收（平台侧），本地闭环：
 * <ul>
 *   <li>{@code DONE}（扣款成功）→ 订单置 PAID + 补 CHARGE 流水 + 清欠款计数；</li>
 *   <li>{@code USER_PAYING}（待支付）→ 维持 PENDING（欠款闸已拦下次开门）+ 短信提醒（内部限频）；</li>
 *   <li>{@code EXPIRED / REVOKED} → 记一次欠款并升级催缴阶梯（{@link UnpaidDunningService}）。</li>
 * </ul>
 * 事件体与预期不符（无主回调）只记 WARN 不抛错——回 204 让微信停止重推。
 * 独立于 {@link PayScoreService}：后者已被 OrderPaymentService 依赖，本类只进不出的单向依赖防环。</p>
 */
@Service
public class PayScoreOrderNotifyService {

    private static final Logger log = LoggerFactory.getLogger(PayScoreOrderNotifyService.class);

/**
     * R20-8：订单终态——收到迟到 DONE 不得回写成 PAID。
     *
     * <p>#18（2026-12-10）：白名单并入 {@code DISPUTED}。争议中的单被迟到 DONE 改写成 PAID 后，
     * {@code DisputeService} 依赖「非 REFUNDED」的去重判据随即失效，同一笔可再退一次；
     * 争议态本身也说明金额事实未定，必须人工处置而不是由回调单向推进。</p>
     */
    private static final java.util.Set<String> TERMINAL_ORDER_STATUS =
            java.util.Set.of("REFUNDED", "PARTIAL_REFUNDED", "CANCELLED", "DISPUTED");

    /**
     * R20-P2-5：**非终态**的欠款类事件。DONE（扣款成功）之后收到这些一律忽略——
     * 微信支付分的订单态在扣款完成后仍可能因异步补偿投递 USER_PAYING/EXPIRED，
     * 旧实现无条件 {@code recordUnpaidAndEscalate} ⇒ 已扣款用户被记欠款、升级催缴阶梯、
     * 并被欠款闸拦下一次开门（钱已到账却按欠款处置）。
     */
    private static final java.util.Set<String> DUNNING_STATES =
            java.util.Set.of("USER_PAYING", "EXPIRED", "REVOKED");

    /** 已知支付分订单态白名单；未知状态只记日志不落库，防 DONE 被未知态倒退覆盖。 */
    private static final java.util.Set<String> KNOWN_STATES = java.util.Set.of(
            "CREATED", "USER_CONFIRM", "DOING", "USER_PAYING", "DONE", "EXPIRED", "REVOKED");

    private final PayScoreOrderMapper payScoreOrderMapper;
    private final CabinetOrderMapper cabinetOrderMapper;
    private final PaymentOperationMapper paymentOperationMapper;
    private final UnpaidDunningService unpaidDunningService;
    private final OpsExceptionService opsExceptionService;
    private final RevenueSplitService revenueSplitService;
    private final MemberService memberService;
    private final NotificationService notificationService;
    /** N-002：实收确认点落平台券成本台账（支付分异步扣款到账后）。 */
    private final PlatformCouponCostLedgerService platformCouponCostLedgerService;

    public PayScoreOrderNotifyService(PayScoreOrderMapper payScoreOrderMapper,
                                      CabinetOrderMapper cabinetOrderMapper,
                                      PaymentOperationMapper paymentOperationMapper,
                                      UnpaidDunningService unpaidDunningService,
                                      OpsExceptionService opsExceptionService,
                                      RevenueSplitService revenueSplitService,
                                      MemberService memberService,
                                      NotificationService notificationService,
                                      PlatformCouponCostLedgerService platformCouponCostLedgerService) {
        this.payScoreOrderMapper = payScoreOrderMapper;
        this.cabinetOrderMapper = cabinetOrderMapper;
        this.paymentOperationMapper = paymentOperationMapper;
        this.unpaidDunningService = unpaidDunningService;
        this.opsExceptionService = opsExceptionService;
        this.revenueSplitService = revenueSplitService;
        this.memberService = memberService;
        this.notificationService = notificationService;
        this.platformCouponCostLedgerService = platformCouponCostLedgerService;
    }

    /** 服务商分账（setter 可选注入，构造夹具零改动；开关默认关）。 */
    private ProviderProfitSharingService providerProfitSharingService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProviderProfitSharingService(ProviderProfitSharingService providerProfitSharingService) {
        this.providerProfitSharingService = providerProfitSharingService;
    }

    /** 是否订单事件（区别于授权事件）：带 out_order_no。 */
    public static boolean isOrderEvent(JsonNode event) {
        return event != null && !event.path("out_order_no").asText("").isBlank();
    }

    @Transactional
    public void handleOrderNotify(JsonNode event) {
        String outOrderNo = event.path("out_order_no").asText("");
        PayScoreOrder po = payScoreOrderMapper.selectList(
                        new LambdaQueryWrapper<PayScoreOrder>()
                                .eq(PayScoreOrder::getOutOrderNo, outOrderNo))
                .stream().findFirst().orElse(null);
        if (po == null) {
            log.warn("wechat payscore order notify unmatched outOrderNo={}", outOrderNo);
            return;
        }
        String state = firstNonBlank(event.path("state").asText(""),
                event.path("collection").path("state").asText(""));
        if (state.isBlank()) {
            log.warn("wechat payscore order notify without state outOrderNo={} keys={}",
                    outOrderNo, event.fieldNames().toString());
            return;
        }
        if (!KNOWN_STATES.contains(state)) {
            log.warn("wechat payscore order notify unknown state={} outOrderNo={} current={} ignored",
                    state, outOrderNo, po.getOrderState());
            return;
        }
        if ("DONE".equals(po.getOrderState()) && !"DONE".equals(state)) {
            log.warn("wechat payscore order {} late state={} ignored (already DONE)",
                    po.getOutOrderNo(), state);
            return;
        }
        CabinetOrder order = po.getOrderId() == null ? null
                : cabinetOrderMapper.selectById(po.getOrderId());
        // R20-P2-5（2026-11-12）：订单态**只进不退**，两条判据任一命中即整段忽略（不写库、不催缴、不记欠款）：
        //   ① 本地已收 DONE（钱已到账）⇒ 迟到的 USER_PAYING/EXPIRED/REVOKED 属于异步补偿投递；
        //   ② 订单已 PAID **且有实收流水证据**（W-1 补强：PAID 状态本身不是证据——
        //      历史误置 PAID 而一分未收时，迟到失败回调若被忽略，欠款永不催缴/不拦开门；
        //      无证据时失败事件照常记欠款并落 HIGH 异常交人工核对，不擅自改订单状态）。
        // 早退必须放在 setOrderState 之前：否则 DONE 会被倒退成 EXPIRED，查单与对账据此误判。
        if (DUNNING_STATES.contains(state)) {
            String paidEvidence = paidEvidence(po.getOrderState(), order);
            if (paidEvidence != null) {
                log.warn("wechat payscore order {} late state={} ignored ({}), no dunning",
                        po.getOutOrderNo(), state, paidEvidence);
                return;
            }
        }
        if (!transitionOrderState(po, order, state)) {
            return;
        }
        switch (state) {
            case "DONE" -> handlePaid(po, order, event);
            case "USER_PAYING" -> {
                if (order != null) {
                    unpaidDunningService.remindBySms(order, false);
                }
            }
            case "EXPIRED", "REVOKED" -> {
                if (order != null) {
                    // W-1：订单误置 PAID 又无实收证据时，失败回调不被忽略（上方已放行），
                    // 欠款照记；订单状态不擅自回退，落 HIGH 交人工核对是否改回待支付。
                    if (paidWithoutEvidence(order)) {
                        reportPaidWithoutEvidence(po, order, state);
                    }
                    unpaidDunningService.recordUnpaidAndEscalate(order.getUserId());
                    log.warn("wechat payscore order {} state={} escalated userId={}",
                            outOrderNo, state, order.getUserId());
                }
            }
            default -> log.debug("wechat payscore order notify state={} outOrderNo={} (no-op)", state, outOrderNo);
        }
    }

    /**
     * MA-275（C14/R23Q-14）：订单态「读-判-写」之间无锁/无版本 —— 同一单两条并发通知
     * （一条 DONE、一条迟到的 EXPIRED）都能通过入口处基于快照的 paid-evidence 判据，
     * 后写者会把 DONE 覆盖回 EXPIRED 并误记欠款。改成乐观 CAS：仅当「快照态仍是现值」
     * 时落库；抢不到就重读现值、对现值重放同一判据再试一轮（上限 3 次），仍抢不到则
     * 抛错交还 nonce，由渠道重投，不能把未处理的投递确认成成功。
     * 只有「现值已是目标态」或「已收款证据」才是可安全确认的幂等退出；CAS 持续失败、
     * 重读不到行或补偿更新 0 行都必须抛错，让控制器归还 nonce 等渠道重投。
     *
     * @return true = 本次投递拥有这次迁移，可继续执行 DONE/EXPIRED 等业务分支；
     *         false = 已确认幂等命中或按已收款证据忽略
     */
    private boolean transitionOrderState(PayScoreOrder po, CabinetOrder order, String nextState) {
        for (int attempt = 0; attempt < 3; attempt++) {
            String fromState = po.getOrderState();
            // EXPIRED/REVOKED 欠款计数 per-order 去重：同态重复回调时下方 CAS
            // （eq 现值 set 同值）在 PG 仍 moved>0，旧实现每重推一次就再记一次欠款/
            // 升级催缴阶梯；EXPIRED 后再来 REVOKED（或反之）同理。终态欠款事件
            // 首达已在同事务记账，后续一律幂等退出不重记（USER_PAYING 提醒不在此列）。
            if (("EXPIRED".equals(nextState) || "REVOKED".equals(nextState))
                    && ("EXPIRED".equals(fromState) || "REVOKED".equals(fromState))) {
                log.info("wechat payscore order {} duplicate terminal dunning state={} (already {}), no recount",
                        po.getOutOrderNo(), nextState, fromState);
                return false;
            }
            if (DUNNING_STATES.contains(nextState)) {
                // W-1：与入口同口径——PAID 须带实收流水证据才算已收（见 paidEvidence）。
                String paidEvidence = paidEvidence(fromState, order);
                if (paidEvidence != null) {
                    log.warn("wechat payscore order {} late state={} ignored ({}), no dunning",
                            po.getOutOrderNo(), nextState, paidEvidence);
                    return false;
                }
            }
            int moved = payScoreOrderMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<PayScoreOrder>()
                            .eq(PayScoreOrder::getPayscoreOrderId, po.getPayscoreOrderId())
                            .eq(PayScoreOrder::getOrderState, fromState)
                            .set(PayScoreOrder::getOrderState, nextState));
            if (moved > 0) {
                po.setOrderState(nextState);
                return true;
            }
            PayScoreOrder fresh = payScoreOrderMapper.selectById(po.getPayscoreOrderId());
            if (fresh == null) {
                throw new IllegalStateException("wechat payscore order disappeared during state transition: "
                        + po.getPayscoreOrderId());
            }
            if (nextState.equals(fresh.getOrderState())) {
                // 并发投递已迁到同一目标态 ⇒ 业务分支由那次投递执行，本次幂等退出
                log.info("wechat payscore order {} already transitioned to {} by concurrent delivery",
                        po.getOutOrderNo(), nextState);
                po.setOrderState(fresh.getOrderState());
                return false;
            }
            po = fresh;
        }
        throw new IllegalStateException("wechat payscore order lost state CAS race 3 times: "
                + po.getOutOrderNo() + " target=" + nextState);
    }

    private void handlePaid(PayScoreOrder po, CabinetOrder order, JsonNode event) {
        if (order == null) {
            log.warn("wechat payscore DONE without local order outOrderNo={} poOrderId={}",
                    po.getOutOrderNo(), po.getOrderId());
            return;
        }
        if ("PAID".equals(order.getStatus())) {
            return;
        }
        // R20-8（2026-11-12）：原早退条件只有 PAID ⇒ 已退款/已取消的订单收到迟到 DONE 会被
        // 改回 PAID（DisputeService 又只挡 REFUNDED），同一笔单可以二次退款。订单状态是单向机：
        // 终态收到 DONE 一律不动订单，只落 HIGH 痕迹交人工（钱可能真到了，必须有人核对）。
        if (TERMINAL_ORDER_STATUS.contains(order.getStatus())) {
            reportTerminalResurrect(po, order, event);
            return;
        }
        int amount = po.getActualAmountCents() != null ? po.getActualAmountCents() : order.getTotalAmountCents();
        String tradeNo = firstNonBlank(event.path("transaction_id").asText(""),
                event.path("out_order_no").asText(""));
        // F6/J10：与 OrderPaymentService 主链同源的幂等键（sessionId 为轴），
        // 并双读旧键——历史单已按 orderId 落过 CHARGE 流水时不能再补一条。
        String idemKey = OrderPaymentService.chargeIdempotencyKey(order, amount);
        boolean legacyBooked = order.getSessionId() != null && !order.getSessionId().isBlank()
                && paymentOperationMapper.findByIdempotencyKey(
                        "CHARGE:" + order.getOrderId() + ":" + amount).isPresent();
        if (paymentOperationMapper.findByIdempotencyKey(idemKey).isEmpty() && !legacyBooked) {
            PaymentOperation op = new PaymentOperation();
            op.setOperationId("CHG-PAYSCORE-" + po.getOutOrderNo());
            op.setOrderId(order.getOrderId());
            op.setUserId(order.getUserId());
            op.setOperationType("CHARGE");
            op.setAmountCents(amount);
            op.setChannel("WECHAT");
            op.setStatus("COMPLETED");
            op.setIdempotencyKey(idemKey);
            op.setGatewayTradeNo(tradeNo);
            op.setReason("微信支付分扣款到账（回调）");
            paymentOperationMapper.insert(op);
        }
        // A2 残留3（2027-01-02 复审）：DONE 到账也看**有效实收净额**——已收净额覆盖应付才置 PAID + 分账；
        // 净额不足（同 session 旧单部分补缴 / 全额后退款 / 回调实扣金额小于应付）不得置 PAID（少收还分账），
        // 保持 PENDING 走差额补收 + 催缴，并落 HIGH 交运营核对。
        int netReceived = new OrderPaymentLedgerService(paymentOperationMapper).effectivePaidNetCents(order);
        if (order.getTotalAmountCents() > 0 && netReceived < order.getTotalAmountCents()) {
            log.error("wechat payscore DONE with insufficient net order={} outOrderNo={} net={} total={}",
                    order.getOrderId(), po.getOutOrderNo(), netReceived, order.getTotalAmountCents());
            reportDoneUnderpaid(po, order, amount, netReceived);
            return;
        }
// R21-2（支付分回调审计）：结算收口时该单还是 USER_PAYING（微信尚未扣款），
        // finalizePaidSettlement.freezePaidAmount 那时没有 COMPLETED 的 CHARGE 流水，
        // paidAmountCents 留在 0。现在 CHARGE 流水已补插（上方 COMPLETED），必须在这里
        // 冻结毛额，否则日后部分退款时 CommissionBaseCalc.grossCents 因 paidAmountCents==0
        // 回落取 totalAmountCents 再减 refundedCents，退款被扣两遍（退≥50% 净额直接归零）。
        // 直接内联 OrderPaymentService.freezePaidAmount 的等价逻辑：本类不能依赖
        // OrderPaymentService（后者依赖 PayScoreService，会成环），chargedCompletedCents
        // 走已注入的 paymentOperationMapper default 方法，口径与 V384 回填逐字一致。
int grossCents = paymentOperationMapper.chargedCompletedCents(order.getOrderId());
        // P1-2（2026-12-31 复审）：冻结规则收口到 OrderPaymentLedgerService.frozenPaidAfter 单源，
        // 只认显式来源（流水毛额 + 显式历史基数 HISTORICAL_BASE 标记行）；无状态视图现场建一个。
        int baseCents = new OrderPaymentLedgerService(paymentOperationMapper)
                .historicalBaseCents(order.getOrderId());
        int frozenPaidCents = OrderPaymentLedgerService.frozenPaidAfter(
                order.getPaidAmountCents(), grossCents, baseCents);
        // #18（2026-12-10）：这里原来是 updateById(order) **整行覆盖**。order 是回调入口
        // selectById 读出的快照，refunded_cents / total_amount_cents 等由别的链路并发维护 ——
        // 整行回写会把并发退款刚落库的 refunded_cents 抹回旧值，payment_operation 的 REFUND 行
        // 与订单列永久分叉（之后按错误基数算下次可退额）。改为只动三列的条件 UPDATE。
        int moved = cabinetOrderMapper.markPaidFromPayScore(
                order.getOrderId(), tradeNo, frozenPaidCents, java.time.Instant.now());
        if (moved == 0) {
            CabinetOrder fresh = cabinetOrderMapper.selectById(order.getOrderId());
            if (fresh != null && "PAID".equals(fresh.getStatus())) {
                // 并发投递已把订单推进为 PAID（业务分支由那次投递执行），本次幂等退出
                log.info("wechat payscore order already PAID by concurrent delivery order={}",
                        order.getOrderId());
                return;
            }
            // CAS 已把支付分订单推到 DONE；订单却没更新成功时整笔事务必须回滚，
            // 不能确认通知已处理并吞掉 nonce，否则渠道重投也补不齐本地实收状态。
            throw new IllegalStateException("wechat payscore order PAID update failed: " + order.getOrderId()
                    + " currentStatus=" + (fresh == null ? "null" : fresh.getStatus()));
        }
        order.setStatus("PAID");
        order.setPayTradeNo(tradeNo);
        order.setPaidAmountCents(frozenPaidCents);
        // R20-2（2026-11-13）：分账/商户钱包入账的**实收确认点**就是这里。结算时该单是
        // PENDING（微信异步扣款，钱还没进来），RevenueSplitService 只建分账行不入账；
        // 现在订单已 PAID ⇒ 重进 recordSplit 走「已存在」支补入账（creditIfAbsent 以
        // splitId 为幂等键，重复回调无害）。刻意**不**包 try：资金动作失败要让本回调事务
        // 整体回滚、订单退回未实收、微信按策略重试——吞掉就留下「钱到了、商户没入账」。
        revenueSplitService.recordSplit(order);
        // 服务商模式（开关默认关）：实收确认点生成分账指令，关时 no-op。
        if (providerProfitSharingService != null) {
            providerProfitSharingService.planForOrder(order);
        }
        // N-002：实收确认点落平台券成本台账（结算时 PENDING 已跳过，此刻 PAID 才记）。
        // CONCURRENCY: 支付分状态迁移已做条件 CAS；台账按 order_id 唯一 ON CONFLICT DO NOTHING，
        // 重复/并发投递不会双记，也不覆盖已同步的退款成本。
        platformCouponCostLedgerService.recordOnCollected(order);
        // R20-2：结算时对未实收单刻意推迟的两件善后（会员消费统计/返积分、order_paid 通知）
        // 在实收确认这里补做。金额仍按订单总额而非本次实收额，与补缴路径
        // （UnpaidOrderService.collect 传 totalAmountCents）逐字同口径——本批改的是**时点**，
        // 不顺手改**基数**，否则会把「发放基数」和「入账基数」又拆成两套。
        try {
            memberService.onOrderPaid(order.getUserId(), order.getTotalAmountCents(), order.getOrderId());
        } catch (Exception e) {
            log.warn("member stats on payscore DONE failed order={}", order.getOrderId(), e);
        }
        try {
            notificationService.notifyConsumer(
                    order.getUserId(),
                    "order_paid",
                    java.util.Map.of("orderId", order.getOrderId(), "amount",
                            // WA-026：stripTrailingZeros 会把 20.00 发成 "20"，与其它路径
                            // （BigDecimal.valueOf(cents, 2).toPlainString() 保两位小数）不一致；
                            // 用户可见金额统一保两位小数。
                            java.math.BigDecimal.valueOf(order.getTotalAmountCents(), 2)
                                    .toPlainString()),
                    "ORDER",
                    order.getOrderId());
        } catch (Exception e) {
            log.warn("order paid notification on payscore DONE failed order={}", order.getOrderId(), e);
        }
        unpaidDunningService.onUnpaidCleared(order.getUserId());
        log.info("wechat payscore order PAID order={} amount={} tradeNo={}", order.getOrderId(), amount, tradeNo);
    }

    /**
     * W-1 已收证据（整数分）：支付分状态 DONE，或订单 PAID 且已完成扣款毛额覆盖应付
     * （毛额口径：已收后部分退款不否定「钱到过账」，迟到失败事件仍应忽略）。
     * 仅 PAID 状态、无流水覆盖 ⇒ 不是证据，返回 null 让失败事件照常记欠款。
     */
    private String paidEvidence(String payScoreState, CabinetOrder order) {
        if ("DONE".equals(payScoreState)) {
            // A2 残留3：DONE 也要看净额——已收净额覆盖应付才算「已收证据」；净额不足（旧单部分
            // 补缴 / 全额后退款）不得短路，迟到失败事件照常记欠款/催缴（走差额补收）。
            if (order == null || order.getTotalAmountCents() <= 0) {
                return "payscoreState=DONE";
            }
            int net = new OrderPaymentLedgerService(paymentOperationMapper).effectivePaidNetCents(order);
            return net >= order.getTotalAmountCents() ? "payscoreState=DONE" : null;
        }
        if (order != null && "PAID".equals(order.getStatus())
                && (order.getTotalAmountCents() <= 0
                || paymentOperationMapper.chargedCompletedCents(order.getOrderId())
                >= order.getTotalAmountCents())) {
            return "orderStatus=PAID+chargedEvidence";
        }
        return null;
    }

    private boolean paidWithoutEvidence(CabinetOrder order) {
        return "PAID".equals(order.getStatus()) && order.getTotalAmountCents() > 0
                && paymentOperationMapper.chargedCompletedCents(order.getOrderId())
                < order.getTotalAmountCents();
    }

    private void reportPaidWithoutEvidence(PayScoreOrder po, CabinetOrder order, String state) {
        String detail = "orderId=" + order.getOrderId() + " outOrderNo=" + po.getOutOrderNo()
                + " payScoreState=" + state + " totalCents=" + order.getTotalAmountCents()
                + " chargedCents=" + paymentOperationMapper.chargedCompletedCents(order.getOrderId())
                + " 订单已 PAID 但无实收流水证据且支付分扣款失败，已记欠款催缴；"
                + "请人工核对渠道扣款事实，确认未收时将订单改回待支付";
        log.error("wechat payscore {} on PAID order without charged evidence: {}", state, detail);
        if (opsExceptionService == null) {
            return;
        }
        try {
            opsExceptionService.report("PAYSCORE_ORDER_PAID_NO_EVIDENCE", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            order.getDeviceId(), order.getSessionId(), order.getOrderId(), order.getUserId()),
                    "支付分扣款失败但订单已置已支付且无实收证据", detail);
        } catch (Exception e) {
            log.warn("ops exception report failed order={}", order.getOrderId(), e);
        }
    }

    /** A2 残留3：支付分 DONE 到账净额不足应付 —— 落 HIGH 交人工（订单保持待支付走差额补收）。 */
    private void reportDoneUnderpaid(PayScoreOrder po, CabinetOrder order, int amount, int netReceived) {
        String detail = "orderId=" + order.getOrderId() + " outOrderNo=" + po.getOutOrderNo()
                + " 回调实扣=" + amount + " 分、已收净额=" + netReceived + " 分 < 应付="
                + order.getTotalAmountCents() + " 分；未置 PAID、未分账，保持待支付走差额补收";
        if (opsExceptionService == null) {
            return;
        }
        try {
            opsExceptionService.reportHighIndependent("PAYSCORE_DONE_UNDERPAID",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            order.getDeviceId(), order.getSessionId(), order.getOrderId(), order.getUserId()),
                    null, "支付分扣款到账净额不足应付", detail);
        } catch (RuntimeException e) {
            log.warn("payscore done underpaid report failed order={}", order.getOrderId(), e);
        }
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    /** R20-8：终态订单收到 DONE —— 不动订单状态，落 HIGH 异常 + error 日志供人工核对。 */
    private void reportTerminalResurrect(PayScoreOrder po, CabinetOrder order, JsonNode event) {
        String tradeNo = firstNonBlank(event.path("transaction_id").asText(""),
                event.path("out_order_no").asText(""));
        String detail = "orderId=" + order.getOrderId() + " status=" + order.getStatus()
                + " outOrderNo=" + po.getOutOrderNo() + " tradeNo=" + tradeNo
                + " 支付分回调 DONE 迟到，订单已处于终态，未改写状态；请人工核对渠道是否真实扣款并处置";
        log.error("wechat payscore DONE on terminal order, status NOT changed: {}", detail);
        if (opsExceptionService == null) {
            return;
        }
        try {
            opsExceptionService.report("PAYSCORE_DONE_ON_TERMINAL_ORDER", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            order.getDeviceId(), order.getSessionId(), order.getOrderId(), order.getUserId()),
                    "支付分扣款到账但订单已终态", detail);
        } catch (Exception e) {
            log.warn("ops exception report failed order={}", order.getOrderId(), e);
        }
    }

    /** 供控制器路由的只读探测（避免把 mapper 暴露出去）。 */
    public List<String> handledStates() {
        return List.of("CREATED", "USER_CONFIRM", "DOING", "USER_PAYING", "DONE", "EXPIRED", "REVOKED");
    }
}

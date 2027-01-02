package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.config.CheckoutProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.InvoiceRequest;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.payment.AgreementChargeClient;
import com.aicabinet.trade.payment.AlipayPayClient;
import com.aicabinet.trade.payment.WeChatPayClient;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.InvoiceRequestMapper;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.TextTruncate;
import com.aicabinet.trade.util.BizIds;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class OrderPaymentService {
    private static final String LITERAL = "（模拟支付退回余额）";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String REFUND = "REFUND";
    private static final String CHARGE = "CHARGE";
    private static final String ADJUST_CHARGE = "ADJUST_CHARGE";
    private static final String PREAUTH_CAPTURE = "PREAUTH_CAPTURE";
    /** 渠道扣款描述（免密账单展示用）；自动决策与显式选择两条路径共用同一文案。 */
    private static final String CHARGE_SUBJECT = "AI开门柜购物";


    private static final Logger log = LoggerFactory.getLogger(OrderPaymentService.class);

    private final UserInfoMapper userInfoRepository;
    private final BalanceLedgerService balanceLedgerService;
    private final CheckoutProperties checkoutProperties;
    private final PayScoreService payScoreService;
    private final WeChatPayClient weChatPayClient;
    private final AlipayPayClient alipayPayClient;
    private final WeChatPayProperties weChatPayProperties;
    private final SecurityProperties securityProperties;
    private final PaymentOperationMapper paymentOperationRepository;
    private final CabinetOrderMapper cabinetOrderRepository;
    private final DistributedLockService distributedLockService;
    /** MA-274：支付锁心跳（租约 60s / 心跳 20s），构造期建好，不进 Spring 装配面。 */
    private final LockHeartbeat lockHeartbeat;

    /**
     * B3：退款流水记录器。setter 注入（required=false）——构造器已 16 参、12 个测试构造点
     * 不动；测试不注入时埋点 null-safe 跳过（流水是明细账，不记不影响资金真值）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RefundFlowService refundFlowService;

    /** 异步退款续跑编排；@Lazy 打断 OrderPayment ↔ Settlement 退款环。 */
    @org.springframework.beans.factory.annotation.Autowired
    @Lazy
    private RefundResumeService refundResumeService;

    private final ShoppingSessionMapper sessionRepository;
    private final ConsumerPreauthService consumerPreauthService;
    private final MemberService memberService;
    private final PayScoreOrderMapper payScoreOrderMapper;
    private final AgreementChargeClient agreementChargeClient;
    private final OpsAlertDispatcher opsAlertDispatcher;
    private final InvoiceRequestMapper invoiceRequestMapper;
    private final OrderPaymentService self;
    /** 退款成功服务号通知；字段注入避免既有大量构造夹具同步改动。 */
    @Autowired
    private NotificationService notificationService;

    /** N-003：渠道退款失败单笔挂账（复用 ops_exception，不新建表）；可选注入，不动 20 参构造器与既有测试夹具。 */
    @Autowired(required = false)
    private OpsExceptionService opsExceptionService;

    public OrderPaymentService(UserInfoMapper userInfoRepository,
                               PayScoreService payScoreService,
                               WeChatPayClient weChatPayClient,
                               AlipayPayClient alipayPayClient,
                               WeChatPayProperties weChatPayProperties,
                               SecurityProperties securityProperties,
                               PaymentOperationMapper paymentOperationRepository,
                               CabinetOrderMapper cabinetOrderRepository,
                               DistributedLockService distributedLockService,
                               BalanceLedgerService balanceLedgerService,
                               CheckoutProperties checkoutProperties,
                               ShoppingSessionMapper sessionRepository,
                               ConsumerPreauthService consumerPreauthService,
                               PayScoreOrderMapper payScoreOrderMapper,
                               AgreementChargeClient agreementChargeClient,
                               OpsAlertDispatcher opsAlertDispatcher,
                               InvoiceRequestMapper invoiceRequestMapper,
                               @Lazy MemberService memberService,
                               @Lazy OrderPaymentService self) {
        this.userInfoRepository = userInfoRepository;
        this.payScoreService = payScoreService;
        this.weChatPayClient = weChatPayClient;
        this.alipayPayClient = alipayPayClient;
        this.weChatPayProperties = weChatPayProperties;
        this.securityProperties = securityProperties;
        this.paymentOperationRepository = paymentOperationRepository;
        this.cabinetOrderRepository = cabinetOrderRepository;
        this.distributedLockService = distributedLockService;
        this.lockHeartbeat = new LockHeartbeat(distributedLockService, 60, 20);
        this.balanceLedgerService = balanceLedgerService;
        this.checkoutProperties = checkoutProperties;
        this.sessionRepository = sessionRepository;
        this.consumerPreauthService = consumerPreauthService;
        this.payScoreOrderMapper = payScoreOrderMapper;
        this.agreementChargeClient = agreementChargeClient;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.invoiceRequestMapper = invoiceRequestMapper;
        this.memberService = memberService;
        this.self = self;
    }

    /**
     * 订单扣款：须参与调用方事务，以便结算/争议确认中「先落单再扣款」可见未提交订单。
     * H41: 渠道 HTTP 前先以独立事务（REQUIRES_NEW）落 CHARGE_PENDING 痕迹并立即提交；
     * 渠道已扣款而外层结算事务回滚时，凭该记录补偿/人工介入，不再出现「无痕迹双扣」。
     *
     * <p>渠道由服务端自动决策（用户偏好 → 扫码入口渠道 → 已签约渠道 → 余额兜底）；
     * 自动结算与运营代收走这条。
     */
    // MA-274 Phase A（2026-11-15 拍板执行）：本方法**刻意不带** @Transactional。
    // 结算主流程（SettlementOrderFinalizeService）本就无事务包裹，旧注解让 chargeOrder
    // 自开一个事务、把 findByIdForUpdate 的**订单行锁**横跨整个渠道 HTTP ⇒ 弱网/渠道
    // 慢时锁被钉住（Redis 锁有心跳续租，DB 行锁没有）。去事务化后与 refundOrder 同构：
    // HTTP 前的痕迹（recordChargePending）与 HTTP 后的收口（finalizeChargePending）
    // 都是 REQUIRES_NEW 自提交；其余写随语句自动提交——重放安全由幂等键
    // （restoreCompletedCharge / CHARGE:S:<sessionId>:<amount>，老单双读旧键）兜底。
    // BalanceInsufficientException 本就不经过 txTemplate（change 内部自捕），传播语义不变。
    // 残留（Phase B，另行专项）：调用方自带事务的路径（UnpaidOrderService.collect /
    // collectByUser @Transactional → markPaid → chargeOrder）HTTP 期间仍持调用方行锁——
    // 消除它需把补缴流程同样拆段。
    public void chargeOrder(CabinetOrder order) {
        chargeOrder(order, null);
    }

    /**
     * 带**显式渠道**的订单扣款（F6「结算页支付方式选择」）。
     *
     * <p>{@code requestedChannel} 为空白 ⇒ 完全等同于 {@link #chargeOrder(CabinetOrder)}（自动决策），
     * 即老客户端/老调用方行为不变；非空 ⇒ 只按该渠道扣款、**不降级**
     * （见 {@link #chargeWithSelectedChannel}）。
     */
    // MA-274 Phase A：同上，刻意无 @Transactional（重载与主入口必须同进退）。
    public void chargeOrder(CabinetOrder order, String requestedChannel) {
        if (order.getTotalAmountCents() <= 0) {
            order.setPayChannel(PayChannels.BALANCE);
            releaseSessionPreauth(order);
            // 券全额抵扣的 0 元单不会完结支付分订单；不取消会留一张远端未完结服务单。
            payScoreService.cancelWechatOrderForSession(order.getSessionId(), "零元订单");
            return;
        }
        runWithOrderPaymentLock(order.getOrderId(), locked -> {
            chargeOrderUnderLock(locked, requestedChannel);
            cabinetOrderRepository.updateById(locked);
            syncPaymentFields(order, locked);
        });
    }

    enum ChargeLeg { ZERO, COMPLETED, ASYNC, BALANCE, CHANNEL }

    record ChargePlan(ChargeLeg leg, String channel) {
        static ChargePlan of(ChargeLeg leg) {
            return new ChargePlan(leg, null);
        }

        static ChargePlan of(ChargeLeg leg, String channel) {
            return new ChargePlan(leg, channel);
        }
    }

    /**
     * B1-B0：拆分补缴链路前先判定走哪条腿，**不扣款、不写库**。
     * BALANCE（含净额覆盖/余额专用环境）由调用方放进收口事务，避免拆段改变余额不足的回滚语义；
     * CHANNEL/ASYNC/ZERO/COMPLETED 走事务外渠道段。选择顺序必须与 chargeOrder 保持一致。
     */
    ChargePlan resolveChargePlan(CabinetOrder order, String requestedChannel) {
        if (order.getTotalAmountCents() <= 0) {
            return ChargePlan.of(ChargeLeg.ZERO);
        }
        // P1-4（2026-12-31 复审）：已全额退款的单不得再扣（净额=0 不等于「没付过」）
        if (fullyRefunded(order)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "订单已全额退款，不可再次扣款");
        }
        // A1（2027-01-02 复审）：混合未物化基数单**扣款前**拦截（一分未扣 + HIGH 卡转人工），
        // 不再「先扣差额、finalize 再 409」。
        guardUnmaterializedBaseBeforeCharge(order);
        if (isChargeCompleted(order, order.getTotalAmountCents())) {
            return ChargePlan.of(ChargeLeg.COMPLETED);
        }
        UserInfo user = userInfoRepository.findById(order.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        ShoppingSession session = resolveSession(order.getSessionId());
        // W-2（外部82条）：用户显式选的渠道优先于支付分 ASYNC 判定。旧顺序先判支付分，
        // 选余额也会被静默改走支付分代扣，背离用户意图；显式选择只按所选渠道走、
        // 不降级（chargeWithSelectedChannel 同口径）。仅自动决策（未选渠道）或显式
        // 选 WECHAT 时才走支付分完结腿（WECHAT 即支付分所属渠道，不算覆盖）。
        boolean explicitNonWechat = requestedChannel != null && !requestedChannel.isBlank()
                && !PayChannels.WECHAT.equals(requestedChannel.trim().toUpperCase(Locale.ROOT));
        // P1-4（2026-12-31）：支付分 ASYNC 腿按**应付全额**完结渠道单（completeWechatOrderForSession），
        // 只允许在「一分未收」时走：已有部分实收（流水或冻结实收）时全额完结会重复扣已付部分。
        boolean nothingPaidYet = effectivePaidNetCents(order) <= 0;
        if (!explicitNonWechat && nothingPaidYet && shouldCompleteWeChatPayScore(session)) {
            return ChargePlan.of(ChargeLeg.ASYNC);
        }
        if (requestedChannel != null && !requestedChannel.isBlank()) {
            String channel = requestedChannel.trim().toUpperCase(Locale.ROOT);
            if (!PayScoreService.isChannelUsable(user, channel)) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.PAY_CHANNEL_NOT_READY);
            }
            if (PayChannels.BALANCE.equals(channel)) {
                return ChargePlan.of(ChargeLeg.BALANCE);
            }
            if (checkoutProperties.balanceOnly()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.PAY_CHANNEL_NOT_READY);
            }
            if (remainingChargeCents(order) <= 0) {
                return ChargePlan.of(ChargeLeg.BALANCE);
            }
            return ChargePlan.of(ChargeLeg.CHANNEL, channel);
        }
        if (checkoutProperties.balanceOnly() || remainingChargeCents(order) <= 0) {
            return ChargePlan.of(ChargeLeg.BALANCE);
        }
        String entryChannel = session != null ? session.getEntryChannel() : null;
        String channel = payScoreService.resolveChargeChannel(user, entryChannel);
        return PayChannels.BALANCE.equals(channel)
                ? ChargePlan.of(ChargeLeg.BALANCE)
                : ChargePlan.of(ChargeLeg.CHANNEL, channel);
    }

    /**
     * B1-B：按 prepare 阶段解析出的腿执行，保证事务边界与金额语义一致——
     * BALANCE 强制走余额（不允许在 tx2 内变成渠道 HTTP）；CHANNEL 强制走该渠道（不回落余额）。
     * 其余腿（ZERO/COMPLETED/ASYNC）没有余额/渠道歧义，仍交给 {@link #chargeOrder}。
     */
    public void chargeOrderWithPlan(CabinetOrder order, String requestedChannel, ChargePlan plan) {
        if (plan == null || (plan.leg() != ChargeLeg.BALANCE && plan.leg() != ChargeLeg.CHANNEL)) {
            chargeOrder(order, requestedChannel);
            return;
        }
        runWithOrderPaymentLock(order.getOrderId(), locked -> {
            chargeOrderUnderLockWithPlan(locked, requestedChannel, plan);
            cabinetOrderRepository.updateById(locked);
            syncPaymentFields(order, locked);
        });
    }

    private void chargeOrderUnderLockWithPlan(CabinetOrder order, String requestedChannel, ChargePlan plan) {
        guardUnmaterializedBaseBeforeCharge(order);
        String idemKey = chargeIdemKeyFor(order);
        if (restoreCompletedCharge(order)) {
            return;
        }
        UserInfo user = userInfoRepository.findById(order.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        ShoppingSession session = resolveSession(order.getSessionId());
        if (plan.leg() == ChargeLeg.BALANCE) {
            applyBalanceCharge(order, session, idemKey);
            order.setPayChannel(PayChannels.BALANCE);
            ensurePaymentOperationId(order);
            return;
        }
        String channel = requestedChannel != null && !requestedChannel.isBlank()
                ? requestedChannel
                : plan.channel();
        if (channel == null || channel.isBlank()) {
            throw new IllegalStateException("charge plan missing channel for order " + order.getOrderId());
        }
        chargeWithSelectedChannel(order, user, session, channel, idemKey);
    }

    private void chargeOrderUnderLock(CabinetOrder order, String requestedChannel) {
        // P1-4：全额退款单直接拒绝（净额 0 不代表没付过钱）
        if (fullyRefunded(order)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单已全额退款，不可再次扣款");
        }
        // A1（2027-01-02 复审）：混合未物化基数单**扣款前**拦截（与 resolveChargePlan 同源）
        guardUnmaterializedBaseBeforeCharge(order);
        String idemKey = chargeIdemKeyFor(order);
        if (restoreCompletedCharge(order)) {
            return;
        }
        UserInfo user = userInfoRepository.findById(order.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        ShoppingSession session = resolveSession(order.getSessionId());
        // W-2：与 resolveChargePlan 同序——显式选非 WECHAT 渠道（尤其余额）时
        // 不得先被支付分完结腿截走；显式 WECHAT/未选渠道才走支付分腿。
        boolean explicitNonWechat = requestedChannel != null && !requestedChannel.isBlank()
                && !PayChannels.WECHAT.equals(requestedChannel.trim().toUpperCase(Locale.ROOT));
        if (!explicitNonWechat && tryCompleteWeChatPayScore(order, session)) {
            return;
        }
        if (requestedChannel != null && !requestedChannel.isBlank()) {
            chargeWithSelectedChannel(order, user, session, requestedChannel, idemKey);
            return;
        }
        String entryChannel = session != null ? session.getEntryChannel() : null;
        if (tryPayScoreCharge(order, user, session, entryChannel, idemKey)) {
            return;
        }
        applyBalanceCharge(order, session, idemKey);
        order.setPayChannel(PayChannels.BALANCE);
        ensurePaymentOperationId(order);
    }

    /**
     * 微信支付分（免确认）开门单：结算走「完结订单→微信异步扣款→回调改 PAID」
     * 而非同步代扣（CB-064）。本地订单置 PENDING——期间欠款闸（enforceUnpaidDebtBlock）
     * 与 {@link UnpaidDunningService} 催缴闭环接管，回调 {@code DONE} 后自愈为 PAID。
     *
     * <p>该腿按应付**全额**完结，不与 {@link #submitChannelCharge} 的差额口径对齐：免密会话开门时
     * 根本不冻钱包（建单后读 payscore_order 为真 ⇒ {@code ConsumerPreauthService.freezeForOpen} 早退），
     * 净入账恒 0，差额=全额。
     */
    private boolean tryCompleteWeChatPayScore(CabinetOrder order, ShoppingSession session) {
        if (!shouldCompleteWeChatPayScore(session)) {
            return false;
        }
        // P1-4（2026-12-31 复审）：全额退款单不得再走「按应付全额完结」的支付分腿
        if (fullyRefunded(order)) {
            log.warn("skip payscore full-amount completion on fully refunded order={} paid={} refunded={}",
                    order.getOrderId(), order.getPaidAmountCents(), refundedTotalCents(order));
            return false;
        }
        // P1-4（2026-12-31）：全额完结腿的守卫——已收过钱（流水净额或冻结实收）就不走，
        // 否则按应付全额完结支付分单 = 把已付部分再扣一遍。回落余额/渠道腿按差额补收。
        if (effectivePaidNetCents(order) > 0) {
            log.warn("skip payscore full-amount completion with partial paid order={} effectivePaid={} total={}",
                    order.getOrderId(), effectivePaidNetCents(order), order.getTotalAmountCents());
            return false;
        }
        payScoreService.completeWechatOrderForSession(session.getSessionId(), order);
        order.setPayChannel(PayChannels.WECHAT);
        order.setPayScoreUsed(true);
        order.setStatus("PENDING");
        return true;
    }

    private boolean shouldCompleteWeChatPayScore(ShoppingSession session) {
        if (session == null || securityProperties.mockEnabled() || !payScoreService.wechatRealChannelReady()) {
            return false;
        }
        return payScoreService.hasOpenWechatOrderForSession(session.getSessionId());
    }

    /**
     * 只按用户**显式选择**的渠道扣款，**不降级**：渠道未就绪或在本环境不可用 ⇒ 412，
     * 由前端提示改选或先去开通。
     *
     * <p>与自动结算的差别是刻意的：自动结算允许「免密不可用 ⇒ 回落余额」，
     * 但用户显式选了免密却被扣余额，是**背离用户意图**的资金动作，必须显式失败。
     */
    private void chargeWithSelectedChannel(CabinetOrder order, UserInfo user, ShoppingSession session,
                                           String requestedChannel, String idemKey) {
        String channel = requestedChannel.trim().toUpperCase(Locale.ROOT);
        if (!PayScoreService.isChannelUsable(user, channel)) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.PAY_CHANNEL_NOT_READY);
        }
        if (PayChannels.BALANCE.equals(channel)) {
            applyBalanceCharge(order, session, idemKey);
            order.setPayChannel(PayChannels.BALANCE);
            ensurePaymentOperationId(order);
            return;
        }
        if (checkoutProperties.balanceOnly()) {
            // 余额专用环境（aicabinet.checkout.balance-only）：不接受免密渠道，同样不静默切回余额
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.PAY_CHANNEL_NOT_READY);
        }
        int remainCents = remainingChargeCents(order);
        if (remainCents <= 0) {
            // 冲抵已覆盖应付（F1 竞态后重放）：不打渠道；实收来自钱包，渠道标记随实收
            order.setPayChannel(PayChannels.BALANCE);
            return;
        }
        boolean charged = submitChannelCharge(order, user, session, idemKey, remainCents,
                () -> payScoreService.chargeExplicit(user, order.getOrderId(), remainCents,
                        CHARGE_SUBJECT, channel),
                "selected:" + channel, channel);
        if (!charged) {
            // chargeExplicit 对非余额渠道「失败即抛」，返回 BALANCE 只可能源自金额非正（上面已拦）
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.PAY_CHANNEL_NOT_READY);
        }
    }

    private boolean restoreCompletedCharge(CabinetOrder order) {
        if (!isChargeCompleted(order, order.getTotalAmountCents())) {
            return false;
        }
        order.setPayChannel(findChargeOperation(order, order.getTotalAmountCents())
                .map(PaymentOperation::getChannel).orElse(PayChannels.BALANCE));
        ensurePayTradeNo(order);
        ensurePaymentOperationId(order);
        return true;
    }

    private ShoppingSession resolveSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        return sessionRepository.findById(sessionId).orElse(null);
    }

    /** 自动决策路径的渠道扣款：渠道不可用（返回 BALANCE）时让调用方回落余额。 */
    private boolean tryPayScoreCharge(CabinetOrder order, UserInfo user, ShoppingSession session,
                                      String entryChannel, String idemKey) {
        if (checkoutProperties.balanceOnly()) {
            return false;
        }
        int remainCents = remainingChargeCents(order);
        if (remainCents <= 0) {
            return false; // 冲抵已覆盖应付：由余额腿按同一净额口径静默收口
        }
        String origin = entryChannel == null || entryChannel.isBlank() ? "auto" : "auto:" + entryChannel;
        String attemptedChannel = payScoreService.resolveChargeChannel(user, entryChannel);
        return submitChannelCharge(order, user, session, idemKey, remainCents,
                () -> payScoreService.charge(user, order.getOrderId(), remainCents, CHARGE_SUBJECT, entryChannel),
                origin, attemptedChannel);
    }

    /**
     * 渠道扣款的公共部分（自动决策与显式选择共用同一套痕迹/落账语义）：
     * H41 CHARGE_PENDING 痕迹 → 提交渠道 → 成功则落 CHARGE 流水 + FINALIZED + 释放预授权。
     *
     * <p>{@code chargeCents} 是**本次实扣差额**（应付 − 已入账净额），与余额腿同源同口径：
     * 早前结算若已用钱包预授权冲抵一部分，渠道只能收剩下的差额，按应付全额扣会让用户重复付款。
     *
     * @return {@code false} ⇒ 渠道判定为不可用（结果渠道为 BALANCE），**未扣任何款**，由调用方决定回落还是报错
     */
    enum ChargeChannelOutcome { SUCCESS, FAILED, UNKNOWN }

    record ChargeChannelAttempt(ChargeChannelOutcome outcome, PayScoreService.ChargeResult charge,
                                RuntimeException error) {}

    /**
     * B1-A0：纯渠道段——只调一次渠道并归类，不做任何落账/痕迹写。
     * 渠道判回落余额 = FAILED（未扣款）；任何异常 = UNKNOWN（可能已扣，调用方必须保留痕迹）。
     */
    static ChargeChannelAttempt chargeChannelOnce(Supplier<PayScoreService.ChargeResult> submit) {
        try {
            PayScoreService.ChargeResult charge = submit.get();
            return PayChannels.BALANCE.equals(charge.channel())
                    ? new ChargeChannelAttempt(ChargeChannelOutcome.FAILED, charge, null)
                    : new ChargeChannelAttempt(ChargeChannelOutcome.SUCCESS, charge, null);
        } catch (RuntimeException e) {
            return new ChargeChannelAttempt(ChargeChannelOutcome.UNKNOWN, null, e);
        }
    }

    private boolean submitChannelCharge(CabinetOrder order, UserInfo user, ShoppingSession session, String idemKey,
                                        int chargeCents, Supplier<PayScoreService.ChargeResult> submit, String origin,
                                        String attemptedChannel) {
        // H41: 渠道 HTTP 之前先以独立事务落 CHARGE_PENDING 并立即提交（mock 路径跳过，行为不变）
        if (!securityProperties.mockEnabled()) {
            self.recordChargePending(order, attemptedChannel, chargeCents);
        }
        ChargeChannelAttempt attempt = chargeChannelOnce(submit);
        if (attempt.outcome() == ChargeChannelOutcome.UNKNOWN) {
            // H41: 失败保留 CHARGE_PENDING 供补偿/人工（REQUIRES_NEW 已提交，不受外层回滚影响）；
            // 不降级余额、不盲切渠道
            RuntimeException e = attempt.error();
            log.error("payscore charge failed, CHARGE_PENDING kept order={} channelHint={} origin={} err={}",
                    order.getOrderId(), order.getPayChannel(), origin, e.getMessage(), e);
            throw e;
        }
        PayScoreService.ChargeResult charge = attempt.charge();
        if (attempt.outcome() == ChargeChannelOutcome.FAILED) {
            // R14-D3：渠道判定回落余额 ⇒ 本次渠道扣款尝试已终结，CHARGE_PENDING 痕迹行
            // 必须收口（FINALIZED，无渠道单号），否则 60 分钟 HIGH 告警对回落单全量误报；
            // 后续余额扣款会另落自己的 CHARGE 流水（痕迹行仅审计，不计入 netCompletedCents）。
            self.finalizeChargePending(order.getOrderId(), null);
            return false;
        }
        order.setPayChannel(charge.channel());
        order.setPayTradeNo(charge.tradeNo());
        recordOperation(order, CHARGE, chargeCents, charge.channel(), idemKey,
                charge.tradeNo(), "order charge");
        settleChargeTraceAfterCommit(order.getOrderId(), charge.tradeNo());
        recordPayScoreOrder(order, user, charge, chargeCents);
        if (session != null) {
            consumerPreauthService.releaseIfFrozen(session);
        }
        log.info("order charged channel={} order={} tradeNo={} amount={} origin={}",
                charge.channel(), order.getOrderId(), charge.tradeNo(), chargeCents, origin);
        return true;
    }

    static String chargePendingIdempotencyKey(String orderId) {
        return "CHARGE:PENDING:" + orderId;
    }

    /**
     * A2 残留2（2027-01-02 复审）：用轮次因子区分第二轮痕迹（首轮无已退时沿用基键，兼容既有巡检/守卫）。
     * 旧实现每单一份痕迹（基键）：第一轮 FINALIZED 后第二轮 doRecordChargePending 见键已存在直接
     * return ⇒ 第二轮差额连新痕迹都落不了，UNKNOWN 时 reconciler 无从查单。
     */
    static String chargePendingIdempotencyKey(String orderId, int refundedTotalCents) {
        return refundedTotalCents > 0
                ? chargePendingIdempotencyKey(orderId) + ":F" + refundedTotalCents
                : chargePendingIdempotencyKey(orderId);
    }

    /**
     * F6/J10：CHARGE 流水幂等键以 **sessionId** 为轴。
     *
     * <p>旧口径含 orderId：渠道已扣、本地失败后用户重试会生成新 orderId，绕过旧幂等键再扣一次。
     * 同一 session 只有一个订单（{@code findBySessionId} 唯一），所以 sessionId 才是「这次购物」
     * 的稳定身份。没有 sessionId 的老单/测试单沿用旧键，保证历史 COMPLETED 流水仍可被识别。</p>
     */
    static String chargeIdempotencyKey(CabinetOrder order, int amountCents) {
        String sessionId = order.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            return legacyChargeIdempotencyKey(order.getOrderId(), amountCents);
        }
        return "CHARGE:S:" + sessionId + ":" + amountCents;
    }

    /** 历史键：仅用于双读识别老单，绝不再写入。 */
    private static String legacyChargeIdempotencyKey(String orderId, int amountCents) {
        return "CHARGE:" + orderId + ":" + amountCents;
    }

    /** 双读：新键优先，兼容旧键已记账的历史单。 */
    private java.util.Optional<PaymentOperation> findChargeOperation(CabinetOrder order, int amountCents) {
        java.util.Optional<PaymentOperation> op = paymentOperationRepository
                .findByIdempotencyKey(chargeIdempotencyKey(order, amountCents));
        String sessionId = order.getSessionId();
        if (op.isEmpty() && sessionId != null && !sessionId.isBlank()) {
            op = paymentOperationRepository
                    .findByIdempotencyKey(legacyChargeIdempotencyKey(order.getOrderId(), amountCents));
        }
        return op;
    }

    /**
     * A2（2027-01-02 复审）：COMPLETED 腿判定看**净额**（有效实收单源），不是「流水里有一条 COMPLETED 行」。
     *
     * <p>流水 CHARGE 1000、订单列已退 300（流水无 REFUND 行）时净实收只有 700：剩余 300 仍须补收，
     * 旧实现只看「全额键流水 COMPLETED」就短路成已付足 ⇒ 差额永远收不回。净额不足 ⇒ 不算完成。</p>
     */
    private boolean isChargeCompleted(CabinetOrder order, int amountCents) {
        java.util.Optional<PaymentOperation> opOpt = findChargeOperation(order, amountCents);
        if (opOpt.isEmpty() || !STATUS_COMPLETED.equals(opOpt.get().getStatus())) {
            return false;
        }
        PaymentOperation op = opOpt.get();
        int total = Math.max(0, order.getTotalAmountCents());
        // F6/J10：同 session 换 orderId 的重试——流水挂在旧订单上 ⇒ 按 session 幂等短路（不重复扣）
        // A2 残留3（2027-01-02 复审）：短路也要看**有效实收净额**——旧单流水毛额/已退 + 本单净额
        // 覆盖应付才短路；净额不足（旧单只部分补缴 600 / 全额后退 300）不得短路，走差额补收。
        if (op.getOrderId() != null && !op.getOrderId().isBlank()
                && !op.getOrderId().equals(order.getOrderId())) {
            return sessionEffectivePaidNetCents(order) >= total;
        }
        // A2：流水挂在本单上但净额不足（流水 1000 + 订单列已退 300 ⇒ 净 700 < 1000）
        // ⇒ 不算完成，剩余差额仍须补收
        return effectivePaidNetCents(order) >= total;
    }

    /**
     * A2 残留3（2027-01-02 复审）：同 session 换 orderId 重试时，「已收」可能挂在旧 orderId 的流水上
     * （session 幂等键 CHARGE:S:&lt;session&gt;:&lt;amount&gt; 命中的那条 COMPLETED 流水所属订单）。
     * 这里取「本单有效实收 + 同 session 旧单有效实收」= session 维度有效实收净额。
     * 无旧单（常规单）时等价于 {@link #effectivePaidNetCents(CabinetOrder)}。
     */
    private int sessionEffectivePaidNetCents(CabinetOrder order) {
        int net = effectivePaidNetCents(order);
        CabinetOrder other = sessionOtherChargeOrder(order);
        if (other != null) {
            net += effectivePaidNetCents(other);
        }
        return Math.max(0, net);
    }

    /** 同 session 旧单（session 幂等键命中的 COMPLETED 流水所属 orderId，且不是本单）的实体；无则 null。 */
    private CabinetOrder sessionOtherChargeOrder(CabinetOrder order) {
        if (order == null || order.getSessionId() == null || order.getSessionId().isBlank()) {
            return null;
        }
        int total = Math.max(0, order.getTotalAmountCents());
        String otherId = findChargeOperation(order, total)
                .map(PaymentOperation::getOrderId)
                .filter(id -> id != null && !id.isBlank() && !id.equals(order.getOrderId()))
                .orElse(null);
        if (otherId == null) {
            return null;
        }
        return cabinetOrderRepository.findById(otherId).orElseGet(() -> {
            CabinetOrder stub = new CabinetOrder();
            stub.setOrderId(otherId);
            return stub;
        });
    }

    /** 同 session（本单 + 旧单）累计已退总额——差额键/痕迹键的轮次因子（A2 残留1）。 */
    private int sessionRefundedTotalCents(CabinetOrder order) {
        int refunded = refundedTotalCents(order);
        CabinetOrder other = sessionOtherChargeOrder(order);
        if (other != null) {
            refunded += refundedTotalCents(other);
        }
        return refunded;
    }

    /**
     * A2 残留3：session 维度「独立来源毛额实收」= 本单 + 同 session 旧单（流水挂旧 orderId）。
     * 同 session 换 orderId 重试的收口证据必须把旧单流水算进来，否则差额补收后仍被 409 拒收口。
     */
    public int sessionIndependentGrossReceivedCents(CabinetOrder order) {
        int gross = independentGrossReceivedCents(order.getOrderId());
        CabinetOrder other = sessionOtherChargeOrder(order);
        if (other != null) {
            gross += independentGrossReceivedCents(other.getOrderId());
        }
        return gross;
    }

    /** A2 残留3：session 维度「独立来源净实收」= 本单独立净实收 + 同 session 旧单独立净实收。 */
    public int sessionIndependentNetReceivedCents(CabinetOrder order) {
        int net = independentNetReceivedCents(order);
        CabinetOrder other = sessionOtherChargeOrder(order);
        if (other != null) {
            net += independentNetReceivedCents(other);
        }
        return Math.max(0, net);
    }

    /**
     * 本次扣款的幂等键（A2，2027-01-02 复审）。
     *
     * <p>常规：按应付总额的键（{@code CHARGE:S:<session>:<total>}，与既有口径一致）。
     * 例外：全额键已被 COMPLETED 流水占用、但净额仍不足（excess 已退：流水 1000 + 订单列已退 300
     * ⇒ 净 700 < 1000）——差额补收必须用**独立键**（{@code CHARGE:S:<session>:<差额>}），
     * 否则 recordOperation / 余额账本按既有键幂等短路，净额永远补不齐。</p>
     */
    private String chargeIdemKeyFor(CabinetOrder order) {
        int total = Math.max(0, order.getTotalAmountCents());
        boolean totalKeyTaken = findChargeOperation(order, total)
                .map(op -> STATUS_COMPLETED.equals(op.getStatus()))
                .orElse(false);
        if (!totalKeyTaken) {
            return chargeIdempotencyKey(order, total);
        }
        int remain = remainingChargeCents(order);
        if (remain <= 0) {
            return chargeIdempotencyKey(order, total);
        }
        return chargeIdempotencyKey(order, remain) + chargeRoundSuffix(order);
    }

    /**
     * A2 残留1（2027-01-02 复审）：扣款轮次因子 —— 差额键必须能区分「第二轮」。
     *
     * <p>同单可多轮「全额 → 退款 → 差额补收」：退 300 后差 300（键 …:300:F300）；再退 300 后
     * 又差 300（键 …:300:F600）。旧键只含差额金额不含轮次，第二轮生成同键 ⇒ 余额腿账本按
     * 幂等键 replay 短路一分不扣、渠道腿先提交渠道再 recordOperation 同键静默返回（钱扣了账没记），
     * finalize 永久 409。因子取**累计已退总额**（含同 session 旧单已退，见 sessionRefundedTotalCents）：
     * 每退一轮都在变，同轮重放保持不变（幂等）。首轮无已退时不带后缀（与既有键一致）。</p>
     *
     * <p>⚠️ <b>渠道腿幂等轴未变（如实声明）</b>：agreementChargeClient.charge / alipayPayClient.payWithAgreement
     * 的 out_trade_no（渠道幂等键）仍是 orderId（见 PayScoreService.chargeWeChatPayScore /
     * chargeAlipayAgreement 传参）——本轮只对齐了**本地**幂等键（CHARGE 流水 / CHARGE_PENDING 痕迹 /
     * 对账补记）；真实渠道是否接受「同一 out_trade_no 第二笔不同金额的差额扣款」**未在真实渠道验证**
     * （无 live 渠道联调），不宣称已验证。若渠道去重同单第二笔，差额扣款会失败/回落，需真渠道联调后
     * 再决定是否给渠道侧也换 out_trade_no（会牵动 DONE 回调对账口径，勿擅自改）。</p>
     */
    private String chargeRoundSuffix(CabinetOrder order) {
        int refunded = sessionRefundedTotalCents(order);
        return refunded > 0 ? ":F" + refunded : "";
    }

    /**
     * A1（2027-01-02 复审）：混合未物化基数单的**扣款前**前置拦截。
     *
     * <p>场景：历史已付 400（冻结实收 paid_amount_cents）、应付 1000、无 HISTORICAL_BASE 标记行。
     * 旧实现放行补缴 600，扣款成功后 finalize 只认独立来源（流水 600 < 1000）⇒ 409；且全额键
     * 已 COMPLETED ⇒ 幂等短路，用户付满 1000 仍被催 400、永远收不了口。现在在**扣款前**就拒绝：
     * 一分不扣、落 HIGH 卡转人工（人工核验后补记 HISTORICAL_BASE，再走同一条补缴即可正常收口）。</p>
     */
    void guardUnmaterializedBaseBeforeCharge(CabinetOrder order) {
        guardUnmaterializedBaseBeforeCharge(order, order == null ? 0 : order.getTotalAmountCents());
    }

    /**
     * A1 残留1（2027-01-02 复审）：显式传入「应付总额」的重载——争议改单时新应付只在
     * {@code finalTotal} 里（DB 的 total 还是改单前旧值），必须用**新应付**判足额。
     */
    void guardUnmaterializedBaseBeforeCharge(CabinetOrder order, int payableTotalCents) {
        if (order == null) {
            return;
        }
        int total = Math.max(0, payableTotalCents);
        if (total <= 0) {
            return;
        }
        int unmaterialized = unmaterializedBaseCents(order);
        if (unmaterialized <= 0) {
            return;
        }
        int effective = effectivePaidNetCents(order);
        if (effective >= total) {
            return; // 已付足：不需要再扣款（走既有收口路径）
        }
        int remaining = Math.max(0, total - effective);
        try {
            if (opsExceptionService != null) {
                opsExceptionService.reportHighIndependent("CHARGE_BLOCKED_UNMAT_BASE",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                order.getDeviceId(), order.getSessionId(), order.getOrderId(), order.getUserId()),
                        null,
                        "扣款前拦截：冻结实收含未物化基数，需人工核验",
                        "orderId=" + order.getOrderId() + " 应付=" + total + " 分、有效实收=" + effective
                                + " 分、待补=" + remaining + " 分，但 paid_amount_cents="
                                + order.getPaidAmountCents() + " 分含未物化基数 " + unmaterialized
                                + " 分（无流水也无 HISTORICAL_BASE 标记）；已拒绝扣款（一分未扣），"
                                + "请核对渠道流水后补记 HISTORICAL_BASE 再补缴差额");
            }
        } catch (RuntimeException e) {
            log.error("charge blocked by unmaterialized base, report failed order={}", order.getOrderId(), e);
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "订单含未核验的历史冻结实收（未物化基数 " + unmaterialized + " 分），补缴前需人工核验；已拒绝扣款");
    }

    /**
     * 未收金额（分）——催缴单一口径（A3，2027-01-02 复审）：{@code max(0, 应付 − 有效实收)}。
     * 小程序订阅（含回退模板）/公众号/自动短信/电话档/批量催缴一律用它，不得按应付全额算。
     */
    public int unpaidCents(CabinetOrder order) {
        return ledger().unpaidCents(order);
    }

    /** H41: 独立事务落 CHARGE_PENDING 痕迹（立即提交，外层回滚不影响）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordChargePending(CabinetOrder order) {
        doRecordChargePending(order, null, order.getTotalAmountCents());
    }

    /** B1-B2：带尝试渠道/实际差额的痕迹，供 UNKNOWN 查单与补收口。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordChargePending(CabinetOrder order, String attemptedChannel, int chargeCents) {
        doRecordChargePending(order, attemptedChannel, chargeCents);
    }

    private void doRecordChargePending(CabinetOrder order, String attemptedChannel, int chargeCents) {
        String pendingKey =
                chargePendingIdempotencyKey(order.getOrderId(), sessionRefundedTotalCents(order));
        if (paymentOperationRepository.findByIdempotencyKey(pendingKey).isPresent()) {
            return;
        }
        PaymentOperation op = new PaymentOperation();
        op.setOperationId(BizIds.nextNumeric());
        op.setOrderId(order.getOrderId());
        op.setOperationType(CHARGE);
        op.setAmountCents(order.getTotalAmountCents());
        op.setChannel(order.getPayChannel() != null && !order.getPayChannel().isBlank()
                ? order.getPayChannel() : "PENDING");
        op.setAttemptedChannel(attemptedChannel == null || attemptedChannel.isBlank()
                ? null : attemptedChannel.trim().toUpperCase(Locale.ROOT));
        op.setChargeCents(chargeCents);
        op.setStatus("CHARGE_PENDING");
        // F3：痕迹行必须带 userId —— CHARGE_SETTLED_NOT_BOOKED 告警要靠它定位到人，
        // 原来只有 orderId，运维得再查一次订单才知道是谁的钱。
        op.setUserId(order.getUserId());
        op.setIdempotencyKey(pendingKey);
        op.setReason("渠道扣款进行中（CHARGE_PENDING，事务外痕迹）");
        paymentOperationRepository.save(op);
    }

    /** B1-B2：是否仍有未收口的渠道扣款痕迹（含带轮次因子的差额轮痕迹，A2 残留2）。 */
    public boolean hasChargePending(String orderId) {
        if (paymentOperationRepository.findByIdempotencyKey(chargePendingIdempotencyKey(orderId))
                .map(op -> "CHARGE_PENDING".equals(op.getStatus()))
                .orElse(false)) {
            return true;
        }
        return paymentOperationRepository.findChargePendingTraces(orderId).stream()
                .anyMatch(op -> "CHARGE_PENDING".equals(op.getStatus()));
    }

    /**
     * F3（2026-11-17）：{@code hasChargePending} 的**补集缺口**——痕迹已 FINALIZED，
     * 但本地一分钱都没落账。
     *
     * <p>为什么必须单独有一个判据：旧实现里渠道扣款成功后**立即**（REQUIRES_NEW）
     * 把痕迹标 FINALIZED，而外层结算事务此后还可能整体回滚（分账、订单状态、余额腿任何
     * 一处抛）。于是「渠道已扣、本地无账」这件事只剩一条 FINALIZED 痕迹，而
     * {@link #hasChargePending} 只认 PENDING ⇒ 巡检扫不到、告警不响、重试换 orderId 再扣一次。
     * 判据取「痕迹带渠道单号（渠道确实扣过）+ 订单侧没有 COMPLETED 的 CHARGE 流水（本地没记账）」
     * 两端同时成立，避免把「渠道判回落余额」那种无单号的 FINALIZED 误判成资损。</p>
     */
    public boolean hasUnsettledCharge(String orderId) {
        if (hasChargePending(orderId)) {
            return true;
        }
        PaymentOperation trace = paymentOperationRepository
                .findByIdempotencyKey(chargePendingIdempotencyKey(orderId)).orElse(null);
        if (trace == null) {
            return false;
        }
        boolean chargedWithTradeNo = "FINALIZED".equals(trace.getStatus())
                && trace.getGatewayTradeNo() != null && !trace.getGatewayTradeNo().isBlank();
        return chargedWithTradeNo && !hasCompletedChargeOperation(orderId);
    }

    /** 订单是否已经落过 COMPLETED 的渠道扣款流水（= 本地记账真的发生了）。 */
    private boolean hasCompletedChargeOperation(String orderId) {
        Long booked = paymentOperationRepository.selectCount(
                Wrappers.<PaymentOperation>lambdaQuery()
                        .eq(PaymentOperation::getOrderId, orderId)
                        .eq(PaymentOperation::getOperationType, CHARGE)
                        .eq(PaymentOperation::getStatus, STATUS_COMPLETED));
        return booked != null && booked > 0;
    }

    enum ChargeQueryStatus { SUCCESS, FAILED, UNKNOWN }

    record ChargeQueryResult(ChargeQueryStatus status, String channel, String tradeNo, Integer amountCents) {
        static ChargeQueryResult unknown(String channel) {
            return new ChargeQueryResult(ChargeQueryStatus.UNKNOWN, channel, null, null);
        }
    }

    // ---- 批次C拆分第二刀：渠道查单已纯搬移至 OrderChargeQueryService，此处保留委托入口 ----
    @Autowired(required = false)
    private OrderChargeQueryService chargeQueryService;

    private OrderChargeQueryService chargeQuery() {
        OrderChargeQueryService s = chargeQueryService;
        if (s == null) {
            // 手工构造（单测夹具）未注入时按同一 client 现场建无状态组件，行为不变。
            s = new OrderChargeQueryService(alipayPayClient, agreementChargeClient);
            chargeQueryService = s;
        }
        return s;
    }

    public ChargeQueryResult queryPendingCharge(PaymentOperation pending) {
        return chargeQuery().queryPendingCharge(pending);
    }

    /**
     * B1-B2：reconciler 确认渠道 SUCCESS 后补记 CHARGE 流水（幂等键同主链，重复调用只补一次），
     * 并把订单渠道/单号回填。必须在持有订单支付锁时调用；finalize 由调用方另开事务。
     */
    public void recordReconciledCharge(CabinetOrder order, int traceTotalCents, String channel,
                                       int chargeCents, String tradeNo) {
        // A2 残留2（2027-01-02 复审）：补记键必须与主链同源（chargeIdemKeyFor：全额键已占时用
        // 差额键 + 轮次因子）。旧实现固定用全额键 chargeIdempotencyKey(order, traceTotalCents) ——
        // 差额渠道扣款（结果未知 → 查单 SUCCESS）补记时全额键早已 COMPLETED，recordOperation
        // 见键已存在静默跳过 ⇒ 钱扣了账没记、finalize 永久 409、每轮重试。
        if (!isChargeCompleted(order, traceTotalCents)) {
            String idemKey = chargeIdemKeyFor(order);
            if (!paymentOperationRepository.findByIdempotencyKey(idemKey).isPresent()) {
                recordOperation(order, CHARGE, chargeCents, channel, idemKey, tradeNo, "reconciled charge");
            }
        }
        order.setPayChannel(channel);
        order.setPayTradeNo(tradeNo);
        ensurePaymentOperationId(order);
        cabinetOrderRepository.updateById(order);
    }

    static String refundInitiatedIdempotencyKey(String refundIdemKey) {
        return "REFUND:INIT:" + refundIdemKey;
    }

    /**
     * B1/G1（2026-10-15）：渠道退款提交前落「已发起」痕迹（REQUIRES_NEW 立即提交，外层回滚不影响）。
     * 对齐 recordChargePending 范式；REFUND_INITIATED 行不计入 netCompletedCents（审计行），
     * 由 RefundRetryScheduler 查单/幂等重发闭环；deterministicRefundNo 同号重发渠道侧幂等不双退。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRefundInitiated(OrderRefundPrep prep) {
        // CONCURRENCY: 调用方持订单分布式锁，trace 按 idempotency_key 唯一约束只插一次。
        String key = refundInitiatedIdempotencyKey(prep.idemKey());
        if (paymentOperationRepository.findByIdempotencyKey(key).isPresent()) {
            return;
        }
        PaymentOperation op = new PaymentOperation();
        op.setOperationId(BizIds.nextNumeric());
        op.setOrderId(prep.orderId());
        op.setOperationType(REFUND);
        op.setAmountCents(prep.channelRefundCents());
        op.setChannel(prep.channel());
        op.setStatus("REFUND_INITIATED");
        op.setIdempotencyKey(key);
        op.setGatewayTradeNo(deterministicRefundNo(prep.idemKey()));
        op.setReason("渠道退款进行中（REFUND_INITIATED，事务外痕迹）");
        op.setRefundContextJson(RefundResumeService.orderContextJson(prep.refundContext()));
        paymentOperationRepository.save(op);
    }

    /** 退款闭环（COMPLETED 流水已落）后把痕迹行推进 FINALIZED；无痕迹行时静默（旧数据）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeRefundInitiated(String refundIdemKey) {
        paymentOperationRepository.findByIdempotencyKey(refundInitiatedIdempotencyKey(refundIdemKey))
                .ifPresent(op -> {
                    if ("REFUND_INITIATED".equals(op.getStatus())) {
                        op.setStatus("FINALIZED");
                        op.setUpdatedAt(Instant.now());
                        paymentOperationRepository.updateById(op);
                    }
                });
    }

    /**
     * H41: 渠道成功后把 CHARGE_PENDING 标记为 FINALIZED（仅审计；不计入 netCompletedCents）。
     * A2 残留2：同时收口带轮次因子的差额轮痕迹（旧实现只认基键 ⇒ 第二轮痕迹永不 FINALIZED）。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeChargePending(String orderId, String tradeNo) {
        String baseKey = chargePendingIdempotencyKey(orderId);
        paymentOperationRepository.findByIdempotencyKey(baseKey)
                .filter(op -> "CHARGE_PENDING".equals(op.getStatus()))
                .ifPresent(op -> {
                    op.setStatus("FINALIZED");
                    if (tradeNo != null && !tradeNo.isBlank()) {
                        op.setGatewayTradeNo(tradeNo);
                    }
                    paymentOperationRepository.updateById(op);
                });
        // A2 残留2：带轮次因子的差额轮痕迹（CHARGE:PENDING:<orderId>:F<已退>）一并收口
        for (PaymentOperation trace : paymentOperationRepository.findChargePendingTraces(orderId)) {
            if (!"CHARGE_PENDING".equals(trace.getStatus()) || baseKey.equals(trace.getIdempotencyKey())) {
                continue;
            }
            trace.setStatus("FINALIZED");
            if (tradeNo != null && !tradeNo.isBlank()) {
                trace.setGatewayTradeNo(tradeNo);
            }
            paymentOperationRepository.updateById(trace);
        }
    }

    /**
     * F3（2026-11-17）：渠道扣款成功后的痕迹收口——**只在本地事务提交之后**执行。
     *
     * <p>旧写法在渠道返回成功的位置直接 `finalizeChargePending(...)`，而它是
     * {@code REQUIRES_NEW}：独立提交，不管外层成不成。于是主结算链（
     * {@code SettlementSettleOrchestrator#processRecognitionResultInTx} 那个大事务）里
     * 后续任一步抛错回滚后，钱已经在渠道被扣、本地账却回滚了，而唯一的证据行已被标成
     * 「已收口」⇒ 巡检（{@link #hasChargePending}）看不见，重试又换 orderId 再扣一次。</p>
     *
     * <p>两种调用环境必须区别对待：</p>
     * <ul>
     *   <li><b>有活动事务</b>（主结算链）：注册 afterCommit 回调。回滚 ⇒ 回调不执行 ⇒
     *       痕迹保持 CHARGE_PENDING，巡检能捞到、能按渠道结果收敛。</li>
     *   <li><b>无活动事务</b>（补扣链 {@code UnpaidOrderService#chargeAndFinalize}：
     *       MA-274 已把渠道 HTTP 挪到事务外）：**刻意不收口**——痕迹归
     *       {@code finalizeCollected} 在本地落账提交后自己收口；在这里提前收口正是要修的缺陷。</li>
     * </ul>
     */
    void settleChargeTraceAfterCommit(String orderId, String tradeNo) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            log.debug("charge trace kept pending (no active tx), caller owns finalize order={}", orderId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    self.finalizeChargePending(orderId, tradeNo);
                } catch (RuntimeException e) {
                    // 提交已成功、只是痕迹没收口：绝不能把异常抛回调用方（那会让「扣款成功」
                    // 被读成「扣款失败」），交给下一轮巡检按 PENDING 收口。
                    log.error("finalize charge trace after commit failed order={} tradeNo={}",
                            orderId, tradeNo, e);
                }
            }
        });
    }

    // ---- 批次C拆分第三刀：支付分痕迹/取消释放已纯搬移至 OrderPayScoreService，此处保留委托入口 ----
    @Autowired(required = false)
    private OrderPayScoreService payScoreOrderService;

    private OrderPayScoreService payScoreOrders() {
        OrderPayScoreService s = payScoreOrderService;
        if (s == null) {
            // 手工构造（单测夹具）未注入时按同一 mapper/dispatcher 现场建无状态组件，行为不变。
            s = new OrderPayScoreService(payScoreOrderMapper, opsAlertDispatcher);
            payScoreOrderService = s;
        }
        return s;
    }

    private void recordPayScoreOrder(CabinetOrder order, UserInfo user, PayScoreService.ChargeResult charge,
                                     int chargeCents) {
        payScoreOrders().recordPayScoreOrder(order, user, charge, chargeCents);
    }

    public void cancelPayScoreOrdersForSession(String orderId) {
        payScoreOrders().cancelPayScoreOrdersForSession(orderId);
    }

    /**
     * 本次应收差额 = 应付 − 有效实收；余额腿与渠道腿必须共用这一条口径，否则组合腿会重复扣。
     * P1-2（2026-12-31）：有效实收统一走 {@link #effectivePaidNetCents(CabinetOrder)} 单源
     * （流水净额 与「冻结实收 − 已退」取 max），不再在这里写第三、第四套口径。
     */
    private int remainingChargeCents(CabinetOrder order) {
        // P1-4（2026-12-31 复审）：已全额退款 ⇒ 剩余可收 0（不得再扣、不得再走 ASYNC 全额完结）
        if (fullyRefunded(order)) {
            return 0;
        }
        // A2 残留3：同 session 换 orderId 重试时，旧单流水已收的部分必须扣掉（走**差额**补收而非全额）
        return Math.max(0, order.getTotalAmountCents() - sessionEffectivePaidNetCents(order));
    }

    /** 已全额退款：毛额收过钱且已退 ≥ 毛额（P1-4）。 */
    public boolean fullyRefunded(CabinetOrder order) {
        return ledger().fullyRefunded(order);
    }

    /** 独立来源毛额实收 = 流水毛额 + 显式历史基数标记行（P1-2：finalize 的足额证据只认它）。 */
    public int independentGrossReceivedCents(String orderId) {
        return ledger().independentGrossReceivedCents(orderId);
    }

    /** 独立来源净实收 = max(0, 独立毛额实收 − 已退总额)（finalize 足额判据）。 */
    public int independentNetReceivedCents(CabinetOrder order) {
        return ledger().independentNetReceivedCents(order);
    }

    /** 可原路退金额 = max(0, 流水毛额 − 已退总额)（免单/全额退的应退总额口径，P1-3）。 */
    public int refundableCents(CabinetOrder order) {
        return ledger().refundableCents(order);
    }

    /** 已退总额 = max(流水退款, 订单 refunded_cents)。 */
    public int refundedTotalCents(CabinetOrder order) {
        return ledger().refundedTotalCents(order);
    }

    /** 未物化的冻结基数 = paid_amount_cents 超出现有独立来源的部分（来源不明，需人工核验补记）。 */
    public int unmaterializedBaseCents(CabinetOrder order) {
        return ledger().unmaterializedBaseCents(order);
    }

    /** 显式历史基数（HISTORICAL_BASE 标记行之和）。 */
    public int historicalBaseCents(String orderId) {
        return ledger().historicalBaseCents(orderId);
    }

    /**
     * 有效实收净额（分）——全仓唯一口径（P1-2，2026-12-31），口径定义见
     * {@link OrderPaymentLedgerService#effectivePaidNetCents(CabinetOrder)}：
     * {@code max(流水净额, 冻结实收 − 已退)}，取 max 不取 sum。
     */
    public int effectivePaidNetCents(CabinetOrder order) {
        return ledger().effectivePaidNetCents(order);
    }

    private void applyBalanceCharge(CabinetOrder order, ShoppingSession session, String idemKey) {
        // F1 净额口径：本次应收 = 应付 − 已完成净额（fresh 结算=全额；F1 竞态 PENDING 补扣=冲抵后差额）
        int chargeAmount = remainingChargeCents(order);
        if (chargeAmount <= 0) {
            // 冲抵已覆盖全额（F1 竞态后 collect 场景）：净额已含冲抵，无需再扣
            return;
        }
        int remainDebit = chargeAmount;
        int captured = 0;
        if (session != null) {
            var captureResult = consumerPreauthService.captureForCharge(session, chargeAmount, order.getOrderId());
            remainDebit = captureResult.remainDebitCents();
            captured = Math.max(0, captureResult.capturedCents());
            // F1-B：锁内预判不足 → 业务信号（BalanceInsufficientException 由 chargeOrder noRollbackFor 放行，
            // 上层转 PENDING 并保留冲抵；无异常穿越 txTemplate，事务不被毒化）
            if (captureResult.remainderUnpaid()) {
                throw new BalanceInsufficientException(
                        "余额不足，开门预授权冲抵部分（" + captured + " 分）已保留，差额转待支付");
            }
        }
        // 审计 P0-4 记账不变量：PREAUTH_CAPTURE 行（captureForCharge 内落账）与余额 CHARGE 行
        // 合计必须恰为应付——此处不再另记任何 CHARGE（原「CHARGE:PREAUTH」块与终段全额 CHARGE
        // 均为重复记账，实测净额 140/200/200，OrderPaymentChargeInvariantTest 钉住三场景）。
        if (remainDebit > 0) {
            var operation = changeBalanceForCharge(order, remainDebit, idemKey);
            order.setPaymentOperationId(operation.getOperationId());
            order.setBalanceBeforeCents(operation.getBalanceBeforeCents());
            order.setBalanceAfterCents(operation.getBalanceAfterCents());
        }
    }

    /**
     * MA-066：账本的「余额不足」是 412 {@code ResponseStatusException}，不在
     * {@code chargeOrder} 的 {@code noRollbackFor} 名单里 ⇒ 参与事务被标 rollback-only，
     * 上层按欠款转 PENDING 后照常提交反而抛 {@code UnexpectedRollbackException}
     * （活栈实测：争议 CONFIRM 给余额不足的用户生成欠款单 → 500、订单/工单/风控整链回滚）。
     * 这里折成 F1-B 同款业务信号：{@code GlobalExceptionHandler} 仍映射 412，HTTP 口径不变。
     */
    private PaymentOperation changeBalanceForCharge(CabinetOrder order, int remainDebit, String idemKey) {
        try {
            return balanceLedgerService.change(order.getUserId(), -remainDebit, CHARGE,
                    order.getOrderId(), idemKey, "order charge");
        } catch (ResponseStatusException e) {
            String reason = e.getReason();
            boolean insufficient = e.getStatusCode() == HttpStatus.PRECONDITION_FAILED
                    && reason != null
                    && (reason.contains("余额") || reason.toLowerCase().contains("insufficient"));
            if (!insufficient) {
                throw e;
            }
            throw new BalanceInsufficientException(reason);
        }
    }

    // ---- 批次C拆分：账本读面/指纹查询已纯搬移至 OrderPaymentLedgerService，此处保留委托入口 ----
    @Autowired(required = false)
    private OrderPaymentLedgerService ledgerService;

    private OrderPaymentLedgerService ledger() {
        OrderPaymentLedgerService s = ledgerService;
        if (s == null) {
            // 手工构造（单测夹具）未注入时按同一 mapper 现场建无状态组件，行为不变。
            s = new OrderPaymentLedgerService(paymentOperationRepository);
            ledgerService = s;
        }
        return s;
    }

    public int netCompletedCents(String orderId) {
        return ledger().netCompletedCents(orderId);
    }

    public int chargedCompletedCents(String orderId) {
        return ledger().chargedCompletedCents(orderId);
    }

    public void freezePaidAmount(CabinetOrder order) {
        ledger().freezePaidAmount(order);
    }

    public int refundedCompletedCents(String orderId) {
        return ledger().refundedCompletedCents(orderId);
    }

    /** 单张订单的已完成流水口径（扣款合计、退款合计），与单笔方法逐字段同源。 */
    public record LedgerTotals(int chargedCents, int refundedCents) {}

    public Map<String, LedgerTotals> completedLedgerByOrderIds(Collection<String> orderIds) {
        return ledger().completedLedgerByOrderIds(orderIds);
    }

    public Optional<PaymentOperation> findCompletedRefundByFingerprint(String orderId, String fingerprint) {
        return ledger().findCompletedRefundByFingerprint(orderId, fingerprint);
    }

    public Optional<PaymentOperation> findCompletedRefundByOperation(String orderId, String fingerprint,
                                                                     String clientRefundId) {
        return ledger().findCompletedRefundByOperation(orderId, fingerprint, clientRefundId);
    }

    public int findCompletedRefundCentsByFingerprint(String orderId, String fingerprint) {
        return ledger().findCompletedRefundCentsByFingerprint(orderId, fingerprint);
    }

    public int findCompletedRefundCentsByOperation(String orderId, String fingerprint, String clientRefundId) {
        return ledger().findCompletedRefundCentsByOperation(orderId, fingerprint, clientRefundId);
    }

    /** 部分退 prepare 已提交的本地标记（与 prepare 同事务写入，用于重试时跳过二次扣行）。 */
    public static final String PARTIAL_REFUND_PREPARED_MARKER =
            OrderPaymentLedgerService.PARTIAL_REFUND_PREPARED_MARKER;

    @Transactional
    public void markPartialRefundPrepared(String orderId, String fingerprint) {
        ledger().markPartialRefundPrepared(orderId, fingerprint);
    }

    @Transactional
    public void markPartialRefundPrepared(String orderId, String fingerprint, String clientRefundId) {
        ledger().markPartialRefundPrepared(orderId, fingerprint, clientRefundId);
    }

    public boolean isPartialRefundPrepared(String orderId, String fingerprint) {
        return ledger().isPartialRefundPrepared(orderId, fingerprint);
    }

    public boolean isPartialRefundPrepared(String orderId, String fingerprint, String clientRefundId) {
        return ledger().isPartialRefundPrepared(orderId, fingerprint, clientRefundId);
    }

    public boolean isPartialRefundFinalized(String orderId, String fingerprint, String clientRefundId) {
        return ledger().isPartialRefundFinalized(orderId, fingerprint, clientRefundId);
    }

    public java.util.Optional<RefundResumeService.OrderRefundContext> findPartialRefundContext(
            String orderId, String fingerprint, String clientRefundId) {
        return ledger().findPartialRefundContext(orderId, fingerprint, clientRefundId);
    }

    public java.util.Optional<RefundResumeService.OrderRefundContext> findRefundContextByToken(
            String orderId, String resumeToken) {
        return ledger().findRefundContextByToken(orderId, resumeToken);
    }

    public java.util.List<PaymentOperation> findStaleChargePending(java.time.Instant cutoff, int limit) {
        return ledger().findStaleChargePending(cutoff, limit);
    }

    public java.util.List<java.util.Map<String, Object>> findRefundSyncNotAdvanced(int limit) {
        return ledger().findRefundSyncNotAdvanced(limit);
    }

    public java.util.List<PaymentOperation> findSettledButUnbooked(int limit) {
        return ledger().findSettledButUnbooked(limit);
    }

    private void releaseSessionPreauth(CabinetOrder order) {
        if (order.getSessionId() == null || order.getSessionId().isBlank()) {
            return;
        }
        sessionRepository.findById(order.getSessionId()).ifPresent(consumerPreauthService::releaseIfFrozen);
    }

    /**
     * 争议改单差额：无外层长事务包裹渠道。
     * 短事务准备 → 真实 PayScore/退款 HTTP（事务外）→ 短事务落库；余额/mock 一次短事务完成。
     */
    public void applyPaymentDelta(CabinetOrder order, int deltaCents) {
        if (deltaCents == 0) {
            return;
        }
        if (deltaCents < 0) {
            if (!refundOrder(order, -deltaCents, "争议改单退差")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "退款尚未确认，请稍后重试");
            }
            return;
        }
        if (!distributedLockService.tryLock(orderPaymentLockKey(order.getOrderId()), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单支付处理中，请稍后重试");
        }
        try {
            AdjustChargePrep prep = self.prepareAdjustCharge(order.getOrderId(), deltaCents);
            if (prep == null || prep.skipped()) {
                refreshCallerOrder(order);
                return;
            }
            if (prep.needsLiveChannel()) {
                PayScoreService.ChargeResult charge = executeLiveAdjustCharge(prep);
                self.finalizeAdjustCharge(prep, charge);
            }
            refreshCallerOrder(order);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(orderPaymentLockKey(order.getOrderId()));
        }
    }

    /**
     * 订单退款：无外层长事务包裹渠道。
     * 短事务准备 → 微信/支付宝 HTTP（事务外）→ 短事务落库；余额/mock 一次短事务完成。
     *
     * @return true=已执行退款（含 finalize）；false=幂等跳过（同 idemKey 已有完成记录，
     *         <b>渠道未执行</b>）。调用方若依赖「渠道必然执行」继续本地推进（如按行部分退款
     *         改行/记账/冲正分账），必须检测 false 并中止，否则重演 AU-175（钱没退账已退）。
     *         早退（amount≤0）返回 true——无渠道动作属设计内，
     *         由 finalize 的单调兜底记账。
     *         （2026-11-11 起 OPERATOR 号段不再豁免：运营/商户管理员账号消费照常扣余额。）
     */
    public boolean refundOrder(CabinetOrder order, int amountCents, String reason) {
        return refundOrder(order, amountCents, reason, null);
    }

    // MA-300（2026-11-15 拍板：本方法刻意**不迁移订单状态**）：退款后订单保持 PAID、
    // 只累计 refunded_cents/refunded_at——这是常态而非缺陷。资金正确性已由净额口径闭环
    // （CommissionBaseCalc.netCents = 冻结毛额 − refunded；MA-270 分账回算 + 巡检
    // REVENUE_SPLIT_REFUND_STALE 兜底），而「按 refunded 迁移 PARTIAL_REFUNDED/REFUNDED」
    // 会与 SettlementPartialRefundService / DisputeService / BalanceRefundService 等
    // 自带 setStatus 的 6 条调用链打架，收益仅 UI 展示。勿「顺手」补状态迁移。


    /**
     * AU-175：带幂等键覆盖的重载。按行部分退款传「订单+金额+行集指纹」键——同单同额、
     * 不同商品行的两笔退款是合法业务，不得被 M02 的「订单+金额」键误判为重放。
     * {@code idemKeyOverride} 为 null 时回落原 M02 键（存量调用方语义不变）。
     */
    public boolean refundOrder(CabinetOrder order, int amountCents, String reason, String idemKeyOverride) {
        return refundOrder(order, amountCents, reason, idemKeyOverride, null);
    }

    /** 带调用方续跑上下文的退款；PROCESSING 时上下文先落库，SUCCESS 后由原调用方或扫描补跑。 */
    public boolean refundOrder(CabinetOrder order, int amountCents, String reason, String idemKeyOverride,
                               RefundResumeService.OrderRefundContext refundContext) {
        if (amountCents <= 0) {
            return true;
        }
        if (!distributedLockService.tryLock(orderPaymentLockKey(order.getOrderId()), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单支付处理中，请稍后重试");
        }
        try {
            OrderRefundPrep prep = self.prepareOrderRefund(
                    order.getOrderId(), amountCents, reason, idemKeyOverride, refundContext);
            if (prep == null || prep.skipped()) {
                refreshCallerOrder(order);
                return false;
            }
            if (prep.needsLiveChannel()) {
                // B1/G1（2026-10-15）：HTTP 前以独立事务落 REFUND_INITIATED 痕迹（H41/M27 同构）——
                // 此前渠道提交失败/进程中断本地零痕迹，「钱已退、账未记」只能靠 T+1 对账金额级兜底；
                // 痕迹行由 RefundRetryScheduler 分钟级查单/幂等重发闭环。
                self.recordRefundInitiated(prep);
                String refundStatus = executeLiveChannelRefund(prep);
                if (!self.finalizeLiveOrderRefund(prep, refundStatus)) {
                    // P1-1（2026-12-05）：ABNORMAL 与「未确认」必须给不同出口。
                    // 原实现只把 PROCESSING 归到「处理中」，UNKNOWN 落进 ABNORMAL 分支的
                    // BAD_GATEWAY 文案「结果异常，已转人工核对」—— 运营会以为渠道明确失败、
                    // 可以改走钱包/转账再退一笔，而实际是「不知道退没退」⇒ 可能退两笔。
                    if (!isAbnormalRefundStatus(refundStatus)) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "渠道退款状态未确认（status=" + refundStatus + "），已保留查单痕迹并告警；"
                                        + "请勿重复发起，等退款对账收口后再完成订单退款");
                    }
                    // R20-1：渠道 ABNORMAL ⇒ 不记已退、不清痕迹、不回扣积分、不冲分账。
                    // 必须抛错让调用方中止（保持订单原状态），否则「钱没退成、单已 REFUNDED」。
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                            "渠道退款结果异常（ABNORMAL），已转人工核对；订单未标记退款");
                }
                if (prep.refundContext() == null) {
                    self.finalizeRefundInitiated(prep.idemKey());
                }
            }
            refreshCallerOrder(order);
            clawbackPointsQuietly(prep.userId(), prep.refundCents(), prep.orderId(), prep.idemKey());
            if (notificationService != null) {
                // WA-063：通知键必须与终结器 SettlementPartialRefundService 完全同源（refundNotificationKey）——
                // 旧实现两侧各用一把键（我方 resumeToken 不带金额，终结器按「行集指纹+本次退款金额」），
                // 同一笔退款两把持久化幂等键并存 ⇒ 站内信 insertIgnore 不收敛，可能双发；
                // 2026-11-30 clientRefundId 改造后两侧统一到含 :C:<clientRefundId> 的 per-op 键。
                notificationService.notifyRefundAfterCommit(prep.userId(), prep.orderId(),
                        prep.refundCents(), true, refundNotificationKey(prep));
            }
            return true;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(orderPaymentLockKey(order.getOrderId()));
        }
    }

    public record OrderRefundPrep(
            String orderId,
            long userId,
            int refundCents,
            int channelLegCents,
            String reason,
            String idemKey,
            String channel,
            String payTradeNo,
            int originalChargeTotalCents,
            boolean skipped,
            boolean needsLiveChannel,
            RefundResumeService.OrderRefundContext refundContext) {

        /** 兼容既有测试/调用方构造点；新调用方通过 prepare 重载持久化上下文。 */
        public OrderRefundPrep(String orderId, long userId, int refundCents, int channelLegCents,
                               String reason, String idemKey, String channel, String payTradeNo,
                               int originalChargeTotalCents, boolean skipped, boolean needsLiveChannel) {
            this(orderId, userId, refundCents, channelLegCents, reason, idemKey, channel, payTradeNo,
                    originalChargeTotalCents, skipped, needsLiveChannel, null);
        }

        public OrderRefundPrep withRefundContext(RefundResumeService.OrderRefundContext context) {
            return new OrderRefundPrep(orderId, userId, refundCents, channelLegCents, reason, idemKey,
                    channel, payTradeNo, originalChargeTotalCents, skipped, needsLiveChannel, context);
        }

        /**
         * 要交给渠道/本地渠道支路处理的那条腿的金额（MA-161）。
         *
         * <p>{@code refundCents} 的既有语义**不能动**：`:681` 的积分回扣与痕迹行合计都以它为准，
         * 把它改成「渠道腿」会静默少算余额腿——正是本条缺陷要修的东西。所以这里加分量：
         * 0 表示「没拆腿」⇒ 退化成 {@code refundCents}，存量单渠道单行为逐字不变。</p>
         */
        public int channelRefundCents() {
            return channelLegCents > 0 ? channelLegCents : refundCents;
        }

        /** 本次退款里已由余额腿处理掉的金额（其余归渠道腿）。 */
        public int balanceLegCents() {
            return channelLegCents > 0 ? refundCents - channelLegCents : 0;
        }
    }

    public record AdjustChargePrep(
            String orderId,
            long userId,
            int deltaCents,
            String idemKey,
            String preferredChannel,
            boolean skipped,
            boolean needsLiveChannel) {
    }

    /**
     * 短事务：校验并完成余额/mock 退款；真实渠道仅准备参数（不调 HTTP）。
     */
    @Transactional
    public OrderRefundPrep prepareOrderRefund(String orderId, int amountCents, String reason) {
        return prepareOrderRefund(orderId, amountCents, reason, null);
    }

    /**
     * AU-175：{@code idemKeyOverride} 非空时覆盖 M02 的「订单+金额」键（按行部分退款传
     * 订单+金额+行集指纹，使同单同额不同行的合法第二笔不被误判重放）。null 语义不变。
     */
    @Transactional
    public OrderRefundPrep prepareOrderRefund(String orderId, int amountCents, String reason,
                                              String idemKeyOverride) {
        return prepareOrderRefund(orderId, amountCents, reason, idemKeyOverride, null);
    }

    @Transactional
    public OrderRefundPrep prepareOrderRefund(String orderId, int amountCents, String reason,
                                              String idemKeyOverride,
                                              RefundResumeService.OrderRefundContext refundContext) {
        CabinetOrder locked = cabinetOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        // P1-3（2026-12-31 复审）：可退上限要扣掉**已退总额**（max(流水退款, 订单 refunded_cents)），
        // 把「订单列已记已退、流水还没落」的混合形态也扣掉，否则那部分会被二次退出去。
        // 口径：净额 = 流水净额 − 订单列比流水多记的已退额（excess）。
        int ledgerNetBefore = Math.max(0, paymentOperationRepository.netCompletedCents(locked.getOrderId()));
        int ledgerRefundedBefore = Math.max(0, paymentOperationRepository.refundedCompletedCents(locked.getOrderId()));
        int excessRefunded = Math.max(0, Math.max(0, locked.getRefundedCents()) - ledgerRefundedBefore);
        int netCharged = Math.max(0, ledgerNetBefore - excessRefunded);
        if (netCharged <= 0) {
            // P1-5（2026-12-31）：历史无流水已付单（只有冻结实收 paid_amount_cents）不能静默 skipped——
            // 旧实现返回 skipped=true，调用方（免单退款/部分退）当「已退 0」继续收口，用户的钱被吞。
            // 口径：冻结实收（扣已退）> 0 ⇒ 落 HIGH 异常转人工（流水缺失时拆不出渠道/余额腿，不得猜渠道）；
            // 确实一分未收才是真 skipped。
            int frozenNet = Math.max(0,
                    locked.getPaidAmountCents() - Math.max(0, locked.getRefundedCents()));
            if (frozenNet > 0) {
                if (opsExceptionService != null) {
                    // P1-1（复审）：HIGH 走独立事务上报——本方法抛 409 后主事务回滚，
                    // 旧 report(...) 同事务会把 HIGH 卡一并回滚丢失。
                    opsExceptionService.reportHighIndependent("REFUND_HISTORICAL_NO_LEDGER",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                    locked.getDeviceId(), locked.getSessionId(), locked.getOrderId(),
                                    locked.getUserId()),
                            null,
                            "历史无流水已付单退款需人工处置",
                            "orderId=" + locked.getOrderId() + " 冻结实收 " + locked.getPaidAmountCents()
                                    + " 分、已退 " + locked.getRefundedCents() + " 分，但无 payment_operation 流水；"
                                    + "请求退款 " + amountCents + " 分，无法自动拆腿，请人工核实后原路退款");
                } else {
                    log.error("historical paid order refund blocked but opsExceptionService missing order={} frozenNet={}",
                            locked.getOrderId(), frozenNet);
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该单为历史无流水已付单（冻结实收 " + locked.getPaidAmountCents()
                                + " 分），退款需人工处理，未自动跳过");
            }
            log.warn("skip refund without prior charge order={} requested={}", locked.getOrderId(), amountCents);
            return new OrderRefundPrep(orderId, locked.getUserId(), 0, 0, reason, null, null, null, 0, true, false)
                    .withRefundContext(refundContext);
        }
        int refundCents = Math.min(amountCents, netCharged);
        // M02: 幂等键只含订单+金额（reason 可变，勿入键，否则同单同额不同文案会重复退款）；
        // AU-175：按行部分退款场景由调用方传行集指纹键覆盖。
        // 🔴 MA-161 A2：键里的金额取「请求额与毛实扣的较小者」，**不取** refundCents（=与净额取小）。
        // 拆腿单的余额腿在 prepare 内就落账，净额随之变小 ⇒ 若键按净额算，渠道失败后的重试会换一个键，
        // deterministicRefundNo 随之变化，微信那边就变成**另一笔新退款**（双退风险）。毛额在退款前后不变，
        // 同一请求的重试因此稳定复用一个 outRefundNo。
        int grossCharged = paymentOperationRepository.chargedCompletedCents(locked.getOrderId());
        // 毛额读不到（正常数据不可能：net>0 ⇒ 必有一条入账行）时退回净额，至少保证键里不是 0。
        int keyAmount = grossCharged > 0 ? Math.min(amountCents, grossCharged) : refundCents;
        String idemKey = idemKeyOverride != null && !idemKeyOverride.isBlank()
                ? idemKeyOverride
                : "REFUND:" + locked.getOrderId() + ":" + keyAmount;
        if (isCompleted(idemKey)) {
            return new OrderRefundPrep(orderId, locked.getUserId(), refundCents, 0, reason, idemKey,
                    locked.getPayChannel(), locked.getPayTradeNo(), 0, true, false)
                    .withRefundContext(refundContext);
        }
        String channel = locked.getPayChannel() != null ? locked.getPayChannel() : PayChannels.BALANCE;
        // MA-161：组合单（钱包冲抵 + 渠道补缴）不能把整笔压给一个渠道——网关那笔交易只收了它自己那条腿。
        List<ChannelCharge> breakdown = channelChargeBreakdown(locked.getOrderId());
        int breakdownTotal = breakdown.stream().mapToInt(ChannelCharge::chargedCents).sum();
        List<RefundLeg> legs;
        if (breakdownTotal <= 0) {
            // 生产里不可能出现：netCompletedCents 与分解读的是同一批 COMPLETED 流水，
            // net>0  ⇒ 分解必>0。走到这里只可能是流水缺失/旧数据 ⇒ 不拆腿，退回单渠道旧路径，
            // 但必须 WARN 留痕——静默退回等于把 MA-161 又藏回去。
            log.warn("refund leg breakdown empty despite net charged>0, fallback to single-leg "
                    + "order={} net={} requested={}", locked.getOrderId(), netCharged, refundCents);
            legs = List.of();
        } else {
            legs = planRefundLegs(breakdown, refundCents);
        }
        int balanceLeg = legAmount(legs, PayChannels.BALANCE);
        List<RefundLeg> channelLegs = legs.stream()
                .filter(l -> !PayChannels.BALANCE.equalsIgnoreCase(l.channel()))
                .toList();
        if (!channelLegs.isEmpty()) {
            RefundLeg only = channelLegs.size() == 1 ? channelLegs.get(0) : null;
            if (only == null || !only.channel().equalsIgnoreCase(channel)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "组合单退款需单一渠道腿与订单渠道一致，实为 " + channelLegs.size()
                                + " 条渠道腿（本仓不支持多渠道并存的退款拆分）");
            }
            if (balanceLeg > 0) {
                // 余额腿在本事务内就地退回钱包；键带渠道段，重试时靠它防重复冲抵。
                completeLocalRefund(locked, balanceLeg, reason, idemKey + ":" + PayChannels.BALANCE,
                        PayChannels.BALANCE);
            }
        }
        int channelAmt = channelLegs.isEmpty() ? refundCents : channelLegs.get(0).amountCents();
        if (PayChannels.WECHAT.equalsIgnoreCase(channel) && weChatPayProperties.isConfigured()) {
            ensurePayTradeNo(locked);
            if (locked.getPayTradeNo() == null || locked.getPayTradeNo().isBlank()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "缺少微信支付交易号，无法原路退款");
            }
            int totalCents = resolveOriginalChargeTotalCents(locked, channelAmt, PayChannels.WECHAT);
            return new OrderRefundPrep(orderId, locked.getUserId(), refundCents, channelAmt, reason, idemKey,
                    PayChannels.WECHAT, locked.getPayTradeNo(), totalCents, false, true)
                    .withRefundContext(refundContext);
        }
        if (PayChannels.ALIPAY.equalsIgnoreCase(channel) && alipayPayClient.isConfigured()) {
            ensurePayTradeNo(locked);
            if (locked.getPayTradeNo() == null || locked.getPayTradeNo().isBlank()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "缺少支付宝交易号，无法原路退款");
            }
            return new OrderRefundPrep(orderId, locked.getUserId(), refundCents, channelAmt, reason, idemKey,
                    PayChannels.ALIPAY, locked.getPayTradeNo(), 0, false, true)
                    .withRefundContext(refundContext);
        }
        if (channelLegs.isEmpty()) {
            // 没有渠道腿（纯余额单）：完全走既有本地支路，**幂等键形状一字不改**——
            // 给它加渠道段会让按原键做的重放短路/对账找不到那笔退款。
            completeLocalRefund(locked, refundCents, reason, idemKey, channel);
            alertIfInvoicedOnFullRefund(locked, refundCents);
            return new OrderRefundPrep(orderId, locked.getUserId(), refundCents, 0, reason, idemKey,
                    channel, locked.getPayTradeNo(), 0, false, false)
                    .withRefundContext(refundContext);
        }
        if (channelAmt > 0) {
            completeLocalRefund(locked, channelAmt, reason, idemKey + ":" + channel, channel);
        }
        alertIfInvoicedOnFullRefund(locked, refundCents);
        return new OrderRefundPrep(orderId, locked.getUserId(), refundCents, channelAmt, reason, idemKey,
                channel, locked.getPayTradeNo(), 0, false, false)
                .withRefundContext(refundContext);
    }

    @Transactional
    public boolean finalizeLiveOrderRefund(OrderRefundPrep prep) {
        return finalizeLiveOrderRefund(prep, null);
    }

    /** 渠道退款状态是否「已受理但结果异常」——钱没退到用户手上，不得记作已退（R20-1）。 */
    static boolean isAbnormalRefundStatus(String channelRefundStatus) {
        return channelRefundStatus != null && "ABNORMAL".equalsIgnoreCase(channelRefundStatus.trim());
    }

    /**
     * 落地一笔已提交渠道的退款。
     *
     * @return true=已记账（含幂等命中）；false=渠道 ABNORMAL <b>未记账</b>，只落 REFUND_FAILED 痕迹，
     *         调用方必须中止后续本地推进（订单状态/积分回扣/分账冲减）。
     *
     * <p>R20-1（2026-11-12）：此前无论渠道返回什么状态都记 REFUND COMPLETED 并累加
     * {@code refundedCents}——微信返回 {@code ABNORMAL}（退款异常，钱退回失败）时，
     * 账上是「已退」，用户手里没收到，而 {@code WeChatRefundReconciler} 只扫 {@code refund:PROCESSING}
     * 也没人兜底。现在仅 SUCCESS 入账；PROCESSING 只落 REFUND_PROCESSING，待查单确认后再推进本地，
     * ABNORMAL 落 REFUND_FAILED 进人工队列。</p>
     */
    @Transactional
    public boolean finalizeLiveOrderRefund(OrderRefundPrep prep, String channelRefundStatus) {
        CabinetOrder locked = cabinetOrderRepository.findByIdForUpdate(prep.orderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        var existing = paymentOperationRepository.findByIdempotencyKey(prep.idemKey());
        if (existing.isPresent() && STATUS_COMPLETED.equals(existing.get().getStatus())) {
            // WA-063：与终结器同源键（refundNotificationKey），见 refundOrder 同步路径注释
            notifyOrderRefundFinalized(locked, prep.refundCents(), refundNotificationKey(prep));
            return true;
        }
        if (existing.isPresent() && !STATUS_COMPLETED.equals(existing.get().getStatus())
                && !"REFUND_PROCESSING".equals(existing.get().getStatus())
                && !"REFUND_FAILED".equals(existing.get().getStatus())) {
            // 基键行是其它未终态（历史脏状态）：recordOperation 会按幂等键查重返回、行不推进，
            // 落到下方累加段即每次重试重复累加 refundedCents。fail-closed 交人工核对。
            log.error("refund base row in unexpected status order={} status={} idemKey={}",
                    prep.orderId(), existing.get().getStatus(), prep.idemKey());
            return false;
        }
        if (existing.isPresent() && "REFUND_PROCESSING".equals(existing.get().getStatus())) {
            PaymentOperation pending = existing.get();
            String nextReason = reasonOrDefault(prep.reason()) + " [refund:" + channelRefundStatus + "]";
            if (isAbnormalRefundStatus(channelRefundStatus)) {
                int changed = paymentOperationRepository.finishProcessingRefund(
                        pending.getOperationId(), pending.getReason(), nextReason, "REFUND_FAILED");
                if (changed > 0) {
                    // N-003：仅在实际写入 REFUND_FAILED 的这一拍挂账一次（条件 UPDATE 得手 ⇒ 不重复报）
                    RefundFailedManualReport.report(opsExceptionService, pending, channelRefundStatus,
                            "渠道退款返回 " + channelRefundStatus + "，本地未记已退");
                }
                return false;
            }
            if ("PROCESSING".equalsIgnoreCase(channelRefundStatus)) {
                paymentOperationRepository.touchProcessingRefund(
                        pending.getOperationId(), pending.getReason(), TextTruncate.safeTruncate(nextReason, 128));
                return false;
            }
            if (!"SUCCESS".equalsIgnoreCase(channelRefundStatus)) {
                return false;
            }
            int changed = paymentOperationRepository.finishProcessingRefund(
                    pending.getOperationId(), pending.getReason(), nextReason, STATUS_COMPLETED);
            if (changed == 0) {
                return isCompleted(prep.idemKey());
            }
        }
        if (existing.isPresent() && "REFUND_FAILED".equals(existing.get().getStatus())) {
            // 历史基键行已是 REFUND_FAILED（PROCESSING→ABNORMAL 落的基键行，或痕迹耗尽置失败）：
            // 此前只处理 COMPLETED/REFUND_PROCESSING，FAILED 行落到下方 SUCCESS 记账段后
            // recordOperation 按幂等键查重直接返回、行永不转 COMPLETED，而 refundedCents
            // 每次重试都再累加一遍。重试结果必须先 CAS 推进这行本身：
            // ABNORMAL 保持 FAILED（已挂过人工账，不重复报）；PROCESSING/未识别转回
            // REFUND_PROCESSING 交查单收口；SUCCESS 转 COMPLETED 后才落到下方累加（只此一次，
            // 下次重试命中上方 COMPLETED 早退）。
            PaymentOperation failed = existing.get();
            if (failed.getAmountCents() != prep.channelRefundCents()) {
                log.error("refund failed base row amount mismatch order={} rowCents={} prepCents={}",
                        prep.orderId(), failed.getAmountCents(), prep.channelRefundCents());
                return false;
            }
            String nextReason = TextTruncate.safeTruncate(
                    reasonOrDefault(prep.reason()) + " [refund:" + channelRefundStatus + "]", 128);
            if (isAbnormalRefundStatus(channelRefundStatus)) {
                return false;
            }
            if (!"SUCCESS".equalsIgnoreCase(channelRefundStatus)) {
                int changed = paymentOperationRepository.transitionRefundStatus(
                        failed.getOperationId(), "REFUND_FAILED", failed.getReason(), nextReason,
                        "REFUND_PROCESSING");
                if (changed > 0 && !"PROCESSING".equalsIgnoreCase(channelRefundStatus)) {
                    alertRefundUncertain(locked, prep,
                            channelRefundStatus == null ? "" : channelRefundStatus.trim());
                }
                return false;
            }
            int changed = paymentOperationRepository.transitionRefundStatus(
                    failed.getOperationId(), "REFUND_FAILED", failed.getReason(), nextReason,
                    STATUS_COMPLETED);
            if (changed == 0) {
                return isCompleted(prep.idemKey());
            }
        }
        if (isAbnormalRefundStatus(channelRefundStatus)) {
            recordRefundFailed(locked, prep);
            return false;
        }
        if ("PROCESSING".equalsIgnoreCase(channelRefundStatus)) {
            recordProcessingRefund(locked, prep);
            return false;
        }
        // 🔴 P1-1（2026-12-05）：**白名单语义** —— 只有 SUCCESS 才记账。
        //
        // 原实现只把 ABNORMAL / PROCESSING 排除，其余全部落到下面的 recordOperation(REFUND, COMPLETED)
        // + 累加 refundedCents + 发成功通知 + 清查单痕迹。而 weChatRefundStatus 对「响应体缺 status」
        // 返回 "UNKNOWN"（网关替换/截断响应、或渠道返回未识别值时都会出现）⇒ **钱可能没退，账已退**，
        // 且痕迹被 FINALIZED、后续巡检捞不到。
        //
        // 修法：UNKNOWN / 任何未识别值一律按「未确认」处理 —— 留 REFUND_PROCESSING 痕迹
        // （标签写明真实渠道值，便于运营区分「微信说在处理」和「我们不知道」）+ 运营告警 +
        // 交给 RefundRetryScheduler / WeChatRefundReconciler 查单收口，绝不在此记已退。
        String normalizedStatus = channelRefundStatus == null ? "" : channelRefundStatus.trim();
        if (!"SUCCESS".equalsIgnoreCase(normalizedStatus)) {
            recordProcessingRefund(locked, prep,
                    normalizedStatus.isEmpty() ? "UNKNOWN" : normalizedStatus);
            alertRefundUncertain(locked, prep, normalizedStatus);
            return false;
        }
        String outRefundNo = resolveOutRefundNo(prep.idemKey());
        String reason = channelRefundStatus != null && !channelRefundStatus.isBlank()
                ? prep.reason() + " [refund:" + channelRefundStatus + "]"
                : prep.reason();
        recordOperation(locked, REFUND, prep.channelRefundCents(), prep.channel(), prep.idemKey(),
                outRefundNo, reason, RefundResumeService.orderContextJson(prep.refundContext()));
        locked.setRefundedAt(Instant.now());
        locked.setRefundedCents(Math.max(0, locked.getRefundedCents()) + prep.channelRefundCents());
        cabinetOrderRepository.updateById(locked);
        // B3：逐笔流水（refundNo 唯一索引幂等——渠道重试复用 deterministicRefundNo 不双记）
        if (prep.channelRefundCents() > 0 && refundFlowService != null) {
            refundFlowService.record(locked, prep.channelRefundCents(), RefundFlowService.METHOD_CHANNEL_REFUND,
                    outRefundNo, locked.getRefundedAt(), reason);
        }
        alertIfInvoicedOnFullRefund(locked, prep.refundCents());
        log.info("live channel order refund finalized order={} channel={} amount={} total={} refundStatus={}",
                prep.orderId(), prep.channel(), prep.channelRefundCents(), prep.refundCents(), channelRefundStatus);
        // WA-063：与终结器同源键（refundNotificationKey），见 refundOrder 同步路径注释
        notifyOrderRefundFinalized(locked, prep.refundCents(), refundNotificationKey(prep));
        return true;
    }

    /**
     * WA-063：退款<b>通知</b>幂等键——必须与终结器 {@code SettlementPartialRefundService}
     * 完全同源，全支付层（同步 refundOrder / finalizeLiveOrderRefund 幂等重放 / finalize 成功三处）共用：
     * <ul>
     *   <li>有上下文：直接复用 {@code context.resumeToken()}。PARTIAL 的 resumeToken 由
     *       {@link RefundResumeService#partialToken(String, java.util.List, String)} 生成，
     *       带 {@code :C:<clientRefundId>} per-op 段，与终结器 {@code partialNotificationKey}
     *       是同一表达式；FULL 保持 {@code FULL:orderId}。</li>
     *   <li>无上下文（历史/纯余额路径）：保持 {@code idemKey}，幂等键形状一字不改。</li>
     * </ul>
     * 演进史：旧实现 PARTIAL 用 {@code resumeToken}（不带金额）而终结器用「行集指纹+本次退款金额」，
     * 两把键并存 ⇒ 同一笔退款站内信 insertIgnore 不收敛、可能双发。2026-11-30 clientRefundId
     * 改造后两侧统一到 per-op 键（{@code :C:<cid>}），比按金额区分更彻底；随之不再需要
     * 旧的「行集指纹+金额」通知键，故 {@code RefundResumeService.partialNotificationToken} 已删除。
     */
    static String refundNotificationKey(OrderRefundPrep prep) {
        RefundResumeService.OrderRefundContext context = prep.refundContext();
        if (context == null) {
            // 无上下文（历史/纯余额路径）：保持原 idemKey 形态，幂等键一字不改
            return prep.idemKey();
        }
        // 有上下文：PARTIAL 的 resumeToken 已含 :C:<clientRefundId>（per-op），FULL 为 FULL:orderId，
        // 与终结器 partialNotificationKey 是同一表达式，直接复用即同源（不再需要按 kind 分叉）
        return context.resumeToken();
    }

    private void notifyOrderRefundFinalized(CabinetOrder order, int refundCents, String notificationKey) {
        if (notificationService == null || order.getUserId() == null || refundCents <= 0
                || notificationKey == null || notificationKey.isBlank()) {
            return;
        }
        notificationService.notifyRefundAfterCommit(order.getUserId(), order.getOrderId(), refundCents,
                true, notificationKey);
    }

    private void recordProcessingRefund(CabinetOrder order, OrderRefundPrep prep) {
        recordProcessingRefund(order, prep, "PROCESSING");
    }

    /**
     * 落一笔「未确认」的退款痕迹（REFUND_PROCESSING），痕迹标签随渠道返回值区分。
     *
     * <p>P1-1（2026-12-05）：标签从固定 {@code PROCESSING} 改成参数，因为现在有两种
     * 「没结论」：渠道明确回 {@code PROCESSING}（微信已受理、在退），和
     * {@code UNKNOWN}（2xx 但响应体缺 {@code status}，被网关替换/截断，或返回未识别值）。
     * 两者都要留在 PROCESSING 交对账收口，但**必须能区分** —— 否则运营看到
     * {@code [refund:PROCESSING]} 会以为是"微信正常处理中"，而实际上我们根本不知道退没退。
     */
    private void recordProcessingRefund(CabinetOrder order, OrderRefundPrep prep, String statusLabel) {
        // CONCURRENCY: 调用方 finalizeLiveOrderRefund 已持订单行锁；本方法仅补 PROCESSING 痕迹（按稳定 idemKey 查重），不改订单状态。
        String key = prep.idemKey();
        String reason = reasonOrDefault(prep.reason()) + " [refund:" + statusLabel + "]";
        paymentOperationRepository.findByIdempotencyKey(key).ifPresentOrElse(existing -> {
            if ("REFUND_PROCESSING".equals(existing.getStatus())) {
                paymentOperationRepository.touchProcessingRefund(existing.getOperationId(),
                        existing.getReason(), TextTruncate.safeTruncate(reason, 128));
            }
        }, () -> {
            PaymentOperation op = new PaymentOperation();
            op.setOperationId(resolveOperationId(REFUND, prep.channel()));
            op.setOrderId(order.getOrderId());
            op.setUserId(order.getUserId());
            op.setOperationType(REFUND);
            op.setAmountCents(prep.channelRefundCents());
            op.setChannel(prep.channel());
            op.setStatus("REFUND_PROCESSING");
            op.setIdempotencyKey(key);
            op.setGatewayTradeNo(resolveOutRefundNo(prep.idemKey()));
            op.setReason(TextTruncate.safeTruncate(reason, 128));
            op.setRefundContextJson(RefundResumeService.orderContextJson(prep.refundContext()));
            paymentOperationRepository.save(op);
        });
    }

    @Transactional
    public boolean confirmProcessingOrderRefund(PaymentOperation pending) {
        // CONCURRENCY: finishProcessingRefund 条件 CAS 抢先认领，随后订单 FOR UPDATE 串行化本地收口。
        String nextReason = pending.getReason().replace("[refund:PROCESSING]", "[refund:SUCCESS]");
        if (paymentOperationRepository.finishProcessingRefund(
                pending.getOperationId(), pending.getReason(), nextReason, STATUS_COMPLETED) == 0) {
            return false;
        }
        CabinetOrder order = cabinetOrderRepository.findByIdForUpdate(pending.getOrderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        int channelCents = Math.max(0, pending.getAmountCents());
        int balanceCents = paymentOperationRepository.findByIdempotencyKey(
                        pending.getIdempotencyKey() + ":" + PayChannels.BALANCE)
                .map(PaymentOperation::getAmountCents).orElse(0);
        order.setRefundedAt(Instant.now());
        order.setRefundedCents(Math.max(0, order.getRefundedCents()) + channelCents);
        cabinetOrderRepository.updateById(order);
        if (refundFlowService != null) {
            refundFlowService.record(order, channelCents, RefundFlowService.METHOD_CHANNEL_REFUND,
                    pending.getGatewayTradeNo(), order.getRefundedAt(), nextReason);
        }
        alertIfInvoicedOnFullRefund(order, channelCents + Math.max(0, balanceCents));
        clawbackPointsQuietly(pending.getUserId(), channelCents + Math.max(0, balanceCents),
                pending.getOrderId(), pending.getIdempotencyKey());
        finalizeRefundInitiated(pending.getIdempotencyKey());
        resumeCompletedOrderRefund(pending.getIdempotencyKey());
        String notificationKey = RefundResumeService.parseOrderContext(pending.getRefundContextJson())
                .map(RefundResumeService.OrderRefundContext::resumeToken)
                .orElse(pending.getIdempotencyKey());
        notifyOrderRefundFinalized(order, channelCents + Math.max(0, balanceCents), notificationKey);
        return true;
    }

    /** 支付流水已完成后补跑调用方下游；无上下文的存量行保持原行为。 */
    public void resumeCompletedOrderRefund(String refundIdemKey) {
        if (refundResumeService == null || refundIdemKey == null || refundIdemKey.isBlank()) {
            return;
        }
        paymentOperationRepository.findByIdempotencyKey(refundIdemKey)
                .filter(op -> STATUS_COMPLETED.equals(op.getStatus()))
                .ifPresent(refundResumeService::resumeOrderRefund);
    }

    public void markRefundContextDone(String orderId, String resumeToken) {
        if (refundResumeService != null) {
            refundResumeService.markOrderContextDone(orderId, resumeToken);
        }
    }

    /**
     * R20-1：渠道 ABNORMAL 的退款流水只记 REFUND_FAILED（不得 COMPLETED），
     * 且不改订单 {@code refundedCents}/状态——否则「账上已退、用户没收到」。
     * 幂等键带 {@code :ABNORMAL} 段，避免与正式退款流水争同一键（那样重试会被 isCompleted 短路）。
     */
    private void recordRefundFailed(CabinetOrder order, OrderRefundPrep prep) {
        // CONCURRENCY: 调用方 finalizeLiveOrderRefund 已持订单行锁，ABNORMAL 痕迹按稳定 idemKey 查重。
        String key = prep.idemKey() + ":ABNORMAL";
        if (paymentOperationRepository.findByIdempotencyKey(key).isEmpty()) {
            PaymentOperation op = new PaymentOperation();
            op.setOperationId(resolveOperationId(REFUND, prep.channel()));
            op.setOrderId(order.getOrderId());
            op.setUserId(order.getUserId());
            op.setOperationType(REFUND);
            op.setAmountCents(prep.channelRefundCents());
            op.setChannel(prep.channel());
            op.setStatus("REFUND_FAILED");
            op.setIdempotencyKey(key);
            op.setGatewayTradeNo(resolveOutRefundNo(prep.idemKey()));
            op.setReason(TextTruncate.safeTruncate(
                    "渠道退款异常 ABNORMAL，需人工核对：" + reasonOrDefault(prep.reason()), 128));
            paymentOperationRepository.save(op);
            // N-003：新建 REFUND_FAILED 痕迹才挂账（幂等键已存在时是重复调用，不再报）
            RefundFailedManualReport.report(opsExceptionService, op, "ABNORMAL",
                    "渠道退款返回 ABNORMAL，本地未记已退");
        }
        log.error("channel refund ABNORMAL, refund NOT recorded order={} channel={} amount={}",
                prep.orderId(), prep.channel(), prep.channelRefundCents());
        try {
            opsAlertDispatcher.sendAfterCommit("WECHAT_REFUND_ABNORMAL_PENDING",
                    "渠道退款异常待人工（订单未记已退）",
                    "orderId=" + order.getOrderId() + " channel=" + prep.channel()
                            + " amount=" + prep.channelRefundCents() + " 分；渠道侧状态 ABNORMAL，"
                            + "本地未记退款、未回扣积分、未冲减分账，请人工核对后再处置");
        } catch (Exception e) {
            log.warn("ops alert failed refund abnormal order={}", order.getOrderId(), e);
        }
    }

    /**
     * P1-1：渠道退款状态**未确认**（UNKNOWN 或任何未识别值）时的运营告警。
     *
     * <p>与 {@code alertRefundAbnormal} 的区别：ABNORMAL 是「渠道明确说退失败」，
     * 运营可以直接改走别的路径；UNKNOWN 是「**我们不知道**退没退」——
     * 此时**绝不能**让运营重复发起退款（可能退两笔），必须等对账查单收口。
     * 所以告警文案要明确写「勿重复发起」。
     */
    private void alertRefundUncertain(CabinetOrder order, OrderRefundPrep prep, String rawStatus) {
        log.error("channel refund status uncertain, refund NOT recorded order={} channel={} amount={} status={}",
                prep.orderId(), prep.channel(), prep.channelRefundCents(), rawStatus);
        if (opsAlertDispatcher == null) {
            // 单测/裁剪装配下告警器可能为空；不能因此让退款路径 NPE（日志已记录）
            return;
        }
        try {
            opsAlertDispatcher.sendAfterCommit("CHANNEL_REFUND_STATUS_UNCERTAIN",
                    "渠道退款状态未确认（未记已退，勿重复发起）",
                    "orderId=" + order.getOrderId() + " channel=" + prep.channel()
                            + " amount=" + prep.channelRefundCents() + " 分；渠道返回状态="
                            + (rawStatus == null || rawStatus.isBlank() ? "(空/缺字段)" : rawStatus)
                            + "。本地已留 REFUND_PROCESSING 痕迹、未记已退、未回扣积分、未冲减分账；"
                            + "请等退款对账查单收口，**期间勿重复发起退款**（可能退两笔）");
        } catch (Exception e) {
            log.warn("ops alert failed refund uncertain order={}", order.getOrderId(), e);
        }
    }

    /**
     * H42(a): 解析微信 createRefund 响应状态（PROCESSING/SUCCESS/ABNORMAL）。
     * ABNORMAL 时记 error 并发运营告警；状态随退款流水落库（reason 标记），
     * PROCESSING 单由每日对账的 {@code WeChatRefundReconciler} 调 queryRefund 推进。
     * 注：微信退款结果回调 Controller 暂不新增（无回调地址配置入口），以查单推进兜底。
     */
    static String weChatRefundStatus(com.fasterxml.jackson.databind.JsonNode response) {
        if (response == null) {
            return "UNKNOWN";
        }
        String status = response.path("status").asText("");
        return status.isBlank() ? "UNKNOWN" : status;
    }

    /**
     * H42(b): 微信查单笔退款由对账调度（WeChatRefundReconciler）直接调
     * {@code WeChatPayV3Client#queryRefund(outTradeNo, outRefundNo)} 推进。
     */

    /** M22(b): 订单已开票且本次退款将覆盖全部实付时，发运营告警「需人工红冲」。 */
    private void alertIfInvoicedOnFullRefund(CabinetOrder order, int refundCents) {
        try {
            if (invoiceRequestMapper == null || opsAlertDispatcher == null) {
                return;
            }
            int refundedAfter = Math.max(0, order.getRefundedCents());
            int chargedTotal = paymentOperationRepository.selectList(
                            Wrappers.<PaymentOperation>lambdaQuery()
                                    .eq(PaymentOperation::getOrderId, order.getOrderId())
                                    .eq(PaymentOperation::getStatus, STATUS_COMPLETED)
                                    .in(PaymentOperation::getOperationType, CHARGE, ADJUST_CHARGE))
                    .stream().mapToInt(PaymentOperation::getAmountCents).sum();
            if (chargedTotal <= 0) {
                chargedTotal = order.getTotalAmountCents();
            }
            if (refundedAfter < chargedTotal) {
                return;
            }
            if (invoiceRequestMapper.findActiveByOrderIdForUpdate(order.getOrderId()).isPresent()) {
                opsAlertDispatcher.sendAfterCommit("INVOICE_FULL_REFUND_RED_INVERSE", "已开票订单全额退款，需人工红冲",
                        "orderId=" + order.getOrderId() + " 已开票且退款覆盖全部实付，请人工红冲发票");
                log.error("invoiced order fully refunded, manual red-inverse required orderId={}", order.getOrderId());
            }
        } catch (Exception e) {
            log.warn("invoice full-refund alert failed order={}", order.getOrderId(), e);
        }
    }

    @Transactional
    public AdjustChargePrep prepareAdjustCharge(String orderId, int deltaCents) {
        CabinetOrder locked = cabinetOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        String idemKey = "ADJUST_CHARGE:" + locked.getOrderId() + ":" + deltaCents;
        if (isCompleted(idemKey)) {
            return new AdjustChargePrep(orderId, locked.getUserId(), deltaCents, idemKey,
                    locked.getPayChannel(), true, false);
        }
        // A1 残留1（2027-01-02 复审）：争议差额扣款同样**扣款前**拦截未物化基数
        // （旧实现全程无 guard：未物化基数单改单加价，先扣 ADJUST_CHARGE 再收不了口，
        // A1 原形态换入口重演）。delta<0 是退款，不拦。
        if (deltaCents > 0) {
            guardUnmaterializedBaseBeforeCharge(locked);
        }
        String channel = locked.getPayChannel() != null ? locked.getPayChannel() : PayChannels.BALANCE;
        boolean preferLive = !checkoutProperties.balanceOnly()
                && (PayChannels.WECHAT.equalsIgnoreCase(channel) || PayChannels.ALIPAY.equalsIgnoreCase(channel));
        if (preferLive) {
            // M27: 渠道扣款前先以独立事务落 ADJUST INITIATED（稳定渠道单号=orderId+"-ADJ"），
            // 超时/未知异常后的重试先查单确认而不是再次 HTTP
            self.recordAdjustInitiated(locked, deltaCents);
            return new AdjustChargePrep(orderId, locked.getUserId(), deltaCents, idemKey, channel, false, true);
        }
        balanceLedgerService.change(locked.getUserId(), -deltaCents, ADJUST_CHARGE,
                locked.getOrderId(), idemKey, "dispute adjust charge");
        return new AdjustChargePrep(orderId, locked.getUserId(), deltaCents, idemKey, channel, false, false);
    }

    static String adjustInitiatedIdempotencyKey(String orderId, int deltaCents) {
        return "ADJUST_CHARGE:INITIATED:" + orderId + ":" + deltaCents;
    }

    /** M27: 独立事务落「ADJUST 已发起」痕迹（立即提交，渠道已扣而落库失败时可供查单确认）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAdjustInitiated(CabinetOrder order, int deltaCents) {
        String initiatedKey = adjustInitiatedIdempotencyKey(order.getOrderId(), deltaCents);
        if (paymentOperationRepository.findByIdempotencyKey(initiatedKey).isPresent()) {
            return;
        }
        PaymentOperation op = new PaymentOperation();
        op.setOperationId(BizIds.nextNumeric());
        op.setOrderId(order.getOrderId());
        op.setOperationType(ADJUST_CHARGE);
        op.setAmountCents(deltaCents);
        op.setChannel(order.getPayChannel() != null ? order.getPayChannel() : PayChannels.WECHAT);
        op.setStatus("INITIATED");
        op.setIdempotencyKey(initiatedKey);
        op.setGatewayTradeNo(order.getOrderId() + "-ADJ");
        op.setReason("争议差额渠道扣款已发起（INITIATED）");
        paymentOperationRepository.save(op);
    }

    /** M27: 渠道结果落库后把 INITIATED 标记 FINALIZED（审计用，不参与净额计算）。 */
    private void markAdjustInitiatedFinalized(String orderId, int deltaCents) {
        paymentOperationRepository.findByIdempotencyKey(adjustInitiatedIdempotencyKey(orderId, deltaCents))
                .filter(op -> "INITIATED".equals(op.getStatus()))
                .ifPresent(op -> {
                    op.setStatus("FINALIZED");
                    paymentOperationRepository.updateById(op);
                });
    }

    @Transactional
    public void finalizeAdjustCharge(AdjustChargePrep prep, PayScoreService.ChargeResult charge) {
        CabinetOrder locked = cabinetOrderRepository.findByIdForUpdate(prep.orderId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        if (isCompleted(prep.idemKey())) {
            markAdjustInitiatedFinalized(prep.orderId(), prep.deltaCents());
            return;
        }
        if (charge != null && !PayChannels.BALANCE.equals(charge.channel())) {
            recordOperation(locked, ADJUST_CHARGE, prep.deltaCents(), charge.channel(), prep.idemKey(),
                    charge.tradeNo(), "dispute adjust charge");
            markAdjustInitiatedFinalized(prep.orderId(), prep.deltaCents());
            log.info("order adjust charge channel={} order={} delta={}",
                    charge.channel(), prep.orderId(), prep.deltaCents());
            return;
        }
        balanceLedgerService.change(locked.getUserId(), -prep.deltaCents(), ADJUST_CHARGE,
                locked.getOrderId(), prep.idemKey(), "dispute adjust charge");
        markAdjustInitiatedFinalized(prep.orderId(), prep.deltaCents());
    }

    private void completeLocalRefund(CabinetOrder order, int amountCents, String reason,
                                     String idemKey, String channel) {
        // MA-161 A2：拆腿后每条腿的幂等键带腿段（:渠道 / :BALANCE），而 prepareOrderRefund 的
        // isCompleted(baseKey) 只看基键 ⇒ 渠道腿失败后的重试会**再进一次本方法**。账本按同一键写
        // 流水且幂等，但下面 refundedCents 的累加不幂等——重试会把「已退金额」越加越大，而痕迹行
        // 合计不变（四层对账当场穿孔）。已入账（COMPLETED）即整腿跳过。
        // 历史 REFUND_FAILED 行同键存在时不能整腿跳过假装已退（钱包没到账、调用方却推进订单）：
        // 继续走账本入账，账本把 FAILED 行 CAS 转 COMPLETED 后才累加（只此一次）。
        // 其它未终态（PROCESSING 等）结果未确认，fail-closed 抛冲突，绝不假成功。
        var existingLeg = paymentOperationRepository.findByIdempotencyKey(idemKey);
        if (existingLeg.isPresent()) {
            PaymentOperation leg = existingLeg.get();
            if (STATUS_COMPLETED.equals(leg.getStatus())) {
                return;
            }
            if (!"REFUND_FAILED".equals(leg.getStatus()) && !"FAILED".equals(leg.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "退款流水状态未确认（" + leg.getStatus() + "），请勿重复发起，等对账收口");
            }
            if (!REFUND.equals(leg.getOperationType()) || leg.getAmountCents() != amountCents) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "退款幂等键已存在但金额/类型不一致，拒绝按异参重放");
            }
        }
        if (PayChannels.WECHAT.equalsIgnoreCase(channel)) {
            if (!securityProperties.mockEnabled()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, ApiMessages.WECHAT_PAY_NOT_CONFIGURED);
            }
            balanceLedgerService.change(order.getUserId(), amountCents, REFUND,
                    order.getOrderId(), idemKey, reasonOrDefault(reason) + LITERAL);
            recordOperation(order, REFUND, amountCents, PayChannels.WECHAT, idemKey, null,
                    reasonOrDefault(reason) + LITERAL);
            log.info("wechat mock order refund order={} amount={} credited to wallet", order.getOrderId(), amountCents);
        } else if (PayChannels.ALIPAY.equalsIgnoreCase(channel)) {
            if (!securityProperties.mockEnabled()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, ApiMessages.ALIPAY_PAY_NOT_CONFIGURED);
            }
            balanceLedgerService.change(order.getUserId(), amountCents, REFUND,
                    order.getOrderId(), idemKey, reasonOrDefault(reason) + LITERAL);
            recordOperation(order, REFUND, amountCents, PayChannels.ALIPAY, idemKey, null,
                    reasonOrDefault(reason) + LITERAL);
            log.info("alipay mock order refund order={} amount={} credited to wallet", order.getOrderId(), amountCents);
        } else {
            balanceLedgerService.change(order.getUserId(), amountCents, REFUND,
                    order.getOrderId(), idemKey, reason);
        }
        if (existingLeg.isPresent() && !isCompleted(idemKey)) {
            // 历史 FAILED 行未被账本推进 COMPLETED（CAS 未命中等）：不得累加 refundedCents
            // 假装已退，抛错回滚本事务，钱包入账与订单累加同进同退。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "本地退款流水未完成落账，请稍后重试");
        }
        order.setRefundedAt(Instant.now());
        order.setRefundedCents(Math.max(0, order.getRefundedCents()) + amountCents);
        cabinetOrderRepository.updateById(order);
        // B3：本地退款（mock 渠道回钱包 / BALANCE）逐笔流水；无渠道单号 ⇒ 24h 宽松防重
        if (refundFlowService != null) {
            refundFlowService.record(order, amountCents, RefundFlowService.METHOD_BALANCE,
                    null, order.getRefundedAt(), reasonOrDefault(reason));
        }
    }

    /**
     * B1/G1（2026-10-15）：从 REFUND_INITIATED 痕迹行闭环一笔退款（RefundRetryScheduler 调用）。
     * 先查单（微信）确认结果——渠道可能已退成功只是本地未达；确认无结果才重发（同 out_refund_no 幂等）。
     * @return true=已闭环（finalize 完成）；false=仍无终态（留待下轮）
     */
    /**
     * BR4：把 REFUND_INITIATED 置 FAILED 前**先查渠道**，避免「渠道已退款成功、本地未收口」
     * 被误判成失败转人工。查不到（渠道瞬断/未配置）返回 UNKNOWN，调用方必须跳过置失败。
     */
    public String queryInitiatedRefundStatus(PaymentOperation trace) {
        String idem = trace.getIdempotencyKey() != null
                && trace.getIdempotencyKey().startsWith("REFUND:INIT:")
                ? trace.getIdempotencyKey().substring("REFUND:INIT:".length()) : null;
        if (idem != null && isCompleted(idem)) {
            return "SUCCESS";
        }
        if (!PayChannels.WECHAT.equalsIgnoreCase(trace.getChannel()) || idem == null) {
            return "N/A";
        }
        try {
            com.fasterxml.jackson.databind.JsonNode resp = weChatPayClient.v3()
                    .queryRefund(trace.getOrderId(), refundNoOfTrace(trace, idem));
            String status = resp == null ? "" : resp.path("status").asText("");
            return status.isBlank() ? "UNKNOWN" : status;
        } catch (Exception e) {
            log.warn("refund pre-fail query failed order={}: {}", trace.getOrderId(), e.getMessage());
            return "UNKNOWN";
        }
    }

    public boolean retryFromInitiatedTrace(PaymentOperation trace) {
        String refundIdemKey = trace.getIdempotencyKey() != null
                && trace.getIdempotencyKey().startsWith("REFUND:INIT:")
                ? trace.getIdempotencyKey().substring("REFUND:INIT:".length()) : null;
        if (refundIdemKey == null || isCompleted(refundIdemKey)) {
            // COMPLETED 流水已在（并发闭环/旧数据残留痕迹）→ 先补本地下游，再清痕迹
            resumeCompletedOrderRefund(refundIdemKey == null ? "" : refundIdemKey);
            finalizeRefundInitiated(refundIdemKey == null ? "" : refundIdemKey);
            return true;
        }
        // 对齐 refundOrder 范式（无外层长事务包裹渠道，分布式锁防并发）：
        // 锁被占 = 主链/上一轮正在处理同一订单 ⇒ 本轮跳过，痕迹留给下轮。
        if (!distributedLockService.tryLock(orderPaymentLockKey(trace.getOrderId()), 60, 5)) {
            return false;
        }
        try {
            CabinetOrder order = cabinetOrderRepository.selectById(trace.getOrderId());
            if (order == null) {
                return false;
            }
            return retryFromInitiatedTraceUnderLock(trace, refundIdemKey, order);
        } finally {
            distributedLockService.unlock(orderPaymentLockKey(trace.getOrderId()));
        }
    }

    private boolean retryFromInitiatedTraceUnderLock(PaymentOperation trace, String refundIdemKey, CabinetOrder locked) {
        // 锁内复查：首次检查在锁外，主链可能在窗口内已完成同一笔退款
        if (isCompleted(refundIdemKey)) {
            resumeCompletedOrderRefund(refundIdemKey);
            finalizeRefundInitiated(refundIdemKey);
            return true;
        }
        int refundCents = Math.max(0, trace.getAmountCents());
        // 痕迹行记的就是**渠道腿**金额（recordRefundInitiated 用 channelRefundCents），
        // 所以重发时两额相等；余额腿早已在 prepare 事务内落账，不在此路径。
        OrderRefundPrep prep = new OrderRefundPrep(
                trace.getOrderId(), locked.getUserId() == null ? 0 : locked.getUserId(),
                refundCents, refundCents, "渠道退款重试闭环（原提交结果未达）", refundIdemKey,
                trace.getChannel(), locked.getPayTradeNo(),
                PayChannels.WECHAT.equalsIgnoreCase(trace.getChannel())
                        ? resolveOriginalChargeTotalCents(locked, refundCents, trace.getChannel()) : 0,
                false, true);
        prep = RefundResumeService.parseOrderContext(trace.getRefundContextJson())
                .map(prep::withRefundContext).orElse(prep);
        String outRefundNo = refundNoOfTrace(trace, refundIdemKey);
        if (PayChannels.WECHAT.equalsIgnoreCase(trace.getChannel())) {
            com.fasterxml.jackson.databind.JsonNode resp;
            try {
                resp = weChatPayClient.v3().queryRefund(trace.getOrderId(), outRefundNo);
            } catch (Exception e) {
                log.warn("refund retry query failed order={}: {}", trace.getOrderId(), e.getMessage());
                return false;
            }
            String status = resp == null ? "" : resp.path("status").asText("");
            if ("SUCCESS".equalsIgnoreCase(status)) {
                self.finalizeLiveOrderRefund(prep, "SUCCESS");
                self.resumeCompletedOrderRefund(refundIdemKey);
                self.finalizeRefundInitiated(refundIdemKey);
                log.info("refund retry closed via query order={} outRefundNo={}",
                        trace.getOrderId(), outRefundNo);
                return true;
            }
            if ("ABNORMAL".equalsIgnoreCase(status)) {
                // ABNORMAL 需渠道侧人工，不自动重发（双退风险）——交由调度器置 FAILED+告警
                return false;
            }
            // PROCESSING/无结果：重发（同号幂等）；渠道最终一致后由查单或下轮闭环
            String refundStatus = executeLiveChannelRefund(prep, outRefundNo);
            if ("ABNORMAL".equalsIgnoreCase(refundStatus)) {
                return false;
            }
            boolean finalized = self.finalizeLiveOrderRefund(prep, refundStatus);
            if (finalized) {
                self.resumeCompletedOrderRefund(refundIdemKey);
                self.finalizeRefundInitiated(refundIdemKey);
            }
            log.info("refund retry re-submitted order={} status={} finalized={}",
                    trace.getOrderId(), refundStatus, finalized);
            return finalized;
        }
        if (PayChannels.ALIPAY.equalsIgnoreCase(trace.getChannel())) {
            // 支付宝同步接口无中间态：直接按同一 out_request_no 重发（渠道幂等）
            executeLiveChannelRefund(prep, outRefundNo);
            self.finalizeLiveOrderRefund(prep, "SUCCESS");
            self.resumeCompletedOrderRefund(refundIdemKey);
            self.finalizeRefundInitiated(refundIdemKey);
            log.info("refund retry alipay closed order={}", trace.getOrderId());
            return true;
        }
        return false;
    }

    /** 痕迹行耗尽处置：置 REFUND_FAILED + HIGH 告警转人工（不自动冲账，金额方向敏感）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markRefundFailed(PaymentOperation trace, String cause) {
        // F5：条件更新取代「读→判→写」。两个实例可能都读到 REFUND_INITIATED，
        // 无条件写入会让后到者覆盖先到者的终态，并各发一次告警。
        int rows = paymentOperationRepository.failIfInitiated(trace.getOperationId(), Instant.now());
        if (rows <= 0) {
            log.info("refund trace no longer INITIATED, skip fail opId={}", trace.getOperationId());
            return;
        }
        // N-003：置 REFUND_FAILED 成功即挂账（单笔台账），重复调用被上面的条件更新挡在门外、不重复报
        RefundFailedManualReport.report(opsExceptionService, trace, null, cause);
        // §04#3（2026-12-06）：删掉死代码段——原先 findById + setStatus 后无 save，
        // 状态落库全靠上面的 failIfInitiated 条件更新；这段只改了内存对象，却让读者
        // 误以为这里有第二次 CAS 保护。告警文案用入参 trace 即可（字段与库中终态一致）。
        try {
            opsAlertDispatcher.sendAfterCommit("REFUND_RETRY_EXHAUSTED", "渠道退款重试耗尽",
                    "orderId=" + trace.getOrderId() + " amount=" + trace.getAmountCents()
                            + " outRefundNo=" + trace.getGatewayTradeNo() + " " + cause + " 需人工核对");
        } catch (Exception e) {
            log.warn("ops alert failed refund retry exhausted order={}", trace.getOrderId(), e);
        }
    }

    /** @return 渠道退款状态（微信 PROCESSING/SUCCESS/ABNORMAL；支付宝同步退款视为 SUCCESS）。 */
    private String executeLiveChannelRefund(OrderRefundPrep prep) {
        return executeLiveChannelRefund(prep, resolveOutRefundNo(prep.idemKey()));
    }

    private String executeLiveChannelRefund(OrderRefundPrep prep, String outRefundNo) {
        String reason = reasonOrDefault(prep.reason());
        if (PayChannels.WECHAT.equalsIgnoreCase(prep.channel())) {
            com.fasterxml.jackson.databind.JsonNode resp = weChatPayClient.createRefund(
                    prep.orderId(), outRefundNo, prep.channelRefundCents(),
                    prep.originalChargeTotalCents(), reason);
            String status = weChatRefundStatus(resp);
            if ("ABNORMAL".equalsIgnoreCase(status)) {
                log.error("wechat refund abnormal order={} outRefundNo={} resp={}",
                        prep.orderId(), outRefundNo, resp);
                try {
                    opsAlertDispatcher.sendAfterCommit("WECHAT_REFUND_ABNORMAL", "微信退款异常",
                            "orderId=" + prep.orderId() + " outRefundNo=" + outRefundNo + " 需人工介入");
                } catch (Exception e) {
                    log.warn("ops alert failed wechat refund abnormal order={}", prep.orderId(), e);
                }
            }
            log.info("wechat order refund order={} amount={} total={} refundStatus={} (原路退回零钱)",
                    prep.orderId(), prep.channelRefundCents(), prep.originalChargeTotalCents(), status);
            return status;
        }
        if (PayChannels.ALIPAY.equalsIgnoreCase(prep.channel())) {
            alipayPayClient.refund(prep.orderId(), outRefundNo, prep.channelRefundCents(), reason);
            log.info("alipay order refund order={} amount={}", prep.orderId(), prep.channelRefundCents());
            return "SUCCESS";
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "不支持的退款渠道");
    }

    private PayScoreService.ChargeResult executeLiveAdjustCharge(AdjustChargePrep prep) {
        UserInfo user = userInfoRepository.findById(prep.userId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        String channelOutNo = prep.orderId() + "-ADJ";
        // M27: 已发起过的扣款先查单确认结果，确认无结果才允许重发（同 Idempotency-Key=orderId-ADJ）
        PayScoreService.ChargeResult confirmed = confirmAdjustChargeViaQuery(prep, channelOutNo);
        if (confirmed != null) {
            return confirmed;
        }
        // 补差沿用订单原支付渠道（显式渠道，不读任何用户偏好）；渠道不可用由 charge 回落余额
        return payScoreService.charge(user, channelOutNo, prep.deltaCents(), reasonOrDefault(null),
                prep.preferredChannel());
    }

    /** M27: 借助网关 queryCharge（H50）确认 INITIATED 扣款的真实结果；无结果返回 null。 */
    private PayScoreService.ChargeResult confirmAdjustChargeViaQuery(AdjustChargePrep prep, String channelOutNo) {
        if (agreementChargeClient == null || !agreementChargeClient.isConfigured()) {
            return null;
        }
        try {
            var response = agreementChargeClient.queryCharge(channelOutNo);
            if (response.isPresent() && response.get().tradeNo() != null && !response.get().tradeNo().isBlank()
                    && response.get().status() != null && "SUCCESS".equalsIgnoreCase(response.get().status())) {
                log.warn("adjust charge confirmed via queryCharge order={} outNo={} tradeNo={}",
                        prep.orderId(), channelOutNo, response.get().tradeNo());
                return new PayScoreService.ChargeResult(prep.preferredChannel(), response.get().tradeNo());
            }
        } catch (Exception e) {
            log.warn("adjust charge query confirm failed order={}: {}", prep.orderId(), e.getMessage());
        }
        return null;
    }

    private void refreshCallerOrder(CabinetOrder order) {
        cabinetOrderRepository.findById(order.getOrderId()).ifPresent(latest -> syncPaymentFields(order, latest));
    }

    /**
     * 退款扣回积分。
     *
     * <p>🔴 幂等键必须用**本次退款的 payment 幂等键**（{@code prep.idemKey()}），不能在这里现拼
     * {@code REFUND:<orderId>:<cents>}：MemberService 的去重是
     * {@code (memberId, ORDER_REFUND, orderId + ":" + refundKey)}，而按行部分退款走
     * AU-175 的「订单+金额+行集指纹」键 ⇒ 同单同额、不同商品行的**两笔合法退款**在旧拼法下
     * 键完全相同 ⇒ 第二笔的积分永不扣回（货退了、钱退了、分留着）。
     * 用同一个键还有个好处：退款在支付层被判为重放时（{@code prep.skipped()} 提前 return false），
     * 根本走不到这里，所以「重试同笔退款」不会二次扣回；而「已扣回但本地退款重放」的
     * 双扣窗口只存在于「改键之前已扣回、之后又重放同一笔」——该路径被 {@code isCompleted(idemKey)}
     * 短路，实测走不到扣回（见 OrderPaymentIdempotencyTest 的重放行断言）。</p>
     */
    private void clawbackPointsQuietly(long userId, int refundCents, String orderId, String refundKey) {
        if (refundCents <= 0 || memberService == null) {
            return;
        }
        try {
            memberService.clawbackPointsOnRefund(userId, refundCents, orderId, refundKey);
        } catch (Exception e) {
            log.warn("points clawback failed order={} amount={}", orderId, refundCents, e);
        }
    }

    private static String reasonOrDefault(String reason) {
        return reason != null && !reason.isBlank() ? reason : "AI开门柜退款";
    }

    private boolean isCompleted(String idempotencyKey) {
        return paymentOperationRepository.findByIdempotencyKey(idempotencyKey)
                .map(op -> STATUS_COMPLETED.equals(op.getStatus()))
                .orElse(false);
    }

    private void recordOperation(CabinetOrder order, String type, int amountCents, String channel,
                                 String idempotencyKey, String gatewayTradeNo, String reason) {
        recordOperation(order, type, amountCents, channel, idempotencyKey, gatewayTradeNo, reason, null);
    }

    private void recordOperation(CabinetOrder order, String type, int amountCents, String channel,
                                 String idempotencyKey, String gatewayTradeNo, String reason,
                                 String refundContextJson) {
        // CONCURRENCY: 调用方持订单行/分布式锁；幂等键唯一约束兜住并发重复插入。
        if (paymentOperationRepository.findByIdempotencyKey(idempotencyKey).isPresent()) {
            return;
        }
        PaymentOperation op = new PaymentOperation();
        op.setOperationId(resolveOperationId(type, channel));
        op.setOrderId(order.getOrderId());
        // 审计 P2-1：渠道 CHARGE/REFUND/ADJUST_CHARGE 也挂 userId——
        // countRefundsSince 按 user_id 统计「每日自助退款 ≤3 次」，缺 userId 时渠道退款绕过次数闸
        op.setUserId(order.getUserId());
        op.setOperationType(type);
        op.setAmountCents(amountCents);
        op.setChannel(channel);
        op.setStatus(STATUS_COMPLETED);
        op.setIdempotencyKey(idempotencyKey);
        op.setGatewayTradeNo(gatewayTradeNo);
        op.setRefundContextJson(refundContextJson);
        // A7/P3：按 code point 边界截断，不切碎代理对（emoji）
        op.setReason(TextTruncate.safeTruncate(reason, 128));
        paymentOperationRepository.save(op);
    }

    /** 痕迹行已落库时优先复用其退款单号（兼容旧算法遗留的 REFUND_INITIATED/旧流水号）。 */
    private static String refundNoOfTrace(PaymentOperation trace, String refundIdemKey) {
        String stored = trace == null ? null : trace.getGatewayTradeNo();
        return stored != null && !stored.isBlank() ? stored : deterministicRefundNo(refundIdemKey);
    }

    /**
     * 解析该退款键实际使用的 out_refund_no：若已有 REFUND_INIT 痕迹行（含升级前旧号）必须沿用旧号，
     * 否则同一退款在重试/闭环时会换号，导致渠道查不到后按新号重发（双退风险）。
     */
    private String resolveOutRefundNo(String refundIdemKey) {
        return paymentOperationRepository.findByIdempotencyKey(refundInitiatedIdempotencyKey(refundIdemKey))
                .map(op -> op.getGatewayTradeNo())
                .filter(no -> no != null && !no.isBlank())
                .orElseGet(() -> deterministicRefundNo(refundIdemKey));
    }

    /**
     * 幂等退款单号：纯数字 20 位，由 idempotencyKey 经 SHA-256 确定性派生（取前 8 字节，约 64-bit 熵；禁随机/字母）。
     * 旧实现 hashCode 双拼仅 32-bit 且两段线性相关，存在生日碰撞（撞全局唯一索引/渠道同号），已废弃。
     */
    static String deterministicRefundNo(String idempotencyKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(idempotencyKey.getBytes(StandardCharsets.UTF_8));
            return String.format("%020d", new BigInteger(1, Arrays.copyOf(digest, 8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String resolveOperationId(String type, String channel) {
        // type/channel 保留签名兼容调用方；单号统一纯数字
        return BizIds.nextNumeric();
    }

    /**
     * Legacy 订单可能未写入 payment_operation_id，但 CHARGE 流水已落库。
     */
    private void ensurePaymentOperationId(CabinetOrder order) {
        if (order.getPaymentOperationId() != null && !order.getPaymentOperationId().isBlank()) {
            return;
        }
        paymentOperationRepository.findLatestChargeOperationId(order.getOrderId())
                .ifPresent(opId -> {
                    int updated = cabinetOrderRepository.backfillPaymentOperationIdIfAbsent(order.getOrderId(), opId);
                    if (updated > 0) {
                        order.setPaymentOperationId(opId);
                        log.info("backfilled paymentOperationId order={} opId={}", order.getOrderId(), opId);
                    } else {
                        cabinetOrderRepository.findById(order.getOrderId())
                                .map(CabinetOrder::getPaymentOperationId)
                                .filter(s -> s != null && !s.isBlank())
                                .ifPresent(order::setPaymentOperationId);
                    }
                });
    }

    /**
     * Legacy 订单可能未写入 pay_trade_no，但 CHARGE 流水已记录 gateway_trade_no。
     * 退款前回填并持久化，避免 OPS-02 误拒。
     */
    private void ensurePayTradeNo(CabinetOrder order) {
        if (order.getPayTradeNo() != null && !order.getPayTradeNo().isBlank()) {
            return;
        }
        String channel = order.getPayChannel();
        if (channel == null || channel.isBlank()) {
            return;
        }
        paymentOperationRepository.findLatestGatewayTradeNoForCharge(order.getOrderId(), channel)
                .ifPresent(tradeNo -> {
                    int updated = cabinetOrderRepository.backfillPayTradeNoIfAbsent(order.getOrderId(), tradeNo);
                    if (updated > 0) {
                        order.setPayTradeNo(tradeNo);
                        log.info("backfilled payTradeNo order={} channel={} tradeNo={}",
                                order.getOrderId(), channel, tradeNo);
                    } else {
                        cabinetOrderRepository.findById(order.getOrderId())
                                .map(CabinetOrder::getPayTradeNo)
                                .filter(s -> s != null && !s.isBlank())
                                .ifPresent(order::setPayTradeNo);
                    }
                });
    }

    static String orderPaymentLockKey(String orderId) {
        return "order:payment:" + orderId;
    }

    @FunctionalInterface
    private interface LockedOrderConsumer {
        void accept(CabinetOrder locked);
    }

    private void runWithOrderPaymentLock(String orderId, LockedOrderConsumer action) {
        String lockKey = orderPaymentLockKey(orderId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单支付处理中，请稍后重试");
        }
        // MA-274：chargeOrder 渠道 HTTP 已在 DB 事务外（Phase A 去事务化），持锁仍可达分钟级
        // 而租约固定 60s ⇒ 到点被第二实例接管双跑。挂租约/3 心跳续租；
        // LOST 只报错不停活（此刻停活更危险），双跑风险保持可见。
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                lockHeartbeat.start(lockKey, Thread.currentThread().getId());
        try {
            // §04#2（2026-12-06，清单「无事务调用方下 FOR UPDATE 退化为瞬时锁」）：
            // 本读取在**无事务上下文**执行（MA-274 Phase A 刻意去事务，autocommit）——
            // FOR UPDATE 行锁随语句结束即释放，仅为「读到最新已提交行」的读一致性，
            // **不构成并发互斥**；本段互斥完全由上方 Redis 锁 + 心跳续租承担。
            // 与注释旧表述「渠道 HTTP 在 DB 事务内 / 行锁横跨持锁期」已不符（H41/MA-274
            // 拆段后行锁从不存在于 HTTP 期间），如实声明，勿再误读为行锁互斥。
            CabinetOrder locked = cabinetOrderRepository.findByIdForUpdate(orderId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
            action.accept(locked);
        } catch (ResponseStatusException | BalanceInsufficientException e) {
            // BalanceInsufficientException 必须原样穿透：chargeOrder 的 noRollbackFor 按原始类型匹配，
            // 包成 500 会毒化结算事务并打断「冲抵保留+差额转待支付」信号链（审计 P1-1）
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            lockHeartbeat.stop(heartbeat);
            distributedLockService.unlock(lockKey);
        }
    }

    private static void syncPaymentFields(CabinetOrder target, CabinetOrder locked) {
        target.setPayChannel(locked.getPayChannel());
        target.setPayTradeNo(locked.getPayTradeNo());
        target.setPaymentOperationId(locked.getPaymentOperationId());
        target.setBalanceBeforeCents(locked.getBalanceBeforeCents());
        target.setBalanceAfterCents(locked.getBalanceAfterCents());
        target.setRefundedCents(locked.getRefundedCents());
        target.setRefundedAt(locked.getRefundedAt());
    }

    /**
     * 微信退款接口要求 total=原支付金额。取本单 COMPLETED CHARGE + ADJUST_CHARGE 合计
     * （H03: 争议加收差额 ADJUST_CHARGE 也是真实扣款，必须计入，否则退款超上限被微信拒绝；
     * 与 {@link PaymentOperationMapper#netCompletedCents(String)} 口径一致）；
     * 无流水时回退到 max(当前订单额, 本次退款额)。
     */
    /** 无流水时回退到 max(当前订单额, 本次退款额)。 */
    private int resolveOriginalChargeTotalCents(CabinetOrder order, int refundCents, String channel) {
        int charged = channelChargedCents(order.getOrderId(), channel);
        if (charged <= 0) {
            charged = Math.max(order.getTotalAmountCents(), refundCents);
        }
        return Math.max(charged, refundCents);
    }

    /**
     * 该订单**按渠道**的入账流水分解（MA-161 拆腿的输入）。
     *
     * <p>类型集合与 {@code PaymentOperationMapper.netCompletedCents} 逐字一致
     * （{@code CHARGE + ADJUST_CHARGE + PREAUTH_CAPTURE} 减 {@code REFUND}），只是多按 channel 分组——
     * 换个算法就等于再造一份金额口径（铁律：口径单源）。</p>
     */
    private List<ChannelCharge> channelChargeBreakdown(String orderId) {
        Map<String, int[]> byChannel = new java.util.LinkedHashMap<>();
        Map<String, String> tradeByChannel = new java.util.LinkedHashMap<>();
        for (PaymentOperation op : paymentOperationRepository.findCompletedPaymentOpsByOrderId(orderId)) {
            String ch = op.getChannel() == null ? PayChannels.BALANCE : op.getChannel();
            int signed = switch (op.getOperationType()) {
                case CHARGE, ADJUST_CHARGE, PREAUTH_CAPTURE -> op.getAmountCents();
                case REFUND -> -op.getAmountCents();
                default -> 0;
            };
            if (signed == 0) {
                continue;
            }
            byChannel.computeIfAbsent(ch, k -> new int[1])[0] += signed;
            tradeByChannel.putIfAbsent(ch, op.getGatewayTradeNo());
        }
        List<ChannelCharge> out = new ArrayList<>();
        for (Map.Entry<String, int[]> e : byChannel.entrySet()) {
            out.add(new ChannelCharge(e.getKey(), Math.max(0, e.getValue()[0]), tradeByChannel.get(e.getKey())));
        }
        return out;
    }

    /** 某渠道的净入账额（渠道腿的上限口径）。 */
    private int channelChargedCents(String orderId, String channel) {
        return channelChargeBreakdown(orderId).stream()
                .filter(c -> channel.equalsIgnoreCase(c.channel()))
                .mapToInt(ChannelCharge::chargedCents)
                .sum();
    }

    private static int legAmount(List<RefundLeg> legs, String channel) {
        return legs.stream().filter(l -> channel.equalsIgnoreCase(l.channel()))
                .mapToInt(RefundLeg::amountCents).sum();
    }

    /** 一条渠道的实扣流水（MA-161 拆腿的输入）。 */
    record ChannelCharge(String channel, int chargedCents, String payTradeNo) {}

    /** 拆出来的一条退款腿。 */
    record RefundLeg(String channel, int amountCents, String payTradeNo) {}

    /**
     * 退款拆腿的**唯一**判据（MA-161 A 档；消费点见 `prepareOrderRefund` 的拆腿分支）。
     *
     * <p>组合单（钱包冲抵 + 渠道补缴）的退款不能整笔压给 `order.payChannel` 一个渠道：
     * 网关侧的交易只收了它实际那部分，超退会被拒（MA-160 修前是「微信确实收了 100」才退成功，
     * 而钱包那 60 永远不退＝静默少退用户）。故按渠道实扣额截断，其余退回余额——
     * 余额腿没有网关上限，且与用户资产同型。</p>
     *
     * <p>两条都必须**显式失败**，绝不静默调整金额：流水合计不足退款额、或余额腿兜不住其余，
     * 都说明账面与判据打架，这时错退和少退一样有害。</p>
     */
    static List<RefundLeg> planRefundLegs(List<ChannelCharge> charges, int refundCents) {
        List<RefundLeg> legs = new ArrayList<>();
        if (refundCents <= 0) {
            return legs;
        }
        int chargedTotal = charges.stream().mapToInt(ChannelCharge::chargedCents).sum();
        if (chargedTotal < refundCents) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "退款额超出各渠道实扣额合计（" + refundCents + " > " + chargedTotal + "），拒绝拆分");
        }
        int balanceCharged = 0;
        String balanceTradeNo = null;
        int remaining = refundCents;
        for (ChannelCharge charge : charges) {
            if (PayChannels.BALANCE.equalsIgnoreCase(charge.channel())) {
                balanceCharged += charge.chargedCents();
                if (balanceTradeNo == null) {
                    balanceTradeNo = charge.payTradeNo();
                }
                continue;
            }
            if (remaining <= 0 || charge.chargedCents() <= 0) {
                continue;
            }
            int take = Math.min(remaining, charge.chargedCents());
            legs.add(new RefundLeg(charge.channel(), take, charge.payTradeNo()));
            remaining -= take;
        }
        if (remaining > 0) {
            if (balanceCharged < remaining) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "余额腿兜不住其余退款（" + remaining + " > 余额实扣 " + balanceCharged + "），拒绝拆分");
            }
            legs.add(new RefundLeg(PayChannels.BALANCE, remaining, balanceTradeNo));
        }
        return legs;
    }

    /** 支付操作创建时间，用作订单 paidAt。 */
    @Transactional(readOnly = true)
    public java.util.Optional<Instant> findOperationCreatedAt(String paymentOperationId) {
        if (paymentOperationId == null || paymentOperationId.isBlank()) {
            return java.util.Optional.empty();
        }
        return paymentOperationRepository.findById(paymentOperationId.trim())
                .map(PaymentOperation::getCreatedAt)
                .filter(at -> at != null);
    }
}

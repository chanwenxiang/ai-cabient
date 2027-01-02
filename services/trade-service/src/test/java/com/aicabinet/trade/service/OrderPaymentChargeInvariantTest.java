package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.trade.config.CheckoutProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payment.AlipayPayClient;
import com.aicabinet.trade.payment.WeChatPayClient;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;


/**
 * 审计 P0-4 不变量测试：{@code applyBalanceCharge} 无论冲抵比例如何，落账必须满足
 * <pre>netCompletedCents(orderId) == order.getTotalAmountCents()</pre>
 *
 * <p>三场景：混合冲抵（60/100）/ 全额冲抵（100/100）/ 无预授权（0/100）。
 * 修复前分别为 140 / 200 / 200（CHARGE:PREAUTH 键重复记账 + 终段全额 CHARGE 重复）。
 *
 * <p>机制：用内存 store 模拟 {@code payment_operation} 表；{@code captureForCharge} 的
 * stub 按真实语义**同步写入 PREAUTH_CAPTURE 行**（orderId 挂单，F1-A），{@code
 * balanceLedgerService.change} 的 stub 同步写入 CHARGE 行——两个真实副作用都在测内可见，
 * 不变量才测得住（此前 {@code CHARGE:PREAUTH} 路径零覆盖正是因 mock 吞掉了副作用）。
 * 净额一律经生产 {@code PaymentOperationMapper.netCompletedCents}（F-10 整改：测试不再手抄口径）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderPaymentChargeInvariantTest {

    static {
        // 真调生产 wrapper 需要列名解析 ⇒ 纯 Mockito 环境手动初始化 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PaymentOperation.class);
    }

    @Mock UserInfoMapper userInfoRepository;
    @Mock BalanceLedgerService balanceLedgerService;
    @Mock PayScoreService payScoreService;
    @Mock WeChatPayClient weChatPayClient;
    @Mock AlipayPayClient alipayPayClient;
    @Mock com.aicabinet.trade.payment.AgreementChargeClient agreementChargeClient;
    @Mock PaymentOperationMapper paymentOperationRepository;
    @Mock CabinetOrderMapper cabinetOrderRepository;
    @Mock DistributedLockService distributedLockService;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock MemberService memberService;
    @Mock ConsumerPreauthService consumerPreauthService;

    /** 内存版 payment_operation 表：idempotencyKey → 行。 */
    private final Map<String, PaymentOperation> store = new HashMap<>();

    private OrderPaymentService service;

    private static final String SESSION_ID = "S-INV";
    private static final String ORDER_ID = "O-INV-1";
    private static final long USER_ID = 10001L;
    private static final int TOTAL = 100;

    @BeforeEach
    void setUp() {
        service = buildService(true);

        // 内存表：幂等键读写
        lenient().when(paymentOperationRepository.findByIdempotencyKey(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0, String.class))));
        lenient().when(paymentOperationRepository.save(any(PaymentOperation.class)))
                .thenAnswer(inv -> {
                    PaymentOperation op = inv.getArgument(0);
                    store.put(op.getIdempotencyKey(), op);
                    return op;
                });
        lenient().when(paymentOperationRepository.saveAndFlush(any(PaymentOperation.class)))
                .thenAnswer(inv -> {
                    PaymentOperation op = inv.getArgument(0);
                    store.put(op.getIdempotencyKey(), op);
                    return op;
                });
        // F-10 整改（2026-10-17）：净额改**真调生产 default 方法**（原手抄 net() 属「测试自建真相」，
        // 教训 lessons-learned 315——正因抄漏了 .in(...) 过滤，F-10 才没被这批用例测出）。
        // selectList 按生产 wrapper 声明的参数值真过滤 ⇒ SQL 少一个类型，这里就查不到对应行。
        lenient().when(paymentOperationRepository.selectList(any()))
                .thenAnswer(inv -> {
                    @SuppressWarnings("rawtypes")
                    AbstractWrapper w = inv.getArgument(0);
                    w.getSqlSegment();
                    var params = w.getParamNameValuePairs().values();
                    return store.values().stream()
                            .filter(op -> params.contains(op.getOrderId())
                                    && params.contains(op.getStatus())
                                    && params.contains(op.getOperationType()))
                            .toList();
                });
        lenient().when(paymentOperationRepository.findCompletedPaymentOpsByOrderId(anyString()))
                .thenCallRealMethod();
        lenient().when(paymentOperationRepository.netCompletedCents(anyString()))
                .thenCallRealMethod();
        lenient().when(paymentOperationRepository.chargedCompletedCents(anyString()))
                .thenCallRealMethod();
        // A2 残留2（2027-01-02 复审）：轮次键 CHARGE_PENDING 痕迹查询走真方法（selectList 过滤同 store）
        lenient().when(paymentOperationRepository.findChargePendingTraces(anyString()))
                .thenCallRealMethod();
        lenient().when(paymentOperationRepository.refundedCompletedCents(anyString()))
                .thenCallRealMethod();

        // 锁与订单/会话/用户
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        lenient().when(payScoreService.resolveChargeChannel(any(), any())).thenReturn(PayChannels.BALANCE);
        lenient().when(userInfoRepository.findById(USER_ID)).thenReturn(Optional.of(new UserInfo()));
        lenient().when(sessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session()));
        lenient().when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(order()));

        // 余额扣款：与真实 doChange 同语义——写一行 CHARGE（amount=|delta|，键=idemKey）并返回
        lenient().when(balanceLedgerService.change(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    long userId = inv.getArgument(0);
                    int delta = inv.getArgument(1);
                    String type = inv.getArgument(2);
                    String orderId = inv.getArgument(3);
                    String key = inv.getArgument(4);
                    PaymentOperation op = new PaymentOperation();
                    op.setOperationId("OP-" + key);
                    op.setOrderId(orderId);
                    op.setOperationType(type);
                    op.setAmountCents(Math.abs(delta));
                    op.setChannel("BALANCE");
                    op.setStatus("COMPLETED");
                    op.setIdempotencyKey(key);
                    op.setUserId(userId);
                    store.put(key, op);
                    return op;
                });
    }

    /**
     * 20 参构造收口一处。{@code balanceOnly=false} 才允许渠道腿成交
     * （余额专用环境下 {@code chargeWithSelectedChannel} 直接 412，测不到组合腿）。
     */
    private OrderPaymentService buildService(boolean balanceOnly) {
        return buildService(balanceOnly, true);
    }

    private OrderPaymentService buildService(boolean balanceOnly, boolean mockEnabled) {
        OrderPaymentService s = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(mockEnabled),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(balanceOnly, 2000),
                sessionRepository,
                consumerPreauthService,
                null,
                agreementChargeClient,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "self", s);
        return s;
    }

    /** captureForCharge stub：按真实语义同步写 PREAUTH_CAPTURE 行（orderId 挂单，F1-A）。 */
    private void stubCapture(int capturedCents) {
        lenient().when(consumerPreauthService.captureForCharge(any(), anyInt(), anyString()))
                .thenAnswer(inv -> {
                    int amount = inv.getArgument(1);
                    int cap = Math.min(capturedCents, amount);
                    if (cap > 0) {
                        String key = "PREAUTH_CAPTURE:" + SESSION_ID + ":" + cap;
                        PaymentOperation op = new PaymentOperation();
                        op.setOperationId("OP-" + key);
                        op.setOrderId(ORDER_ID);
                        op.setOperationType("PREAUTH_CAPTURE");
                        op.setAmountCents(cap);
                        op.setChannel("BALANCE");
                        op.setStatus("COMPLETED");
                        op.setIdempotencyKey(key);
                        op.setUserId(USER_ID);
                        store.put(key, op);
                    }
                    return new ConsumerPreauthService.CaptureChargeResult(cap, amount - cap, false);
                });
    }

    /** 净额走生产查询原语（SQL 过滤 + switch 口径都由 PaymentOperationMapper 决定）。 */
    private int netProduced() {
        return paymentOperationRepository.netCompletedCents(ORDER_ID);
    }

    // ── B1-B0：拆段前的定腿（纯读，不扣款） ─────────────────────────────

    @Test
    void resolveChargePlan_balanceOnly_isBalance() {
        OrderPaymentService s = buildService(true);

        assertEquals(OrderPaymentService.ChargeLeg.BALANCE,
                s.resolveChargePlan(order(), null).leg());
    }

    @Test
    void resolveChargePlan_autoWithoutChannel_isBalance() {
        OrderPaymentService s = buildService(false);

        assertEquals(OrderPaymentService.ChargeLeg.BALANCE,
                s.resolveChargePlan(order(), null).leg());
    }

    @Test
    void resolveChargePlan_autoWithChannel_isChannel() {
        UserInfo user = new UserInfo();
        user.setPayscoreEnabled(true);
        user.setPayscoreContractId("PS-CONTRACT");
        when(userInfoRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        when(payScoreService.resolveChargeChannel(any(), eq(PayChannels.WECHAT))).thenReturn(PayChannels.WECHAT);
        OrderPaymentService s = buildService(false);

        // 严格入口：只在扫码入口渠道上有合约时才走渠道腿；无入口一律余额（不跨渠道回落）
        OrderPaymentService.ChargePlan plan = s.resolveChargePlan(order(), PayChannels.WECHAT);

        assertEquals(OrderPaymentService.ChargeLeg.CHANNEL, plan.leg());
        assertEquals(PayChannels.WECHAT, plan.channel());
    }

    @Test
    void resolveChargePlan_explicitBalance_isBalance() {
        OrderPaymentService s = buildService(false);

        assertEquals(OrderPaymentService.ChargeLeg.BALANCE,
                s.resolveChargePlan(order(), PayChannels.BALANCE).leg());
    }

    @Test
    void resolveChargePlan_completedCharge_isCompleted() {
        PaymentOperation op = new PaymentOperation();
        op.setIdempotencyKey("CHARGE:" + ORDER_ID + ":" + TOTAL);
        op.setOrderId(ORDER_ID);
        op.setOperationType("CHARGE");
        op.setStatus("COMPLETED");
        op.setAmountCents(TOTAL);
        op.setChannel(PayChannels.BALANCE);
        store.put(op.getIdempotencyKey(), op);
        OrderPaymentService s = buildService(false);

        assertEquals(OrderPaymentService.ChargeLeg.COMPLETED,
                s.resolveChargePlan(order(), null).leg());
    }

    /**
     * P1-4（2026-12-31）：支付分 ASYNC 腿按**应付全额**完结渠道单
     * （completeWechatOrderForSession），已有部分实收（流水或冻结实收）时不得走——
     * 否则已付部分被再扣一遍。一分未收才允许 ASYNC。
     */
    @Test
    void resolveChargePlan_payscoreAsync_skippedWhenPartiallyPaid() {
        when(payScoreService.wechatRealChannelReady()).thenReturn(true);
        when(payScoreService.hasOpenWechatOrderForSession(SESSION_ID)).thenReturn(true);
        OrderPaymentService s = buildService(false, false);

        CabinetOrder fresh = order();
        assertEquals(OrderPaymentService.ChargeLeg.ASYNC, s.resolveChargePlan(fresh, null).leg(),
                "一分未收：仍走支付分全额完结腿");

        CabinetOrder partiallyPaid = order();
        partiallyPaid.setPaidAmountCents(40);
        // A1（2027-01-02）：冻结实收 40 已物化（HISTORICAL_BASE 40）⇒ 不触发「未物化基数」扣款前拦截
        store.put("HISTORICAL_BASE:" + ORDER_ID, historicalBaseRow(40));
        assertNotEquals(OrderPaymentService.ChargeLeg.ASYNC,
                s.resolveChargePlan(partiallyPaid, null).leg(),
                "已有冻结实收 40 分 ⇒ 不得全额完结，必须走差额腿（剩余 60 分）");
        assertEquals(OrderPaymentService.ChargeLeg.BALANCE,
                s.resolveChargePlan(partiallyPaid, null).leg());
    }

    /**
     * P1-5（2026-12-31）：历史无流水已付单退款不得静默 skipped——冻结实收 > 0 时落 HIGH 异常
     * 并 409 转人工（旧实现返回 skipped=true，调用方当「已退 0」收口，用户的钱被吞）。
     */
    @Test
    void prepareOrderRefund_historicalPaidNoLedger_reportsHighAndRejects() {
        OrderPaymentService s = buildService(false);
        OpsExceptionService ops = org.mockito.Mockito.mock(OpsExceptionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "opsExceptionService", ops);
        CabinetOrder hist = order();
        hist.setPaidAmountCents(400);
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(hist));

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> s.prepareOrderRefund(ORDER_ID, 400, "历史无流水已付单退款"));
        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        // P1-1（复审）：HIGH 必须走独立事务上报（reportHighIndependent），
        // 同事务的 report(...) 会随主事务回滚丢失。
        org.mockito.Mockito.verify(ops).reportHighIndependent(
                eq("REFUND_HISTORICAL_NO_LEDGER"), any(), any(),
                eq("历史无流水已付单退款需人工处置"),
                org.mockito.ArgumentMatchers.contains("无 payment_operation 流水"));
        org.mockito.Mockito.verify(ops, org.mockito.Mockito.never())
                .report(any(String.class), any(String.class), any(), any(String.class), any(String.class));
    }

    /**
     * P1-4（2026-12-31 复审）：已全额退款（毛额收过、已退完）的单不得再定腿扣款
     * （净额 0 不等于「没付过」）。
     */
    @Test
    void resolveChargePlan_fullyRefunded_rejectsWithConflict() {
        PaymentOperation charge = new PaymentOperation();
        charge.setIdempotencyKey("CHARGE:" + ORDER_ID + ":100");
        charge.setOrderId(ORDER_ID);
        charge.setOperationType("CHARGE");
        charge.setStatus("COMPLETED");
        charge.setAmountCents(100);
        charge.setChannel(PayChannels.BALANCE);
        store.put(charge.getIdempotencyKey(), charge);
        PaymentOperation refund = new PaymentOperation();
        refund.setIdempotencyKey("REFUND:" + ORDER_ID + ":100");
        refund.setOrderId(ORDER_ID);
        refund.setOperationType("REFUND");
        refund.setStatus("COMPLETED");
        refund.setAmountCents(100);
        refund.setChannel(PayChannels.BALANCE);
        store.put(refund.getIdempotencyKey(), refund);

        OrderPaymentService s = buildService(false);
        CabinetOrder fullyRefunded = order();
        fullyRefunded.setPaidAmountCents(100);
        fullyRefunded.setRefundedCents(100);

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> s.resolveChargePlan(fullyRefunded, null));
        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void resolveChargePlan_zeroTotal_isZero() {
        CabinetOrder zero = order();
        zero.setTotalAmountCents(0);
        OrderPaymentService s = buildService(false);

        assertEquals(OrderPaymentService.ChargeLeg.ZERO,
                s.resolveChargePlan(zero, null).leg());
    }

    // ── B1-B2：痕迹元数据 + 查单 ─────────────────────────────────────

    @Test
    void recordChargePending_persistsAttemptChannelAndAmount() {
        buildService(false).recordChargePending(order(), "wechat", 40);

        PaymentOperation op = store.get("CHARGE:PENDING:" + ORDER_ID);
        assertEquals("WECHAT", op.getAttemptedChannel());
        assertEquals(40, op.getChargeCents());
        assertEquals(TOTAL, op.getAmountCents());
    }

    @Test
    void recordReconciledCharge_recordsCompletedChargeAndBackfillsOrder() {
        CabinetOrder order = order();
        buildService(false).recordReconciledCharge(order, TOTAL, "WECHAT", 40, "TXN-R");

        PaymentOperation op = store.get(OrderPaymentService.chargeIdempotencyKey(order, TOTAL));
        assertEquals(40, op.getAmountCents());
        assertEquals("WECHAT", op.getChannel());
        assertEquals("TXN-R", op.getGatewayTradeNo());
        assertEquals("WECHAT", order.getPayChannel());
        assertEquals("TXN-R", order.getPayTradeNo());
    }

    @Test
    void queryPendingCharge_gatewaySuccess() {
        when(agreementChargeClient.isConfigured()).thenReturn(true);
        when(agreementChargeClient.queryCharge("O-CHG"))
                .thenReturn(Optional.of(new com.aicabinet.trade.payment.AgreementChargeClient.ChargeResponse(
                        "TXN-Q", "SUCCESS")));

        OrderPaymentService.ChargeQueryResult result = buildService(false)
                .queryPendingCharge(pendingTrace("WECHAT", 40));

        assertEquals(OrderPaymentService.ChargeQueryStatus.SUCCESS, result.status());
        assertEquals("TXN-Q", result.tradeNo());
    }

    @Test
    void queryPendingCharge_gatewayFailureIsDefinitive() {
        when(agreementChargeClient.isConfigured()).thenReturn(true);
        when(agreementChargeClient.queryCharge("O-CHG"))
                .thenReturn(Optional.of(new com.aicabinet.trade.payment.AgreementChargeClient.ChargeResponse(
                        null, "FAILED")));

        assertEquals(OrderPaymentService.ChargeQueryStatus.FAILED,
                buildService(false).queryPendingCharge(pendingTrace("WECHAT", 40)).status());
    }

    @Test
    void queryPendingCharge_alipayNativeSuccess() throws Exception {
        when(alipayPayClient.isConfigured()).thenReturn(true);
        when(alipayPayClient.queryByOutTradeNo("O-CHG")).thenReturn(
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                        "{\"trade_status\":\"TRADE_SUCCESS\",\"trade_no\":\"ALI-Q\",\"total_amount\":\"0.40\"}"));

        OrderPaymentService.ChargeQueryResult result = buildService(false)
                .queryPendingCharge(pendingTrace("ALIPAY", 40));

        assertEquals(OrderPaymentService.ChargeQueryStatus.SUCCESS, result.status());
        assertEquals("ALI-Q", result.tradeNo());
    }

    @Test
    void queryPendingCharge_alipayAmountMismatch_isUnknown() throws Exception {
        when(alipayPayClient.isConfigured()).thenReturn(true);
        when(alipayPayClient.queryByOutTradeNo("O-CHG")).thenReturn(
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                        "{\"trade_status\":\"TRADE_SUCCESS\",\"trade_no\":\"ALI-Q\",\"total_amount\":\"0.41\"}"));

        assertEquals(OrderPaymentService.ChargeQueryStatus.UNKNOWN,
                buildService(false).queryPendingCharge(pendingTrace("ALIPAY", 40)).status());
    }

    @Test
    void hasChargePending_onlyWhileTraceIsPending() {
        OrderPaymentService s = buildService(false);
        assertFalse(s.hasChargePending("O-CHG"));

        PaymentOperation op = pendingTrace("WECHAT", 40);
        store.put(op.getIdempotencyKey(), op);
        assertTrue(s.hasChargePending("O-CHG"));

        op.setStatus("FINALIZED");
        assertFalse(s.hasChargePending("O-CHG"));
    }

    private static PaymentOperation pendingTrace(String channel, Integer chargeCents) {
        PaymentOperation trace = new PaymentOperation();
        trace.setOperationId("P-TRACE");
        trace.setOrderId("O-CHG");
        trace.setUserId(USER_ID);
        trace.setAmountCents(TOTAL);
        trace.setAttemptedChannel(channel);
        trace.setChargeCents(chargeCents);
        trace.setStatus("CHARGE_PENDING");
        trace.setIdempotencyKey("CHARGE:PENDING:O-CHG");
        return trace;
    }

    // ── F3（2026-11-17）：痕迹收口必须晚于本地事务提交 ──────────────────────────
    // 修前形态：渠道返回成功后立刻 `finalizeChargePending`（REQUIRES_NEW 独立提交），
    // 外层结算事务随后回滚 ⇒ 钱在渠道被扣、本地账回滚、证据行却是「已收口」，
    // 于是 PENDING 巡检扫不到、告警不响、重试换 orderId 再扣一次。

    @Test
    void chargeTraceSettledOnlyAfterCommit() {
        OrderPaymentService s = buildService(false);
        PaymentOperation trace = pendingTrace("WECHAT", TOTAL);
        store.put(trace.getIdempotencyKey(), trace);

        TransactionSynchronizationManager.initSynchronization();
        try {
            s.settleChargeTraceAfterCommit("O-CHG", "TN-AFTER");
            // 提交前不得收口：否则回滚会把它一起「洗白」
            assertEquals("CHARGE_PENDING", store.get(trace.getIdempotencyKey()).getStatus());
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertEquals("FINALIZED", store.get(trace.getIdempotencyKey()).getStatus());
        assertEquals("TN-AFTER", store.get(trace.getIdempotencyKey()).getGatewayTradeNo());
    }

    @Test
    void chargeTraceStaysPendingWhenTransactionRollsBack() {
        OrderPaymentService s = buildService(false);
        PaymentOperation trace = pendingTrace("WECHAT", TOTAL);
        store.put(trace.getIdempotencyKey(), trace);

        TransactionSynchronizationManager.initSynchronization();
        try {
            s.settleChargeTraceAfterCommit("O-CHG", "TN-ROLLBACK");
            // 回滚 = 只有 afterCompletion，没有 afterCommit
            TransactionSynchronizationManager.getSynchronizations().forEach(sync ->
                    sync.afterCompletion(org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        // 痕迹必须活着：这是「渠道已扣」的唯一证据，巡检靠它收敛
        assertEquals("CHARGE_PENDING", store.get(trace.getIdempotencyKey()).getStatus());
    }

    @Test
    void chargeTraceNotSettledWhenNoActiveTransaction() {
        OrderPaymentService s = buildService(false);
        PaymentOperation trace = pendingTrace("WECHAT", TOTAL);
        store.put(trace.getIdempotencyKey(), trace);

        // 补扣链（渠道 HTTP 已在事务外）由 UnpaidOrderService#finalizeCollected 收口
        s.settleChargeTraceAfterCommit("O-CHG", "TN-NOTX");

        assertEquals("CHARGE_PENDING", store.get(trace.getIdempotencyKey()).getStatus());
    }

    @Test
    void hasUnsettledCharge_coversFinalizedWithoutLocalBooking() {
        OrderPaymentService s = buildService(false);
        lenient().when(paymentOperationRepository.selectCount(any())).thenReturn(0L, 1L);

        assertFalse(s.hasUnsettledCharge("O-CHG"), "无痕迹 ⇒ 不算未收口");

        PaymentOperation trace = pendingTrace("WECHAT", TOTAL);
        store.put(trace.getIdempotencyKey(), trace);
        assertTrue(s.hasUnsettledCharge("O-CHG"), "PENDING ⇒ 未收口");

        // 已 FINALIZED 且带渠道单号，但本地没有 COMPLETED 扣款流水 ⇒ 渠道已扣、本地无账
        trace.setStatus("FINALIZED");
        trace.setGatewayTradeNo("TN-X");
        assertTrue(s.hasUnsettledCharge("O-CHG"));

        // 本地落过账（selectCount 第二返回值 1）⇒ 已收口
        assertFalse(s.hasUnsettledCharge("O-CHG"));
    }

    @Test
    void hasUnsettledCharge_ignoresFinalizedWithoutTradeNo() {
        OrderPaymentService s = buildService(false);
        lenient().when(paymentOperationRepository.selectCount(any())).thenReturn(0L);

        PaymentOperation trace = pendingTrace("WECHAT", TOTAL);
        trace.setStatus("FINALIZED"); // 渠道判回落余额：没扣钱，无单号
        store.put(trace.getIdempotencyKey(), trace);

        assertFalse(s.hasUnsettledCharge("O-CHG"));
    }

    private ShoppingSession session() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId(SESSION_ID);
        session.setUserId(USER_ID);
        session.setPreauthStatus("FROZEN");
        session.setPreauthCents(2000);
        return session;
    }

    private CabinetOrder order() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId(ORDER_ID);
        order.setUserId(USER_ID);
        order.setTotalAmountCents(TOTAL);
        order.setPayChannel("BALANCE");
        order.setSessionId(SESSION_ID);
        return order;
    }

    @Test
    void mixedCapture_netEqualsTotal() {
        stubCapture(60); // 冻结 60 可冲抵，余额补 40

        service.chargeOrder(order());

        assertEquals(TOTAL, netProduced(),
                "混合冲抵：PREAUTH_CAPTURE 60 + CHARGE 40 必须恰为应付 100（修前 140）");
    }

    @Test
    void fullCapture_netEqualsTotal() {
        stubCapture(100); // 冻结充足，全额冲抵

        service.chargeOrder(order());

        assertEquals(TOTAL, netProduced(),
                "全额冲抵：PREAUTH_CAPTURE 100 即实收（修前另记全额 CHARGE 凑成 200）");
    }

    @Test
    void noPreauth_netEqualsTotal() {
        stubCapture(0); // 会话无冻结：captureForCharge 返回 (0, 100, false)

        service.chargeOrder(order());

        assertEquals(TOTAL, netProduced(),
                "无预授权：余额 CHARGE 100 单行（修前 CHARGE:PREAUTH 与余额行双记凑成 200）");
    }

    /**
     * R17 批 3「余额+微信组合腿」：PENDING 单已由钱包预授权冲抵 60（上一次结算余额不足留下的
     * {@code PREAUTH_CAPTURE} 行），消费者在结算页显式选微信补缴差额。
     *
     * <p>不变量与三条 BALANCE 用例同一条：净入账恰为应付。渠道腿若按 {@code totalAmountCents}
     * 全额扣并记流水，用户实付 60+100=160，且微信侧账单也是一笔全额。
     */
    @Test
    void partialCaptureThenWechatCollect_netEqualsTotalAndChannelChargesRemainder() {
        service = buildService(false);
        store.put("PREAUTH_CAPTURE:" + SESSION_ID + ":60", preauthCaptureRow(60));

        UserInfo user = new UserInfo();
        user.setUserId(USER_ID);
        user.setPayscoreEnabled(true);
        user.setPayscoreContractId("PSC-INV-1");
        lenient().when(userInfoRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        int[] remoteAmountCents = new int[1];
        lenient().when(payScoreService.chargeExplicit(any(), anyString(), anyInt(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    remoteAmountCents[0] = inv.getArgument(2, Integer.class);
                    return new PayScoreService.ChargeResult(PayChannels.WECHAT, "TXN-INV-WECHAT");
                });

        service.chargeOrder(order(), PayChannels.WECHAT);

        assertEquals(TOTAL - 60, remoteAmountCents[0],
                "微信侧只应扣差额 40：60 已由钱包预授权冲抵");
        assertEquals(TOTAL, netProduced(),
                "组合腿净入账必须恰为应付 100（渠道腿按全额记 CHARGE 会凑成 160）");
    }

    /** 冲抵已覆盖全额时，即便选了微信也不向渠道发起扣款（差额=0）。 */
    @Test
    void fullCaptureThenWechatCollect_startsNoChannelCharge() {
        service = buildService(false);
        store.put("PREAUTH_CAPTURE:" + SESSION_ID + ":" + TOTAL, preauthCaptureRow(TOTAL));

        UserInfo user = new UserInfo();
        user.setUserId(USER_ID);
        user.setPayscoreEnabled(true);
        user.setPayscoreContractId("PSC-INV-1");
        lenient().when(userInfoRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        java.util.concurrent.atomic.AtomicBoolean remoteCalled =
                new java.util.concurrent.atomic.AtomicBoolean();
        lenient().when(payScoreService.chargeExplicit(any(), anyString(), anyInt(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    remoteCalled.set(true);
                    return new PayScoreService.ChargeResult(PayChannels.WECHAT, "TXN-INV-WECHAT");
                });

        service.chargeOrder(order(), PayChannels.WECHAT);

        assertFalse(remoteCalled.get(), "差额=0 不得再向渠道发起扣款");
        assertEquals(TOTAL, netProduced(), "净入账保持 100，不因补缴追加");
    }

    /** 上一次结算余额不足时留下的冲抵行（真实写侧语义见 captureForCharge）。 */
    private PaymentOperation preauthCaptureRow(int cents) {
        PaymentOperation op = new PaymentOperation();
        op.setOperationId("OP-PREAUTH-CAPTURE-" + cents);
        op.setOrderId(ORDER_ID);
        op.setOperationType("PREAUTH_CAPTURE");
        op.setAmountCents(cents);
        op.setChannel("BALANCE");
        op.setStatus("COMPLETED");
        op.setIdempotencyKey("PREAUTH_CAPTURE:" + SESSION_ID + ":" + cents);
        op.setUserId(USER_ID);
        return op;
    }

    /**
     * F-9（CB-057）：收款成功后冻结的毛额 = **收入流水之和**（CHARGE+ADJUST_CHARGE+PREAUTH_CAPTURE，
     * 与 V384 回填同定义），且之后的部分退款（摊薄 total + 记 REFUND 行）不得改写它。
     */
    @Test
    void freezePaidAmount_snapshotsIncomeAndSurvivesPartialRefund() {
        stubCapture(60); // 冲抵 60 + 余额 40
        CabinetOrder order = order();

        service.chargeOrder(order);
        service.freezePaidAmount(order);

        assertEquals(TOTAL, order.getPaidAmountCents(),
                "冻结毛额必须等于实收 100（60 冲抵 + 40 余额），与 netCompletedCents 同值");

        // 按行部分退（SettlementPartialRefundService 的写法）：total 被摊薄成 30、refunded 记 70
        order.setTotalAmountCents(30);
        order.setRefundedCents(70);
        store.put("RF-PARTIAL", refundRow(70));

        service.freezePaidAmount(order); // 争议结案等路径重放

        assertEquals(TOTAL, order.getPaidAmountCents(),
                "退款只追加 REFUND 行，冻结毛额只增不减（改小就会把退款扣两遍）");
        assertEquals(30, CommissionBaseCalc.netCents(order),
                "净额 = 冻结毛额 100 − 已退 70 = 30；用被摊薄的 total(30)−70 会算成 0");
    }

    /**
     * 2026-11-11：运营/商户管理员号段（≥ {@code OPERATOR_USER_ID_START}）不再免扣。
     *
     * <p>旧行为是 {@code chargeOrder} 首行直接 {@code setPayChannel(BALANCE)} 后 return：
     * 订单 PAID、paid_amount=0、无 payment_operation，而 {@code recordSplit} 的分账基数在
     * frozen=0 时回落 total ⇒ 商户钱包凭空入账（实测 3 笔 / 220 分）。
     */
    @Test
    void operatorAccountIsChargedLikeConsumer() {
        long operatorId = CabinetConstants.OPERATOR_USER_ID_START + 6L;
        String operatorOrderId = "O-INV-OP";
        stubCapture(0); // 运营号段不开预授权，结算时整额走余额
        lenient().when(userInfoRepository.findById(operatorId)).thenReturn(Optional.of(new UserInfo()));
        CabinetOrder operatorOrder = new CabinetOrder();
        operatorOrder.setOrderId(operatorOrderId);
        operatorOrder.setUserId(operatorId);
        operatorOrder.setTotalAmountCents(TOTAL);
        operatorOrder.setSessionId(SESSION_ID);
        lenient().when(cabinetOrderRepository.findByIdForUpdate(operatorOrderId))
                .thenReturn(Optional.of(operatorOrder));

        service.chargeOrder(operatorOrder);

        assertEquals(TOTAL, paymentOperationRepository.netCompletedCents(operatorOrderId),
                "运营账号必须照常落 CHARGE 流水（旧行为净入账恒 0）");
        assertTrue(operatorOrder.getPaymentOperationId() != null
                        && !operatorOrder.getPaymentOperationId().isBlank(),
                "扣款后必须回填 payment_operation_id（订单列表流水号的数据源）");
        assertEquals(PayChannels.BALANCE, operatorOrder.getPayChannel());
    }

    private PaymentOperation refundRow(int cents) {
        PaymentOperation op = new PaymentOperation();
        op.setOperationId("OP-RF-PARTIAL");
        op.setOrderId(ORDER_ID);
        op.setOperationType("REFUND");
        op.setAmountCents(cents);
        op.setChannel("BALANCE");
        op.setStatus("COMPLETED");
        op.setIdempotencyKey("RF-PARTIAL");
        op.setUserId(USER_ID);
        return op;
    }

    // ── MA-274 Phase A：chargeOrder 刻意无事务（HTTP 期间不得持有订单行锁）──────────

    @org.junit.jupiter.api.Test
    void chargeOrder_overloads_mustNotBeTransactional_httpRunsOutsideAnyTx() throws Exception {
        for (java.lang.reflect.Method m : new java.lang.reflect.Method[] {
                com.aicabinet.trade.service.OrderPaymentService.class.getMethod("chargeOrder",
                        com.aicabinet.trade.domain.CabinetOrder.class),
                com.aicabinet.trade.service.OrderPaymentService.class.getMethod("chargeOrder",
                        com.aicabinet.trade.domain.CabinetOrder.class, String.class)}) {
            org.junit.jupiter.api.Assertions.assertNull(
                    m.getAnnotation(org.springframework.transaction.annotation.Transactional.class),
                    m.getName() + " 不得带 @Transactional：事务会把订单行锁横跨整个渠道 HTTP");
        }
        // 痕迹两腿必须自提交（HTTP 前后不依赖外层事务）
        org.junit.jupiter.api.Assertions.assertEquals(
                org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
                com.aicabinet.trade.service.OrderPaymentService.class
                        .getMethod("recordChargePending", com.aicabinet.trade.domain.CabinetOrder.class)
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class)
                        .propagation());
        org.junit.jupiter.api.Assertions.assertEquals(
                org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
                com.aicabinet.trade.service.OrderPaymentService.class
                        .getMethod("finalizeChargePending", String.class, String.class)
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class)
                        .propagation());
    }

    /**
     * P0-2（2026-12-31）部分支付口径：无 payment_operation 流水、paid_amount_cents=400/1000 的
     * 历史部分已付单，剩余应收必须按「应付 − 冻结实收」= 600 计，不得按全额再扣一次。
     */
    @Test
    void remainingChargeCents_historicalPartialPaid_fallsBackToFrozenPaid() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        o.setPaidAmountCents(400);
        o.setRefundedCents(0);

        Integer remaining = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "remainingChargeCents", o);

        assertEquals(600, remaining);
    }

    @Test
    void remainingChargeCents_historicalPaidWithRefund_countsRefundedPart() {
        CabinetOrder o = order();
        o.setTotalAmountCents(300);
        o.setPaidAmountCents(300);
        o.setRefundedCents(100);

        Integer remaining = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "remainingChargeCents", o);

        assertEquals(100, remaining, "已退 100 ⇒ 冻结实收净额 200，剩余 100（不把已退部分重扣）");
    }
    // ── A2（2027-01-02 复审）：excess 全额流水单（流水 1000 + 订单列已退 300、流水无 REFUND 行）──────

    /**
     * A2：净额不足（流水 CHARGE 1000、订单列已退 300 ⇒ 有效实收 700）时 COMPLETED 腿**不得**短路，
     * 必须还能按差额补收 300 并收口。
     */
    @Test
    void resolveChargePlan_excessRefundNetShortfall_notCompleted() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        o.setRefundedCents(300);
        store.put(chargeKey(1000), chargeRow(1000));

        OrderPaymentService s = buildService(true);

        assertEquals(OrderPaymentService.ChargeLeg.BALANCE, s.resolveChargePlan(o, null).leg(),
                "净额 700 < 应付 1000 ⇒ 不得短路成 COMPLETED，必须走差额补收");
    }

    /** A2：净额已足（未退款）时仍短路 COMPLETED，不重复扣。 */
    @Test
    void resolveChargePlan_excessRefundNetSufficient_isCompleted() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        store.put(chargeKey(1000), chargeRow(1000));

        OrderPaymentService s = buildService(true);

        assertEquals(OrderPaymentService.ChargeLeg.COMPLETED, s.resolveChargePlan(o, null).leg(),
                "净额 1000 ≥ 应付 ⇒ COMPLETED 短路，不重复扣");
    }

    /**
     * A2：该形态能补收 300 并收口 —— 差额补收用**独立幂等键**（`CHARGE:S:<session>:300`），
     * 不会被既有全额键的 COMPLETED 流水短路；补收后净额 1000 覆盖应付 ⇒ 后续再调不再扣。
     */
    @Test
    void chargeOrder_excessRefundNetShortfall_collectsDifferenceThenCloses() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        o.setRefundedCents(300);
        store.put(chargeKey(1000), chargeRow(1000));
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(o));
        stubCapture(0);
        OrderPaymentService s = buildService(true);

        s.chargeOrder(o);

        // A2 残留1（2027-01-02 复审）：差额键带轮次因子（累计已退 300 ⇒ :F300），第二轮退了再补不再撞同键
        PaymentOperation diff = store.get(chargeKey(300) + ":F300");
        assertTrue(diff != null && "COMPLETED".equals(diff.getStatus()) && diff.getAmountCents() == 300,
                "差额补收 300 必须落独立键流水（带轮次因子）：" + store.keySet());
        assertEquals(1300, s.chargedCompletedCents(ORDER_ID), "流水毛额 1000 + 300");
        assertEquals(1000, s.effectivePaidNetCents(o), "毛额 1300 − 订单列已退 300 = 1000 = 应付");
        assertEquals(0, s.unpaidCents(o), "未收归 0");

        // 收口后重放：COMPLETED 短路，不再扣（不重复扣）
        int before = store.size();
        s.chargeOrder(o);
        assertEquals(before, store.size(), "净额已足后重放不得再落新流水");
        assertEquals(OrderPaymentService.ChargeLeg.COMPLETED, s.resolveChargePlan(o, null).leg());
    }

    /** A2：净额已足（未退款）时 chargeOrder 走 COMPLETED 短路，不新增流水（不重复扣）。 */
    @Test
    void chargeOrder_excessRefundNetSufficient_noDoubleCharge() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        store.put(chargeKey(1000), chargeRow(1000));
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(o));
        stubCapture(0);
        OrderPaymentService s = buildService(true);

        int before = store.size();
        s.chargeOrder(o);

        assertEquals(before, store.size(), "净额已足：COMPLETED 短路，不重复扣");
        assertEquals(1000, s.chargedCompletedCents(ORDER_ID));
    }

    // ── A1（2027-01-02 复审）：混合未物化基数单**扣款前**拦截（一分未扣 + HIGH 卡）─────────────

    /**
     * A1：历史已付 400 / 应付 1000 / 无 HISTORICAL_BASE ⇒ resolveChargePlan 直接 409 + HIGH 卡，
     * 一分未扣（store 无任何流水）。
     */
    @Test
    void resolveChargePlan_unmaterializedBase_blocksBeforeCharge_reportsHigh() {
        CabinetOrder hist = order();
        hist.setTotalAmountCents(1000);
        hist.setPaidAmountCents(400);
        OpsExceptionService ops = org.mockito.Mockito.mock(OpsExceptionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "opsExceptionService", ops);

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.resolveChargePlan(hist, null));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        org.mockito.Mockito.verify(ops).reportHighIndependent(
                eq("CHARGE_BLOCKED_UNMAT_BASE"), any(), any(), any(),
                org.mockito.ArgumentMatchers.contains("未物化基数"));
        assertTrue(store.isEmpty(), "扣款前拦截：一分未扣（无任何流水）");
    }

    /** A1：chargeOrder 同样在扣款前拦截（不经 prepare 的直接扣款入口也挡）。 */
    @Test
    void chargeOrder_unmaterializedBase_blockedBeforeCharge_noMoneyMoves() {
        CabinetOrder hist = order();
        hist.setTotalAmountCents(1000);
        hist.setPaidAmountCents(400);
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(hist));
        stubCapture(0);

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.chargeOrder(hist));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(store.isEmpty(), "扣款前拦截：一分未扣");
        org.mockito.Mockito.verify(balanceLedgerService, org.mockito.Mockito.never())
                .change(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    /**
     * A1：人工核验并物化基数（HISTORICAL_BASE 400 标记行）后，补缴 600 能扣、能收口
     * （独立来源毛额 = 流水 600 + 基数 400 = 1000 ≥ 应付），且同键重放不重复扣。
     */
    @Test
    void chargeOrder_afterBaseMaterialized_collectsDifferenceAndCloses() {
        CabinetOrder hist = order();
        hist.setTotalAmountCents(1000);
        hist.setPaidAmountCents(400);
        store.put("HISTORICAL_BASE:" + ORDER_ID, historicalBaseRow(400));
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(hist));
        stubCapture(0);

        service.chargeOrder(hist);

        PaymentOperation charged = store.get(chargeKey(1000));
        assertTrue(charged != null && charged.getAmountCents() == 600,
                "物化基数后补缴差额 600：" + store.keySet());
        service.freezePaidAmount(hist);
        assertEquals(1000, service.independentGrossReceivedCents(ORDER_ID), "独立来源毛额 600 + 400 = 1000");
        assertEquals(1000, service.effectivePaidNetCents(hist), "有效实收 1000 = 应付");
        assertEquals(0, service.unpaidCents(hist), "未收归 0 ⇒ finalize 可收口");

        // 同幂等键重放：COMPLETED 短路，不重复扣
        int before = store.size();
        service.chargeOrder(hist);
        assertEquals(before, store.size(), "重放不得再扣");
    }

    private String chargeKey(int amountCents) {
        return "CHARGE:S:" + SESSION_ID + ":" + amountCents;
    }

    private PaymentOperation chargeRow(int amountCents) {
        PaymentOperation op = new PaymentOperation();
        op.setOperationId("OP-CHARGE-" + amountCents);
        op.setOrderId(ORDER_ID);
        op.setOperationType("CHARGE");
        op.setAmountCents(amountCents);
        op.setChannel(PayChannels.BALANCE);
        op.setStatus("COMPLETED");
        op.setIdempotencyKey(chargeKey(amountCents));
        op.setUserId(USER_ID);
        return op;
    }

    private PaymentOperation historicalBaseRow(int amountCents) {
        PaymentOperation op = new PaymentOperation();
        op.setOperationId("OP-HBASE-" + amountCents);
        op.setOrderId(ORDER_ID);
        op.setOperationType("HISTORICAL_BASE");
        op.setAmountCents(amountCents);
        op.setChannel("HISTORICAL");
        op.setStatus("COMPLETED");
        op.setIdempotencyKey("HISTORICAL_BASE:" + ORDER_ID);
        op.setUserId(USER_ID);
        return op;
    }

    // ── A1 残留1（2027-01-02 复审）：争议差额扣款（ADJUST_CHARGE）也要在扣款前拦未物化基数 ──

    /**
     * A1 残留1：未物化基数单（paid 400 / 无流水无 HISTORICAL_BASE）争议改单加价 ——
     * prepareAdjustCharge 在**扣款前**拦截（409 + HIGH），一分未扣（store 无 ADJUST_CHARGE 行）。
     */
    @Test
    void prepareAdjustCharge_unmaterializedBase_blocksBeforeCharge_reportsHigh() {
        CabinetOrder hist = order();
        hist.setTotalAmountCents(1600);
        hist.setPaidAmountCents(400);
        OpsExceptionService ops = org.mockito.Mockito.mock(OpsExceptionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "opsExceptionService", ops);
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(hist));

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.prepareAdjustCharge(ORDER_ID, 1200));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        org.mockito.Mockito.verify(ops).reportHighIndependent(
                eq("CHARGE_BLOCKED_UNMAT_BASE"), any(), any(), any(),
                org.mockito.ArgumentMatchers.contains("未物化基数"));
        assertTrue(store.isEmpty(), "扣款前拦截：一分未扣（无 ADJUST_CHARGE 流水）");
        org.mockito.Mockito.verify(balanceLedgerService, org.mockito.Mockito.never())
                .change(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    /**
     * A1 残留1：物化基数（HISTORICAL_BASE 400）后，同一争议差额 1200 可扣、可收口；
     * 同键重放 skipped 不重复扣。
     */
    @Test
    void prepareAdjustCharge_afterBaseMaterialized_chargesAdjustAndReplaySkips() {
        CabinetOrder hist = order();
        hist.setTotalAmountCents(1600);
        hist.setPaidAmountCents(400);
        store.put("HISTORICAL_BASE:" + ORDER_ID, historicalBaseRow(400));
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(hist));

        OrderPaymentService.AdjustChargePrep prep = service.prepareAdjustCharge(ORDER_ID, 1200);

        assertFalse(prep.skipped(), "物化基数后不拦");
        PaymentOperation adj = store.get("ADJUST_CHARGE:" + ORDER_ID + ":1200");
        assertTrue(adj != null && adj.getAmountCents() == 1200
                        && "ADJUST_CHARGE".equals(adj.getOperationType()),
                "应落 ADJUST_CHARGE 1200 流水：" + store.keySet());
        assertEquals(1600, service.independentGrossReceivedCents(ORDER_ID), "独立毛额 1200 + 基数 400");
        assertEquals(0, service.unpaidCents(hist), "有效实收 1600 = 应付 ⇒ 未收 0");

        // 同键重放：skipped，不重复扣
        OrderPaymentService.AdjustChargePrep again = service.prepareAdjustCharge(ORDER_ID, 1200);
        assertTrue(again.skipped(), "同键重放 skipped");
        org.mockito.Mockito.verify(balanceLedgerService, org.mockito.Mockito.times(1))
                .change(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }
    // ── A2 残留1（2027-01-02 复审）：差额键第二轮碰撞（轮次因子）──

    /**
     * 残留1：同一单多轮「全额 → 退款 → 差额补收」——退 300 后补 300（键 …:300:F300），
     * 再退 300 后**又差 300**：第二轮必须换轮次键（…:300:F600），不得撞第一轮已完成的键
     * （旧实现同键 ⇒ 余额腿 replay 短路一分不扣 / 渠道腿同键静默不记账，finalize 永久 409）。
     */
    @Test
    void chargeOrder_secondRoundRefund_usesNewRoundKey_andCollectsAgain() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        o.setRefundedCents(300);
        store.put(chargeKey(1000), chargeRow(1000));
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(o));
        stubCapture(0);
        OrderPaymentService s = buildService(true);

        // 第一轮差额 300
        s.chargeOrder(o);
        assertTrue(store.containsKey(chargeKey(300) + ":F300"), "第一轮差额键带 :F300：" + store.keySet());
        assertEquals(1000, s.effectivePaidNetCents(o));

        // 第二轮：再退 300（累计已退 600）⇒ 有效 700 ⇒ 差额仍 300
        o.setRefundedCents(600);
        s.chargeOrder(o);

        PaymentOperation second = store.get(chargeKey(300) + ":F600");
        assertTrue(second != null && second.getAmountCents() == 300
                        && "COMPLETED".equals(second.getStatus()),
                "第二轮差额 300 必须落新轮次键（不再被第一轮键 replay 短路）：" + store.keySet());
        assertEquals(1600, s.chargedCompletedCents(ORDER_ID), "毛额 1000 + 300 + 300");
        assertEquals(1000, s.effectivePaidNetCents(o), "1600 - 600 = 1000 = 应付");

        // 同轮重放：净额已足 ⇒ COMPLETED 短路不重复扣
        int before = store.size();
        s.chargeOrder(o);
        assertEquals(before, store.size(), "第二轮收口后重放不得再扣");
        assertEquals(OrderPaymentService.ChargeLeg.COMPLETED, s.resolveChargePlan(o, null).leg());
    }

    /**
     * 残留1 渠道腿形态：第二轮差额走渠道（显式选微信）——渠道侧按差额提交，流水键是新轮次键，
     * 不会因第一轮键已存在而「钱扣了账没记」。
     */
    @Test
    void chargeOrder_secondRoundRefund_channelLegBooksWithNewRoundKey() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        o.setRefundedCents(300);
        store.put(chargeKey(1000), chargeRow(1000));
        store.put(chargeKey(300) + ":F300", chargeRowWithKey(300, chargeKey(300) + ":F300"));
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(o));
        UserInfo user = new UserInfo();
        user.setUserId(USER_ID);
        user.setPayscoreEnabled(true);
        user.setPayscoreContractId("PSC-INV-1");
        lenient().when(userInfoRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        int[] remote = new int[1];
        lenient().when(payScoreService.chargeExplicit(any(), anyString(), anyInt(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    remote[0] = inv.getArgument(2, Integer.class);
                    return new PayScoreService.ChargeResult(PayChannels.WECHAT, "TXN-R2");
                });
        OrderPaymentService s = buildService(false);

        // 第二轮：已退 600（毛额 1300 - 600 = 700）⇒ 差 300
        o.setRefundedCents(600);

        s.chargeOrder(o, PayChannels.WECHAT);

        assertEquals(300, remote[0], "渠道侧按差额 300 扣");
        PaymentOperation booked = store.get(chargeKey(300) + ":F600");
        assertTrue(booked != null && booked.getAmountCents() == 300 && "TXN-R2".equals(booked.getGatewayTradeNo()),
                "渠道腿流水必须落新轮次键（旧键已占会静默不记账）：" + store.keySet());
        assertEquals(1600, s.chargedCompletedCents(ORDER_ID));
    }

    // ── A2 残留2（2027-01-02 复审）：对账补记与 CHARGE_PENDING 痕迹对齐差额键 ──

    /** 残留2：差额渠道扣款结果未知 → 对账查单 SUCCESS 补记，必须落差额键（不再被全额键静默跳过）。 */
    @Test
    void recordReconciledCharge_excessRefund_differenceRoundBooksWithRoundKey() {
        CabinetOrder o = order();
        o.setTotalAmountCents(1000);
        o.setRefundedCents(300);
        store.put(chargeKey(1000), chargeRow(1000));
        OrderPaymentService s = buildService(false);

        s.recordReconciledCharge(o, 1000, "WECHAT", 300, "TXN-DIFF");

        PaymentOperation booked = store.get(chargeKey(300) + ":F300");
        assertTrue(booked != null && booked.getAmountCents() == 300
                        && "COMPLETED".equals(booked.getStatus()) && "TXN-DIFF".equals(booked.getGatewayTradeNo()),
                "对账补记必须落差额键（旧实现用全额键已存在静默跳过）：" + store.keySet());
        assertEquals(1000, s.effectivePaidNetCents(o), "毛额 1300 - 已退 300 = 1000 = 应付");
        assertEquals(OrderPaymentService.ChargeLeg.COMPLETED, s.resolveChargePlan(o, null).leg(),
                "补记后净额已足 ⇒ 收口为 COMPLETED（不再每轮重试 finalize 409）");
        assertEquals("WECHAT", o.getPayChannel());
        assertEquals("TXN-DIFF", o.getPayTradeNo());

        // 重复对账：同键已存在，不再新增
        int before = store.size();
        s.recordReconciledCharge(o, 1000, "WECHAT", 300, "TXN-DIFF");
        assertEquals(before, store.size(), "重复对账补记幂等");
    }

    /** 残留2：第二轮差额（已退 300）的 CHARGE_PENDING 痕迹必须落新轮次键，且能被 hasChargePending 看见。 */
    @Test
    void recordChargePending_secondRoundTraceUsesRoundKey_visibleAndFinalizable() {
        OrderPaymentService s = buildService(false);
        s.recordChargePending(order(), "wechat", TOTAL);
        PaymentOperation first = store.get("CHARGE:PENDING:" + ORDER_ID);
        assertTrue(first != null && "CHARGE_PENDING".equals(first.getStatus()), "首轮痕迹落基键");
        s.finalizeChargePending(ORDER_ID, "TN-1");
        assertEquals("FINALIZED", store.get("CHARGE:PENDING:" + ORDER_ID).getStatus());

        // 第二轮（已退 300 的差额轮）：痕迹键带轮次因子，不再被「键已存在」挡住
        CabinetOrder round2 = order();
        round2.setRefundedCents(300);
        s.recordChargePending(round2, "wechat", 300);
        PaymentOperation second = store.get("CHARGE:PENDING:" + ORDER_ID + ":F300");
        assertTrue(second != null && "CHARGE_PENDING".equals(second.getStatus()) && second.getChargeCents() == 300,
                "第二轮差额痕迹必须落新轮次键：" + store.keySet());
        assertTrue(s.hasChargePending(ORDER_ID), "带轮次键的痕迹也要被 hasChargePending 看见");

        s.finalizeChargePending(ORDER_ID, "TN-2");
        assertEquals("FINALIZED", store.get("CHARGE:PENDING:" + ORDER_ID + ":F300").getStatus(),
                "带轮次键的痕迹也要能被 finalizeChargePending 收口");
        assertFalse(s.hasChargePending(ORDER_ID));
    }

    // ── A2 残留3（2027-01-02 复审）：session 短路加净额检查 ──

    private PaymentOperation chargeRowWithKey(int amountCents, String key) {
        PaymentOperation op = chargeRow(amountCents);
        op.setOperationId("OP-CHARGE-" + key);
        op.setIdempotencyKey(key);
        return op;
    }

    /** 旧单（同 session，session 幂等键命中的 CHARGE 流水挂旧 orderId）。 */
    private CabinetOrder oldSessionOrder(int total, int paid, boolean inRepo) {
        CabinetOrder old = new CabinetOrder();
        old.setOrderId("O-OLD");
        old.setSessionId(SESSION_ID);
        old.setUserId(USER_ID);
        old.setTotalAmountCents(total);
        old.setPaidAmountCents(paid);
        if (inRepo) {
            when(cabinetOrderRepository.findById("O-OLD")).thenReturn(Optional.of(old));
        }
        return old;
    }

    /**
     * 残留3：同 session 换 orderId 重试，旧单「全额后已退 300」（净额 700 < 1000）——
     * 不得短路成 COMPLETED（旧实现无条件 return true ⇒ 差额永不补收、结算直接冻结分账），
     * 必须走差额补收 300。
     */
    @Test
    void sessionRetry_excessRefund_doesNotShortCircuit_collectsDifference() {
        CabinetOrder retry = order();
        retry.setTotalAmountCents(1000);
        PaymentOperation oldCharge = chargeRow(1000);
        oldCharge.setOrderId("O-OLD");
        oldCharge.setOperationId("OP-CHARGE-OLD");
        store.put(chargeKey(1000), oldCharge);
        PaymentOperation oldRefund = new PaymentOperation();
        oldRefund.setOperationId("OP-REFUND-OLD");
        oldRefund.setOrderId("O-OLD");
        oldRefund.setOperationType("REFUND");
        oldRefund.setAmountCents(300);
        oldRefund.setStatus("COMPLETED");
        oldRefund.setIdempotencyKey("REFUND:O-OLD:300");
        store.put(oldRefund.getIdempotencyKey(), oldRefund);
        oldSessionOrder(1000, 1000, true);
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(retry));
        stubCapture(0);
        OrderPaymentService s = buildService(true);

        assertNotEquals(OrderPaymentService.ChargeLeg.COMPLETED, s.resolveChargePlan(retry, null).leg(),
                "旧单净额 700 < 应付 1000 ⇒ 不得短路成 COMPLETED");

        s.chargeOrder(retry);

        PaymentOperation diff = store.get(chargeKey(300) + ":F300");
        assertTrue(diff != null && diff.getAmountCents() == 300, "必须补收差额 300：" + store.keySet());
        assertEquals(1000, s.sessionIndependentNetReceivedCents(retry), "session 独立净实收 = 700 + 300 = 1000");
    }

    /** 残留3：同 session 换 orderId 重试，旧单**部分补缴 600** —— 走差额 400，不按全额重扣。 */
    @Test
    void sessionRetry_partialPaid_collectsDifferenceOnly() {
        CabinetOrder retry = order();
        retry.setTotalAmountCents(1000);
        PaymentOperation oldCharge = chargeRow(600);
        oldCharge.setOrderId("O-OLD");
        oldCharge.setOperationId("OP-CHARGE-OLD-600");
        store.put(chargeKey(1000), oldCharge);
        oldSessionOrder(1000, 600, true);
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(retry));
        stubCapture(0);
        OrderPaymentService s = buildService(true);

        assertNotEquals(OrderPaymentService.ChargeLeg.COMPLETED, s.resolveChargePlan(retry, null).leg(),
                "旧单只付 600 < 1000 ⇒ 不得短路");

        s.chargeOrder(retry);

        PaymentOperation diff = store.get(chargeKey(400));
        assertTrue(diff != null && diff.getAmountCents() == 400,
                "只补差额 400（旧单已付 600）：" + store.keySet());
        assertEquals(1000, s.chargedCompletedCents("O-OLD") + s.chargedCompletedCents(ORDER_ID),
                "旧单 600 + 差额 400 = 1000");
        assertEquals(1000, s.sessionIndependentNetReceivedCents(retry));
    }

    /** 残留3：同 session 换 orderId 重试，旧单净额已足（1000）—— 仍短路不双扣。 */
    @Test
    void sessionRetry_netSufficient_stillShortCircuits_noDoubleCharge() {
        CabinetOrder retry = order();
        retry.setTotalAmountCents(1000);
        PaymentOperation oldCharge = chargeRow(1000);
        oldCharge.setOrderId("O-OLD");
        oldCharge.setOperationId("OP-CHARGE-OLD");
        store.put(chargeKey(1000), oldCharge);
        oldSessionOrder(1000, 1000, true);
        when(cabinetOrderRepository.findByIdForUpdate(ORDER_ID)).thenReturn(Optional.of(retry));
        stubCapture(0);
        OrderPaymentService s = buildService(true);

        assertEquals(OrderPaymentService.ChargeLeg.COMPLETED, s.resolveChargePlan(retry, null).leg(),
                "旧单净额 1000 ≥ 应付 ⇒ 短路 COMPLETED");

        int before = store.size();
        s.chargeOrder(retry);
        assertEquals(before, store.size(), "净额已足：不得再扣（不双扣）");
    }
}

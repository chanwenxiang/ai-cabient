package com.aicabinet.trade.service;

import com.aicabinet.trade.config.CheckoutProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.payment.AlipayPayClient;
import com.aicabinet.trade.payment.WeChatPayClient;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderPaymentIdempotencyTest {

    @Mock UserInfoMapper userInfoRepository;
    @Mock BalanceLedgerService balanceLedgerService;
    @Mock PayScoreService payScoreService;
    @Mock WeChatPayClient weChatPayClient;
    @Mock AlipayPayClient alipayPayClient;
    @Mock PaymentOperationMapper paymentOperationRepository;
    @Mock CabinetOrderMapper cabinetOrderRepository;
    @Mock DistributedLockService distributedLockService;
    @Mock com.aicabinet.trade.mapper.ShoppingSessionMapper sessionRepository;
    @Mock MemberService memberService;

    private OrderPaymentService service;

    @BeforeEach
    void setUp() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(true),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void duplicateRefund_skipsSecondLedgerChange() {
        CabinetOrder order = order("O-REF-1", 10001L, 800, "BALANCE");
        stubOrderLock(order);
        stubNetCharged("O-REF-1", 800);
        PaymentOperation completed = new PaymentOperation();
        completed.setStatus("COMPLETED");
        when(paymentOperationRepository.findByIdempotencyKey(anyString()))
                .thenReturn(Optional.of(completed));

        service.refundOrder(order, 300, "dispute waive");
        service.refundOrder(order, 300, "dispute waive");

        verifyNoMoreInteractions(balanceLedgerService);
    }

    @Test
    void duplicateCharge_skipsSecondLedgerChange() {
        CabinetOrder order = order("O-CHG-1", 10001L, 500, "BALANCE");
        stubOrderLock(order);
        PaymentOperation completed = new PaymentOperation();
        completed.setStatus("COMPLETED");
        completed.setChannel("BALANCE");
        completed.setOrderId("O-CHG-1");
        when(paymentOperationRepository.findByIdempotencyKey("CHARGE:O-CHG-1:500"))
                .thenReturn(Optional.of(completed));
        // A2（2027-01-02）：COMPLETED 腿看净额（有效实收单源）——本单流水毛额 500 ≥ 应付 500
        when(paymentOperationRepository.chargedCompletedCents("O-CHG-1")).thenReturn(500);

        service.chargeOrder(order);
        service.chargeOrder(order);

        verifyNoMoreInteractions(balanceLedgerService);
    }

    @Test
    void firstRefund_writesLedgerOnce() {
        CabinetOrder order = order("O-REF-2", 10001L, 800, "BALANCE");
        stubOrderLock(order);
        stubNetCharged("O-REF-2", 800);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());

        service.refundOrder(order, 200, "duplicate test");

        verify(balanceLedgerService, times(1)).change(
                eq(10001L), eq(200), eq("REFUND"), eq("O-REF-2"), any(), eq("duplicate test"));
    }

    /**
     * 积分扣回的幂等键必须**就是**本次退款的 payment 幂等键。
     * MemberService 按 (member, ORDER_REFUND, orderId+":"+refundKey) 去重 ⇒ 键形一旦与支付层脱钩，
     * 「同单同额、不同行集」的两笔合法退款就会共用一个键，第二笔的积分永不扣回。
     */
    @Test
    void pointsClawback_usesThisRefundsIdempotencyKey() {
        CabinetOrder order = order("O-REF-K1", 10001L, 800, "BALANCE");
        stubOrderLock(order);
        stubNetCharged("O-REF-K1", 800);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());

        service.refundOrder(order, 200, "行退一轮");

        verify(memberService).clawbackPointsOnRefund(10001L, 200, "O-REF-K1", "REFUND:O-REF-K1:200");
    }

    /** AU-175 的按行退款传「订单+金额+行集指纹」键 ⇒ 两笔同额退款的扣回键也必须不同。 */
    @Test
    void pointsClawback_twoLineRefundsWithSameAmount_getDistinctKeys() {
        CabinetOrder order = order("O-REF-K2", 10001L, 800, "BALANCE");
        stubOrderLock(order);
        stubNetCharged("O-REF-K2", 800);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        String keyA = "REFUND:O-REF-K2:200:LINES-A";
        String keyB = "REFUND:O-REF-K2:200:LINES-B";

        service.refundOrder(order, 200, "行退甲", keyA);
        service.refundOrder(order, 200, "行退乙", keyB);

        verify(memberService).clawbackPointsOnRefund(10001L, 200, "O-REF-K2", keyA);
        verify(memberService).clawbackPointsOnRefund(10001L, 200, "O-REF-K2", keyB);
    }

    /** 退款在支付层被判重放（钱没退）⇒ 绝不扣回积分，否则「分扣了、钱没退」。 */
    @Test
    void pointsClawback_skippedReplay_doesNotClawback() {
        CabinetOrder order = order("O-REF-K3", 10001L, 800, "BALANCE");
        stubOrderLock(order);
        stubNetCharged("O-REF-K3", 800);
        PaymentOperation completed = new PaymentOperation();
        completed.setStatus("COMPLETED");
        when(paymentOperationRepository.findByIdempotencyKey(anyString())).thenReturn(Optional.of(completed));

        service.refundOrder(order, 300, "dispute waive");

        verifyNoInteractions(memberService);
    }

    @Test
    void mockWeChatRefund_creditsWalletLedger() {
        CabinetOrder order = order("O-WX-REF", 10001L, 500, "WECHAT");
        stubOrderLock(order);
        stubNetCharged("O-WX-REF", 500);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());

        service.refundOrder(order, 500, "dispute waive");

        verify(balanceLedgerService, times(1)).change(
                eq(10001L), eq(500), eq("REFUND"), eq("O-WX-REF"),
                org.mockito.ArgumentMatchers.startsWith("REFUND:O-WX-REF:"),
                org.mockito.ArgumentMatchers.contains("模拟支付退回余额"));
        verify(paymentOperationRepository, times(1)).save(any(PaymentOperation.class));
    }

    @Test
    void mockAlipayRefund_creditsWalletLedger() {
        CabinetOrder order = order("O-ALI-REF", 10001L, 300, "ALIPAY");
        stubOrderLock(order);
        stubNetCharged("O-ALI-REF", 300);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(alipayPayClient.isConfigured()).thenReturn(false);

        service.refundOrder(order, 300, "dispute waive");

        verify(balanceLedgerService, times(1)).change(
                eq(10001L), eq(300), eq("REFUND"), eq("O-ALI-REF"),
                org.mockito.ArgumentMatchers.startsWith("REFUND:O-ALI-REF:"),
                org.mockito.ArgumentMatchers.contains("模拟支付退回余额"));
        verify(paymentOperationRepository, times(1)).save(any(PaymentOperation.class));
    }

    @Test
    void wechatRefundWithoutGatewayOrMock_rejectsInsteadOfWalletCredit() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(false),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        CabinetOrder order = order("O-WX-PROD", 10001L, 500, "WECHAT");
        stubOrderLock(order);
        stubNetCharged("O-WX-PROD", 500);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.refundOrder(order, 500, "dispute waive"));

        verifyNoMoreInteractions(balanceLedgerService);
    }

    @Test
    void alipayRefundWithoutGatewayOrMock_rejectsInsteadOfWalletCredit() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(false),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        CabinetOrder order = order("O-ALI-PROD", 10001L, 300, "ALIPAY");
        stubOrderLock(order);
        stubNetCharged("O-ALI-PROD", 300);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(alipayPayClient.isConfigured()).thenReturn(false);

        assertThrows(ResponseStatusException.class,
                () -> service.refundOrder(order, 300, "dispute waive"));

        verifyNoMoreInteractions(balanceLedgerService);
    }

    @Test
    void wechatRefundConfiguredWithoutPayTradeNo_rejectsInsteadOfMockCredit() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(true, "app", "mch", "notify", "v3key", "serial", "key", "cert", true),
                new SecurityProperties(true),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        CabinetOrder order = order("O-WX-NOTXN", 10001L, 500, "WECHAT");
        stubOrderLock(order);
        order.setPayTradeNo(null);
        stubNetCharged("O-WX-NOTXN", 500);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.refundOrder(order, 500, "dispute waive"));

        verifyNoMoreInteractions(balanceLedgerService);
        verifyNoMoreInteractions(weChatPayClient);
    }

    @Test
    void alipayRefundConfiguredWithoutPayTradeNo_rejectsInsteadOfMockCredit() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(true),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(alipayPayClient.isConfigured()).thenReturn(true);
        CabinetOrder order = order("O-ALI-NOTXN", 10001L, 300, "ALIPAY");
        stubOrderLock(order);
        order.setPayTradeNo(null);
        stubNetCharged("O-ALI-NOTXN", 300);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.refundOrder(order, 300, "dispute waive"));

        verify(alipayPayClient, never()).refund(anyString(), anyString(), anyInt(), anyString());
        verifyNoMoreInteractions(balanceLedgerService);
    }

    @Test
    void wechatRefundConfigured_backfillsPayTradeNoFromChargeOperation() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(true, "app", "mch", "notify", "v3key", "serial", "key", "cert", true),
                new SecurityProperties(false),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        CabinetOrder order = order("O-WX-BACKFILL", 10001L, 500, "WECHAT");
        stubOrderLock(order);
        order.setPayTradeNo(null);
        stubNetCharged("O-WX-BACKFILL", 500);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        // P1-1（2026-12-05）：渠道响应必须**明确 SUCCESS** 才算退款成功。
        // 原夹具没 stub createRefund ⇒ Mockito 默认返回 null ⇒ weChatRefundStatus(null)="UNKNOWN"，
        // 而旧实现把 UNKNOWN 也当已退记账，这两条用例才能通过 —— 等于用「缺陷形态」当「成功夹具」。
        when(weChatPayClient.createRefund(anyString(), anyString(), anyInt(), anyInt(), anyString()))
                .thenReturn(successRefundResponse());
        when(paymentOperationRepository.findLatestGatewayTradeNoForCharge("O-WX-BACKFILL", "WECHAT"))
                .thenReturn(Optional.of("WX-LEGACY-TXN"));
        when(cabinetOrderRepository.backfillPayTradeNoIfAbsent("O-WX-BACKFILL", "WX-LEGACY-TXN")).thenReturn(1);
        PaymentOperation charge = new PaymentOperation();
        charge.setAmountCents(500);
        charge.setOperationType("CHARGE");
        charge.setChannel("WECHAT");
        // MA-161：退款上限的取数口径换成「按渠道的 COMPLETED 流水分解」，不再跨渠道求和
        when(paymentOperationRepository.findCompletedPaymentOpsByOrderId("O-WX-BACKFILL"))
                .thenReturn(List.of(charge));

        service.refundOrder(order, 500, "dispute waive");

        assertEquals("WX-LEGACY-TXN", order.getPayTradeNo());
        verify(cabinetOrderRepository).backfillPayTradeNoIfAbsent("O-WX-BACKFILL", "WX-LEGACY-TXN");
        verify(weChatPayClient, times(1)).createRefund(
                eq("O-WX-BACKFILL"), anyString(), eq(500), eq(500), anyString());
        verifyNoMoreInteractions(balanceLedgerService);
    }

    /**
     * 🔴 P1-1 回归钉：渠道 2xx 但响应体**缺 status** ⇒ 不得记已退。
     *
     * <p>缺陷形态：{@code weChatRefundStatus} 对空响应返回 {@code UNKNOWN}，
     * 而旧实现只排除 {@code ABNORMAL}/{@code PROCESSING}，UNKNOWN 落到
     * {@code recordOperation(REFUND, COMPLETED)} + 累加 {@code refundedCents} + 发成功通知
     * + 清查单痕迹 ⇒ <b>钱可能没退、账已退</b>，且痕迹被 FINALIZED 后巡检捞不到。
     *
     * <p>修后：UNKNOWN 落 {@code REFUND_PROCESSING} 痕迹（标签写明真实渠道值）+ 告警 +
     * 抛 409 让调用方中止，**累计退款额不动**。
     */
    @Test
    void refund_unknownChannelStatus_doesNotRecordRefund() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(true, "app", "mch", "notify", "v3key", "serial", "key", "cert", true),
                new SecurityProperties(false),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        CabinetOrder order = order("O-WX-UNKNOWN", 10001L, 500, "WECHAT");
        order.setPayTradeNo("WX-TXN-U");
        stubOrderLock(order);
        stubNetCharged("O-WX-UNKNOWN", 500);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(paymentOperationRepository.findCompletedPaymentOpsByOrderId("O-WX-UNKNOWN"))
                .thenReturn(List.of(chargeOp("WECHAT", 500)));
        // 2xx 但响应体没有 status 字段（网关替换/截断、或渠道返回未识别值）
        when(weChatPayClient.createRefund(anyString(), anyString(), anyInt(), anyInt(), anyString()))
                .thenReturn(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode());

        var ex = assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.refundOrder(order, 500, "unknown status"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(0, order.getRefundedCents(),
                "渠道状态 UNKNOWN 不得记已退（P1-1：钱可能没退）");
    }

    @Test
    void alipayRefundConfigured_backfillsPayTradeNoFromChargeOperation() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(false),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(alipayPayClient.isConfigured()).thenReturn(true);
        CabinetOrder order = order("O-ALI-BACKFILL", 10001L, 300, "ALIPAY");
        stubOrderLock(order);
        order.setPayTradeNo(null);
        stubNetCharged("O-ALI-BACKFILL", 300);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(paymentOperationRepository.findLatestGatewayTradeNoForCharge("O-ALI-BACKFILL", "ALIPAY"))
                .thenReturn(Optional.of("ALI-LEGACY-TXN"));
        when(cabinetOrderRepository.backfillPayTradeNoIfAbsent("O-ALI-BACKFILL", "ALI-LEGACY-TXN")).thenReturn(1);

        service.refundOrder(order, 300, "dispute waive");

        assertEquals("ALI-LEGACY-TXN", order.getPayTradeNo());
        verify(cabinetOrderRepository).backfillPayTradeNoIfAbsent("O-ALI-BACKFILL", "ALI-LEGACY-TXN");
        verify(alipayPayClient, times(1)).refund(eq("O-ALI-BACKFILL"), anyString(), eq(300), anyString());
        verifyNoMoreInteractions(balanceLedgerService);
    }

    /**
     * MA-161 端到端拆腿：组合单（钱包冲抵 600 + 微信实收 400）全额退 1000。
     *
     * <p>修前形态：整笔 1000 压给只收 400 的微信交易 ⇒ 网关拒（显式失败），钱包那 600 永远不退。
     * 这里同时钉住三件事：①渠道腿金额与上限都只到 400；②余额腿在钱包侧入账 600；
     * ③订单累计退款额推进到 1000（腿合计 == 退款额，四层对账的第一层）。</p>
     */
    @Test
    void comboRefund_splitsChannelLegAtActualChargeAndWalletLegForTheRest() {
        service = new OrderPaymentService(
                userInfoRepository,
                payScoreService,
                weChatPayClient,
                alipayPayClient,
                new WeChatPayProperties(true, "app", "mch", "notify", "v3key", "serial", "key", "cert", true),
                new SecurityProperties(false),
                paymentOperationRepository,
                cabinetOrderRepository,
                distributedLockService,
                balanceLedgerService,
                new CheckoutProperties(true, 2000),
                sessionRepository,
                null,
                null,
                null,
                null,
                null,
                memberService,
                null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);

        CabinetOrder order = order("O-COMBO-LEG", 10001L, 1000, "WECHAT");
        order.setPayTradeNo("WX-TXN-1");
        stubOrderLock(order);
        stubNetCharged("O-COMBO-LEG", 1000);
        // 幂等键的金额段取「请求额与毛实扣的较小者」（MA-161 A2 重试稳定性），与净额同源
        // P1-1：同上 —— 必须明确 SUCCESS，不能靠「null 响应被当已退」通过
        when(weChatPayClient.createRefund(anyString(), anyString(), anyInt(), anyInt(), anyString()))
                .thenReturn(successRefundResponse());
        when(paymentOperationRepository.chargedCompletedCents("O-COMBO-LEG")).thenReturn(1000);
        when(paymentOperationRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(paymentOperationRepository.findCompletedPaymentOpsByOrderId("O-COMBO-LEG"))
                .thenReturn(List.of(
                        chargeOp("WECHAT", 400),
                        chargeOp("BALANCE", 600)));

        service.refundOrder(order, 1000, "combo full refund");

        verify(weChatPayClient).createRefund(
                eq("O-COMBO-LEG"), anyString(), eq(400), eq(400), anyString());
        verify(balanceLedgerService).change(eq(10001L), eq(600), eq("REFUND"),
                eq("O-COMBO-LEG"), eq("REFUND:O-COMBO-LEG:1000:BALANCE"), any());
        assertEquals(1000, order.getRefundedCents(),
                "两腿都必须计入订单累计退款额，否则下一次退款会以为还能退 1000");
    }

    private static PaymentOperation chargeOp(String channel, int cents) {
        PaymentOperation op = new PaymentOperation();
        op.setChannel(channel);
        op.setAmountCents(cents);
        op.setOperationType("BALANCE".equals(channel) ? "PREAUTH_CAPTURE" : "CHARGE");
        return op;
    }

    private void stubNetCharged(String orderId, int cents) {
        when(paymentOperationRepository.netCompletedCents(orderId)).thenReturn(cents);
    }

    /**
     * F6/J10：重试换了 orderId 也不能绕过幂等——同一 session 的新订单必须识别为已扣过。
     * 旧键含 orderId 时这里会第二次走余额腿，造成真双扣。
     */
    @Test
    void duplicateCharge_newOrderIdSameSession_skipsSecondLedgerChange() {
        CabinetOrder first = order("O-RETRY-1", 10001L, 500, "BALANCE");
        first.setSessionId("S-RETRY");
        CabinetOrder retry = order("O-RETRY-2", 10001L, 500, "BALANCE");
        retry.setSessionId("S-RETRY");
        stubOrderLock(first);
        stubOrderLock(retry);
        PaymentOperation completed = new PaymentOperation();
        completed.setStatus("COMPLETED");
        completed.setChannel("BALANCE");
        completed.setOrderId("O-RETRY-1");
        when(paymentOperationRepository.findByIdempotencyKey("CHARGE:S:S-RETRY:500"))
                .thenReturn(Optional.of(completed));
        // A2（2027-01-02）：首单流水毛额 500 ≥ 应付 500；重试单（换 orderId）按 session 幂等短路
        when(paymentOperationRepository.chargedCompletedCents("O-RETRY-1")).thenReturn(500);

        service.chargeOrder(first);
        service.chargeOrder(retry);

        verifyNoMoreInteractions(balanceLedgerService);
    }

    /** 历史单只有旧键：必须双读识别，否则老用户重试会被当新单再扣一次。 */
    @Test
    void duplicateCharge_legacyOrderIdKeyStillRecognized() {
        CabinetOrder legacy = order("O-LEGACY", 10001L, 700, "BALANCE");
        legacy.setSessionId("S-LEGACY");
        stubOrderLock(legacy);
        PaymentOperation completed = new PaymentOperation();
        completed.setStatus("COMPLETED");
        completed.setChannel("BALANCE");
        completed.setOrderId("O-LEGACY");
        when(paymentOperationRepository.findByIdempotencyKey("CHARGE:S:S-LEGACY:700"))
                .thenReturn(Optional.empty());
        when(paymentOperationRepository.findByIdempotencyKey("CHARGE:O-LEGACY:700"))
                .thenReturn(Optional.of(completed));
        when(paymentOperationRepository.chargedCompletedCents("O-LEGACY")).thenReturn(700);

        service.chargeOrder(legacy);
        service.chargeOrder(legacy);

        verifyNoMoreInteractions(balanceLedgerService);
    }

    private void stubOrderLock(CabinetOrder order) {
        when(distributedLockService.tryLock(OrderPaymentService.orderPaymentLockKey(order.getOrderId()), 60L, 5L))
                .thenReturn(true);
        when(cabinetOrderRepository.findByIdForUpdate(order.getOrderId())).thenReturn(Optional.of(order));
    }

    private CabinetOrder order(String orderId, long userId, int amountCents, String channel) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId(orderId);
        order.setUserId(userId);
        order.setTotalAmountCents(amountCents);
        order.setPayChannel(channel);
        return order;
    }

    /**
     * P1-1：渠道退款**明确成功**的响应体。
     *
     * <p>{@code OrderPaymentService.weChatRefundStatus} 只认 {@code status} 字段；
     * 缺失或未识别一律 {@code UNKNOWN}，而 P1-1 之后 UNKNOWN **不记账**。
     * 所以「退款成功」的用例必须显式给 SUCCESS —— 不能再依赖 Mockito 默认返回 null。
     */
    private static com.fasterxml.jackson.databind.JsonNode successRefundResponse() {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                .objectNode()
                .put("status", "SUCCESS");
    }
}

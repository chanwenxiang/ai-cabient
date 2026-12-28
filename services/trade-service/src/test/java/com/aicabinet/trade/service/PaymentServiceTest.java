package com.aicabinet.trade.service;

import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.payment.AlipayNotifyService;
import com.aicabinet.trade.payment.AlipayPayClient;
import com.aicabinet.trade.payment.WeChatPayClient;
import com.aicabinet.trade.payment.WeChatPayNotifyService;
import com.aicabinet.trade.payment.WeChatPayV3Signer;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock private RechargeOrderMapper rechargeOrderRepository;
    @Mock private UserInfoMapper userInfoRepository;
    @Mock private UserAccountMapper userAccountRepository;
    @Mock private WeChatPayClient weChatPayClient;
    @Mock private WeChatPayV3Signer v3Signer;
    @Mock private WeChatPayNotifyService notifyService;
    @Mock private AlipayPayClient alipayPayClient;
    @Mock private AlipayNotifyService alipayNotifyService;
    @Mock private BalanceLedgerService balanceLedgerService;
    @Mock private SystemConfigService systemConfigService;
    @Mock private NotificationService notificationService;
    @Mock private PayScoreService payScoreService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private PaymentOperationMapper paymentOperationRepository;
    @Mock private OpsAlertDispatcher opsAlertDispatcher;
    @Mock private MemberService memberService;

    private PaymentService paymentService;
    private WeChatPayProperties weChatPayProperties;
    private SecurityProperties securityProperties;
    private final java.util.List<PaymentOperation> savedOperations = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() {
        savedOperations.clear();
        lenient().doAnswer(invocation -> {
            PaymentOperation operation = invocation.getArgument(0);
            savedOperations.add(operation);
            return 1;
        }).when(paymentOperationRepository).save(any(PaymentOperation.class));
        lenient().when(paymentOperationRepository.findByIdempotencyKey(anyString()))
                .thenAnswer(invocation -> savedOperations.stream()
                        .filter(operation -> invocation.getArgument(0).equals(operation.getIdempotencyKey()))
                        .reduce((first, second) -> second));
        lenient().when(paymentOperationRepository.findByIdempotencyKeyForUpdate(anyString()))
                .thenAnswer(invocation -> savedOperations.stream()
                        .filter(operation -> invocation.getArgument(0).equals(operation.getIdempotencyKey()))
                        .reduce((first, second) -> second));
        lenient().when(paymentOperationRepository.updateRefundContextJson(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    savedOperations.stream()
                            .filter(operation -> invocation.getArgument(0).equals(operation.getOperationId()))
                            .reduce((first, second) -> second)
                            .ifPresent(operation -> operation.setRefundContextJson(invocation.getArgument(3)));
                    return 1;
                });
        lenient().when(paymentOperationRepository.finishProcessingRefund(anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    savedOperations.stream()
                            .filter(operation -> invocation.getArgument(0).equals(operation.getOperationId()))
                            .reduce((first, second) -> second)
                            .ifPresent(operation -> {
                                operation.setStatus(invocation.getArgument(3));
                                operation.setReason(invocation.getArgument(2));
                            });
                    return 1;
                });
        weChatPayProperties = new WeChatPayProperties(
                false, "", "", "", "", "", "", "", true);
        securityProperties = new SecurityProperties(true);
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        paymentService = new PaymentService(
                rechargeOrderRepository, userInfoRepository, userAccountRepository,
                weChatPayProperties, securityProperties,
                weChatPayClient, v3Signer, notifyService, alipayPayClient, alipayNotifyService,
                balanceLedgerService, systemConfigService, notificationService, payScoreService,
                distributedLockService, paymentOperationRepository, opsAlertDispatcher, memberService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "self", paymentService);
    }

    @Test
    void cancelRecharge_mockMode_marksCancelled() {
        RechargeOrder order = pendingOrder("R001", 10001L);
        when(rechargeOrderRepository.findByIdForUpdate("R001")).thenReturn(Optional.of(order));

        var dto = paymentService.cancelRecharge(10001L, "R001");

        assertEquals("CANCELLED", dto.status());
        assertEquals("CANCELLED", order.getStatus());
        verify(rechargeOrderRepository).save(order);
        verifyNoInteractions(weChatPayClient);
    }

    @Test
    void cancelRecharge_wrongUser_forbidden() {
        when(rechargeOrderRepository.findByIdForUpdate("R001")).thenReturn(Optional.of(pendingOrder("R001", 10001L)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.cancelRecharge(99999L, "R001"));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    // ── R20 P2-4：充值取消先查渠道实收（2026-11-12）──

    /** 渠道已实收 ⇒ 先补入账再拒绝取消（旧实现直接关单，回调会撞 409 无限重投）。 */
    @Test
    void cancelRecharge_whenChannelAlreadyPaid_creditsAndRejectsCancel() {
        useConfiguredWeChatPay();
        RechargeOrder order = pendingOrder("R-PAID", 10001L);
        when(rechargeOrderRepository.findByIdForUpdate("R-PAID")).thenReturn(Optional.of(order));
        when(weChatPayClient.queryByOutTradeNo("R-PAID")).thenReturn(weChatQuerySuccess(500, "WX-TXN-1"));
        when(distributedLockService.tryLock(PaymentService.rechargeLockKey("R-PAID"), 30L, 5L))
                .thenReturn(true);
        PaymentOperation credit = new PaymentOperation();
        credit.setOperationId("BL-CREDIT");
        when(balanceLedgerService.change(eq(10001L), eq(500), eq("RECHARGE"), eq("R-PAID"),
                anyString(), anyString())).thenReturn(credit);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.cancelRecharge(10001L, "R-PAID"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("PAID", order.getStatus());
        verify(balanceLedgerService).change(eq(10001L), eq(500), eq("RECHARGE"), eq("R-PAID"),
                anyString(), anyString());
        // 钱已经到账就不能再关单（关单只会制造「渠道已付、本地取消」的第二次错位）
        verify(weChatPayClient, never()).closeOrder(anyString());
    }

    /** 迟到的成功回调命中已取消单：救回来补入账 + 告警留痕（不再 409 让渠道重投到天亮）。 */
    @Test
    void doCreditRechargeAfterChannelPaid_whenCancelled_revivesAndAlerts() {
        RechargeOrder order = pendingOrder("R-REV", 10001L);
        order.setStatus("CANCELLED");
        when(rechargeOrderRepository.findByIdForUpdate("R-REV")).thenReturn(Optional.of(order));
        PaymentOperation credit = new PaymentOperation();
        credit.setOperationId("BL-REVIVE");
        when(balanceLedgerService.change(eq(10001L), eq(500), eq("RECHARGE"), eq("R-REV"),
                anyString(), anyString())).thenReturn(credit);

        paymentService.doCreditRechargeAfterChannelPaid("R-REV", 500, "WX-TXN-2", null);

        assertEquals("PAID", order.getStatus());
        assertNotNull(order.getPaidAt());
        verify(balanceLedgerService).change(eq(10001L), eq(500), eq("RECHARGE"), eq("R-REV"),
                anyString(), anyString());
        verify(opsAlertDispatcher).sendAfterCommit(eq("RECHARGE_PAID_AFTER_CANCEL"), anyString(), anyString(), anyMap());
        verify(rechargeOrderRepository).save(order);
    }

    /** 边界：Mock 确认（非渠道口径）不得复活已取消单——只有渠道实收才允许。 */
    @Test
    void doCreditRecharge_whenCancelledWithoutChannelProof_stillRejects() {
        RechargeOrder order = pendingOrder("R-REJ", 10001L);
        order.setStatus("CANCELLED");
        when(rechargeOrderRepository.findByIdForUpdate("R-REJ")).thenReturn(Optional.of(order));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.doCreditRecharge("R-REJ", 500, null, null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("CANCELLED", order.getStatus());
        verify(balanceLedgerService, never()).change(anyLong(), anyInt(), anyString(), anyString(),
                anyString(), anyString());
    }

    private void useConfiguredWeChatPay() {
        weChatPayProperties = new WeChatPayProperties(
                true, "app", "mch", "notify", "v3key", "serial", "key", "cert", true);
        paymentService = new PaymentService(
                rechargeOrderRepository, userInfoRepository, userAccountRepository,
                weChatPayProperties, securityProperties,
                weChatPayClient, v3Signer, notifyService, alipayPayClient, alipayNotifyService,
                balanceLedgerService, systemConfigService, notificationService, payScoreService,
                distributedLockService, paymentOperationRepository, opsAlertDispatcher, memberService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "self", paymentService);
    }

    private static ObjectNode weChatQuerySuccess(int totalCents, String txnId) {
        ObjectNode remote = new ObjectMapper().createObjectNode();
        remote.put("trade_state", "SUCCESS");
        remote.put("transaction_id", txnId);
        remote.putObject("amount").put("total", totalCents);
        return remote;
    }

    @Test
    void refundRecharge_mockMode_debitsBalance() {
        RechargeOrder order = paidOrder("R002", 10001L, 500);
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(1000);

        when(rechargeOrderRepository.findByIdForUpdate("R002")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        PaymentOperation operation = new PaymentOperation();
        operation.setOperationId("BL-REFUND");
        when(balanceLedgerService.change(eq(10001L), eq(-500), eq("RECHARGE_REFUND"), eq("R002"),
                anyString(), eq("test refund"))).thenReturn(operation);

        var dto = paymentService.refundRecharge("R002", "test refund");

        assertEquals("REFUNDED", dto.status());
        verify(rechargeOrderRepository).save(order);
        var debitKeyCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService).change(eq(10001L), eq(-500), eq("RECHARGE_REFUND"), eq("R002"),
                debitKeyCaptor.capture(), eq("test refund"));
        // P0-3：余额扣款键必须是「订单号 + 退款额 + 稳定单号 + :DEBIT」，不得再是固定键
        assertTrue(debitKeyCaptor.getValue().startsWith("RECHARGE-REFUND:R002:500:"), debitKeyCaptor.getValue());
        assertTrue(debitKeyCaptor.getValue().endsWith(":DEBIT"), debitKeyCaptor.getValue());
        var opCaptor = org.mockito.ArgumentCaptor.forClass(PaymentOperation.class);
        verify(paymentOperationRepository).save(opCaptor.capture());
        PaymentOperation channelOp = opCaptor.getValue();
        assertNull(channelOp.getOrderId());
        assertEquals("RECHARGE_REFUND", channelOp.getOperationType());
        assertTrue(channelOp.getReason().contains("R002"));
    }

    /**
     * R19-2（2026-11-12）：充 100 送 20、已消费 30（余额 90）时退款 —— 只退 70 且赠送作废。
     *
     * <p>旧实现只扣订单本金 100：余额 90 不够 100 时直接拒绝（用户投诉），
     * 若余额充足则退 100 + 送 20 留在余额里 ⇒ 可循环铸币。
     */
    @Test
    void refundRecharge_withBonus_refundsRemainingPrincipalAndRevokesBonus() {
        RechargeOrder order = paidOrder("R010", 10001L, 10000); // 充 100.00
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(9000); // 花掉 30 ⇒ 余额 90（其中赠送 20）

        PaymentOperation bonusOp = new PaymentOperation();
        bonusOp.setOperationId("BL-BONUS");
        bonusOp.setAmountCents(2000); // 送 20

        when(rechargeOrderRepository.findByIdForUpdate("R010")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        when(paymentOperationRepository.findByIdempotencyKey("recharge-bonus:R010"))
                .thenReturn(Optional.of(bonusOp));

        PaymentOperation op = new PaymentOperation();
        op.setOperationId("BL-REFUND-R010");
        when(balanceLedgerService.change(any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(op);

        var dto = paymentService.refundRecharge("R010", "test refund");

        assertEquals("REFUNDED", dto.status(), "部分退款也要结案，不能留在 PAID");
        // 只退本金余额 70（100 - 已消费 30）
        var debitKeyCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService).change(eq(10001L), eq(-7000), eq("RECHARGE_REFUND"), eq("R010"),
                debitKeyCaptor.capture(), eq("test refund"));
        assertTrue(debitKeyCaptor.getValue().startsWith("RECHARGE-REFUND:R010:7000:"), debitKeyCaptor.getValue());
        // 赠送 20 同时作废（否则用户可以「退款拿现金 + 留赠送」）
        verify(balanceLedgerService).change(10001L, -2000, "RECHARGE_BONUS_REVOKE", "R010",
                "recharge-bonus-revoke:R010:A1", "退款作废充值赠送");
        assertEquals(7000, order.getRefundedCents(), "refunded_cents 记真实退回额，不是订单额");
    }

    /**
     * R20-P2-8 钉测（2026-11-12）：已部分退过的充值单再走「整单退」，只能退**剩余面额**。
     *
     * <p>修前：{@code refundCents = min(面额, 余额−赠送)} 完全不看 {@code refunded_cents}
     * ⇒ 面额 100 已退 30、余额还剩 100（钱没花）时再退 100，累计退 130 > 面额。
     * {@code prepareChannelPartialRefund} 另有一套「可退 = 面额 − 已退」的口径，两套并存即超退。</p>
     */
    @Test
    void refundRecharge_afterPartialRefund_onlyRefundsRemainingAmount() {
        RechargeOrder order = paidOrder("R-PART", 10001L, 10000);
        order.setRefundedCents(3000); // 已部分退 30，单据仍是 PAID
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(10000); // 钱没花，余额仍是全额

        when(rechargeOrderRepository.findByIdForUpdate("R-PART")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        PaymentOperation op = new PaymentOperation();
        op.setOperationId("BL-REFUND-R-PART");
        when(balanceLedgerService.change(any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(op);

        paymentService.refundRecharge("R-PART", "test remainder");

        var debitKeyCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService).change(eq(10001L), eq(-7000), eq("RECHARGE_REFUND"), eq("R-PART"),
                debitKeyCaptor.capture(), eq("test remainder"));
        assertTrue(debitKeyCaptor.getValue().startsWith("RECHARGE-REFUND:R-PART:7000:"), debitKeyCaptor.getValue());
        assertEquals(10000, order.getRefundedCents(), "累计退款不得超过面额");
    }

    /**
     * P0-3 回归钉（2026-12-04）：同一充值单的**两次不同金额退款**必须产生不同的余额扣款幂等键。
     *
     * <p>修前：直退路径用固定键 {@code "recharge-refund:" + orderId} ⇒ 第二次调用
     * {@code balanceLedgerService.change} 命中已有流水被幂等去重，<b>余额不再扣</b>，
     * 而渠道退款照发 ⇒ 用户「拿到退款 + 留住余额」双得（渠道多退、账面少扣），
     * 且重试路径会把这种不一致当成「已完成」坐实。
     */
    @Test
    void debitForRechargeRefund_differentAmounts_produceDifferentIdempotencyKeys() {
        RechargeOrder order = paidOrder("R-SEQ", 10001L, 10000);
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(10000);

        when(rechargeOrderRepository.findByIdForUpdate("R-SEQ")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        PaymentOperation op = new PaymentOperation();
        op.setOperationId("BL-SEQ");
        when(balanceLedgerService.change(any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(op);

        paymentService.debitForRechargeRefund("R-SEQ", "first");
        order.setRefundedCents(3000);   // 已退 30
        account.setBalanceCents(7000);  // 余额同步减少
        paymentService.debitForRechargeRefund("R-SEQ", "second");

        var keyCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService, times(2)).change(any(), anyInt(), eq("RECHARGE_REFUND"),
                eq("R-SEQ"), keyCaptor.capture(), anyString());
        var keys = keyCaptor.getAllValues();
        assertEquals(2, keys.size());
        assertNotEquals(keys.get(0), keys.get(1),
                "两次部分退款的余额扣款幂等键必须不同，否则第二次去重不扣款、渠道照退");
        assertTrue(keys.get(0).startsWith("RECHARGE-REFUND:R-SEQ:10000:"), keys.get(0));
        assertTrue(keys.get(1).startsWith("RECHARGE-REFUND:R-SEQ:7000:"), keys.get(1));
    }

    /**
     * #5 钉（2026-12-10）：回补后再退，幂等键**逐字相同** ⇒ 第二次不再扣款。
     *
     * <p>链路：首次 debit 扣 100 → 渠道未受理（`NOT_FOUND` 分支，PaymentService:789）→
     * {@code compensateRechargeRefundDebit} 按固定键 {@code recharge-refund-compensate:R-COMP} 回补，
     * 余额复原、{@code refunded_cents} 不变、首次的 DEBIT 流水仍在 → 运营再点退款：余额与
     * {@code fullRefundNo}（{@code "RF-FULL-" + orderId}）都没变 ⇒
     * {@code rechargeRefundDebitIdempotencyKey} 生成同一个键 ⇒
     * {@code BalanceLedgerService.doChangeTracked:109} 的 {@code findByIdempotencyKey} 命中既有流水、
     * 直接返回**不再扣款**。</p>
     *
     * <p>渠道侧不由本地测试决定，但微信官方文档已明确：{@code out_refund_no}「同一退款单号多次请求
     * 只退一笔」，且「一笔退款失败后重新提交，请不要更换退款单号，请使用原商户退款单号」
     * （申请退款接口文档 pay.weixin.qq.com/doc/global/v3/zh/4012354681）。首次未受理时渠道侧没有
     * 该单号记录，同号重提会被**正常受理** ⇒ 钱退给用户而钱包未扣，资损成立。
     * 故本条应从「待联调」升级为「已知资损路径，修法是回补成对抵消」。</p>
     */
    @Test
    void debitForRechargeRefund_afterCompensate_nextRoundUsesNewKey() {
        RechargeOrder order = paidOrder("R-COMP", 10001L, 10000);
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(10000);

        when(rechargeOrderRepository.findByIdForUpdate("R-COMP")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        when(balanceLedgerService.change(any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new PaymentOperation());

        paymentService.debitForRechargeRefund("R-COMP", "first");
        // 渠道未受理：余额复原、refunded_cents 不变、首轮 DEBIT 流水保留
        paymentService.compensateRechargeRefundDebit("R-COMP", 10000, 0, "channel not accepted");
        // 首轮扣款行已落库（真库由 payment_operation 唯一键保证）⇒ 轮次 1 用尽。
        // #5 修正（2026-12-10）：轮次改由**扣款键**推导 —— 回补键已改为绑定 op，不再带 A{n}。
        when(paymentOperationRepository.findByIdempotencyKey(
                "RECHARGE-REFUND:R-COMP:10000:RF-FULL-R-COMP:A1:DEBIT"))
                .thenReturn(Optional.of(new PaymentOperation()));
        paymentService.debitForRechargeRefund("R-COMP", "second");

        var keys = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService, times(2)).change(eq(10001L), eq(-10000), eq("RECHARGE_REFUND"),
                eq("R-COMP"), keys.capture(), anyString());
        var all = keys.getAllValues();
        assertEquals(2, all.size());
        assertTrue(all.get(0).endsWith(":A1:DEBIT"), all.get(0));
        assertTrue(all.get(1).endsWith(":A2:DEBIT"), all.get(1));
        assertNotEquals(all.get(0), all.get(1),
                "第二次退款必须换新键：复用会被幂等去重（钱包不扣）而渠道照退，即真实资损");
    }

    /**
     * P1 回归钉（2026-12-10，外部审查指出的 #5 回归）：同一笔退款操作被**重复推进**时，
     * 回补幂等键必须逐字相同，否则第二次回补写新键、余额被重复补一次。
     *
     * <p>重复推进是真实可达的：{@code confirmRechargeChannelRefund} 对 {@code REFUND_FAILED}
     * 不做一次性守卫（CAS 只在 {@code REFUND_PROCESSING} 时生效），而
     * {@code WeChatRefundReconciler} 的扫描臂（{@code handleRefundNotFound} 第 195 行）明确包含
     * {@code REFUND_FAILED}，每日对账每轮都会再进一次；无 {@code refund_context_json} 的老流水
     * 连 localStatus CAS 这层幂等都没有。</p>
     *
     * <p>修前：回补键带 {@code A{attempt}}（attempt = 第一个尚无回补记录的轮次）⇒ 重复推进时
     * attempt 必然前进 ⇒ 每次都写新键 ⇒ {@code doChangeTracked} 幂等不命中 ⇒ 重复入账。改前的
     * 固定键靠「同键即空操作」天然挡住这类重复，这层保护被 #5 的轮次化拿掉了。</p>
     */
    @Test
    void compensateRechargeRefundDebit_sameOpRetried_reusesKey_andNeverDoubleCredits() {
        RechargeOrder order = paidOrder("R-IDEM", 10001L, 10000);
        when(rechargeOrderRepository.findByIdForUpdate("R-IDEM")).thenReturn(Optional.of(order));
        when(balanceLedgerService.change(any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new PaymentOperation());

        paymentService.compensateRechargeRefundDebit("R-IDEM", 10000, 200, "first", "op:OP-1");
        paymentService.compensateRechargeRefundDebit("R-IDEM", 10000, 200, "retry", "op:OP-1");

        var mainKeys = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService, times(2)).change(eq(10001L), eq(10000),
                eq("RECHARGE_REFUND_COMPENSATE"), eq("R-IDEM"), mainKeys.capture(), anyString());
        var bonusKeys = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService, times(2)).change(eq(10001L), eq(200),
                eq("RECHARGE_BONUS_RESTORE"), eq("R-IDEM"), bonusKeys.capture(), anyString());

        assertEquals(mainKeys.getAllValues().get(0), mainKeys.getAllValues().get(1),
                "同一 op 重复推进必须复用同一回补键：换键会被 doChangeTracked 当作新流水，余额重复补");
        assertEquals(bonusKeys.getAllValues().get(0), bonusKeys.getAllValues().get(1),
                "赠送回补同理：换键会重复返还赠送，等于凭空发钱");
        assertEquals("recharge-refund-compensate:R-IDEM:op:OP-1", mainKeys.getValue());
    }

    /** 不同 op（真正的新一轮退款）必须换键，否则第二轮失败后不回补 —— #5 的原始目标不能回退。 */
    @Test
    void compensateRechargeRefundDebit_differentOps_produceDifferentKeys() {
        RechargeOrder order = paidOrder("R-IDEM2", 10001L, 10000);
        when(rechargeOrderRepository.findByIdForUpdate("R-IDEM2")).thenReturn(Optional.of(order));
        when(balanceLedgerService.change(any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new PaymentOperation());

        paymentService.compensateRechargeRefundDebit("R-IDEM2", 10000, 0, "first", "op:OP-A");
        paymentService.compensateRechargeRefundDebit("R-IDEM2", 10000, 0, "second", "op:OP-B");

        var keys = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(balanceLedgerService, times(2)).change(eq(10001L), eq(10000),
                eq("RECHARGE_REFUND_COMPENSATE"), eq("R-IDEM2"), keys.capture(), anyString());
        assertNotEquals(keys.getAllValues().get(0), keys.getAllValues().get(1),
                "不同退款操作必须各自回补：同键会让第二轮回补被幂等吞掉（扣了不补）");
    }

    /**
     * 2026-12-12 回归钉：第二轮退款必须拿到<b>独立</b>的渠道流水 op（键带 {@code :A2}）。
     *
     * <p>修前：op 键不含轮次 ⇒ 第二轮复用首轮 op ⇒ 回补键（绑 op）与首轮逐字相同
     * ⇒ {@code doChangeTracked} 幂等命中、不回补 ⇒ 用户被扣两笔只补一笔（真实资损）。
     */
    @Test
    void rechargeRefundIdempotencyKey_round2_getsItsOwnOpKey() {
        String round1 = PaymentService.rechargeRefundIdempotencyKey("R-OP", 10000, "RF-FULL-R-OP", 1);
        String round2 = PaymentService.rechargeRefundIdempotencyKey("R-OP", 10000, "RF-FULL-R-OP", 2);

        assertEquals("RECHARGE-REFUND:R-OP:10000:RF-FULL-R-OP", round1,
                "轮次 1 必须保持旧键形：存量流水与对账侧 rechargeOrderIdFromIdempotency 解析不受影响");
        assertEquals("RECHARGE-REFUND:R-OP:10000:RF-FULL-R-OP:A2", round2);
        assertNotEquals(round1, round2, "第二轮换新 op 键 ⇒ 独立 op ⇒ 回补键不同 ⇒ 第二轮才补得回来");
    }

    /** 2026-12-12：扣款结果必须带回本轮轮次，调用方据此给渠道流水键按轮隔离。 */
    @Test
    void debitForRechargeRefund_exposesAttemptForPerRoundOpKey() {
        RechargeOrder order = paidOrder("R-ATT", 10001L, 10000);
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(10000);

        when(rechargeOrderRepository.findByIdForUpdate("R-ATT")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        when(balanceLedgerService.change(any(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new PaymentOperation());

        assertEquals(1, paymentService.debitForRechargeRefund("R-ATT", "first").attempt());
        // 首轮扣款行已落库 ⇒ 轮次 1 用尽
        when(paymentOperationRepository.findByIdempotencyKey(
                "RECHARGE-REFUND:R-ATT:10000:RF-FULL-R-ATT:A1:DEBIT"))
                .thenReturn(Optional.of(new PaymentOperation()));
        assertEquals(2, paymentService.debitForRechargeRefund("R-ATT", "second").attempt());
    }

    /** 已退满（面额 = 已退）⇒ 直接拒绝，不得再发渠道退款。 */
    @Test
    void refundRecharge_alreadyFullyRefunded_rejects() {
        RechargeOrder order = paidOrder("R-FULL", 10001L, 5000);
        order.setRefundedCents(5000);
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(5000);

        when(rechargeOrderRepository.findByIdForUpdate("R-FULL")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.refundRecharge("R-FULL", "again"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(balanceLedgerService, never()).change(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    /** 本金已消费完（余额里只剩赠送）⇒ 拒绝退款，不能把赠送折现。 */
    @Test
    void refundRecharge_principalExhausted_rejects() {
        RechargeOrder order = paidOrder("R011", 10001L, 10000);
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(1500); // 只剩 15，且赠送 20 已被消费掉一部分

        PaymentOperation bonusOp = new PaymentOperation();
        bonusOp.setAmountCents(2000);

        when(rechargeOrderRepository.findByIdForUpdate("R011")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        when(paymentOperationRepository.findByIdempotencyKey("recharge-bonus:R011"))
                .thenReturn(Optional.of(bonusOp));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.refundRecharge("R011", "test refund"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(balanceLedgerService, never()).change(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void confirmRechargeMock_isIdempotentAndUsesLedger() {
        RechargeOrder order = pendingOrder("R003", 10001L);
        PaymentOperation operation = new PaymentOperation();
        operation.setOperationId("BL001");
        when(rechargeOrderRepository.findByIdForUpdate("R003")).thenReturn(Optional.of(order));
        when(balanceLedgerService.change(10001L, 500, "RECHARGE", "R003",
                "recharge-credit:R003", "充值到账（灰度环境测试余额）")).thenReturn(operation);

        var first = paymentService.confirmRechargeMock(10001L, "R003");
        var second = paymentService.confirmRechargeMock(10001L, "R003");

        assertEquals("PAID", first.status());
        assertEquals("PAID", second.status());
        assertEquals("BL001", order.getPaymentOperationId());
        verify(balanceLedgerService, times(1)).change(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void handleWeChatNotify_forgedSignature_doesNotCredit() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalArgumentException(com.aicabinet.trade.support.ApiMessages.INVALID_WECHAT_NOTIFY));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> paymentService.handleWeChatNotify("{}", "1", "n", "bad-sig", "serial"));
        assertEquals(com.aicabinet.trade.support.ApiMessages.INVALID_WECHAT_NOTIFY, ex.getMessage());

        verifyNoInteractions(rechargeOrderRepository, balanceLedgerService);
    }

    /** M8: nonce 重放在 parse 层拒绝后，不入账。 */
    @Test
    void handleWeChatNotify_nonceReplay_doesNotCredit() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalArgumentException(com.aicabinet.trade.support.ApiMessages.WECHAT_NOTIFY_REPLAY));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> paymentService.handleWeChatNotify("{}", "1", "same-nonce", "sig", "serial"));
        assertEquals(com.aicabinet.trade.support.ApiMessages.WECHAT_NOTIFY_REPLAY, ex.getMessage());

        verifyNoInteractions(rechargeOrderRepository, balanceLedgerService);
    }

    @Test
    void autoCancelExpiredPending_cancelsOldPendingOrders() {
        RechargeOrder old = pendingOrder("R-OLD", 10001L);
        when(systemConfigService.getInt(SystemConfigService.RECHARGE_AUTO_CANCEL_MINUTES, 30)).thenReturn(30);
        when(rechargeOrderRepository.findByStatusAndCreatedAtBeforeAfterOrderId(eq("PENDING"), any(), isNull(), eq(500)))
                .thenReturn(java.util.List.of(old));
        when(rechargeOrderRepository.findByIdForUpdate("R-OLD")).thenReturn(Optional.of(old));

        PaymentService.AutoCancelResult result = paymentService.autoCancelExpiredPending();

        assertEquals(1, result.cancelled());
        assertEquals(0, result.failed());
        assertEquals("CANCELLED", old.getStatus());
        verify(rechargeOrderRepository).save(old);
    }

    /** 2026-12-15 审查 P2：单张失败不得吞掉其余单，且失败数必须回传给调度器（不再假成功）。 */
    @Test
    void autoCancelExpiredPending_oneOrderFails_othersStillCancelledAndFailureCounted() {
        RechargeOrder bad = pendingOrder("R-BAD", 10001L);
        RechargeOrder good = pendingOrder("R-GOOD", 10002L);
        when(systemConfigService.getInt(SystemConfigService.RECHARGE_AUTO_CANCEL_MINUTES, 30)).thenReturn(30);
        when(rechargeOrderRepository.findByStatusAndCreatedAtBeforeAfterOrderId(eq("PENDING"), any(), isNull(), eq(500)))
                .thenReturn(java.util.List.of(bad, good));
        when(rechargeOrderRepository.findByIdForUpdate("R-BAD"))
                .thenThrow(new IllegalStateException("db down"));
        when(rechargeOrderRepository.findByIdForUpdate("R-GOOD")).thenReturn(Optional.of(good));

        PaymentService.AutoCancelResult result = paymentService.autoCancelExpiredPending();

        assertEquals(1, result.cancelled());
        assertEquals(1, result.failed());
        assertEquals("PENDING", bad.getStatus());
        assertEquals("CANCELLED", good.getStatus());
    }

    /**
     * 2026-12-15 审查 P2（二轮）：第一轮扫到队尾后必须回绕队首，否则失败单之后的超期单
     * 永远扫不到（原先固定取 created_at 最旧 500 条 ⇒ 队头被失败单永久占满）。
     */
    @Test
    void autoCancelExpiredPending_rotatesCursorAndWrapsAround() {
        RechargeOrder first = pendingOrder("R-1", 10001L);
        RechargeOrder second = pendingOrder("R-2", 10002L);
        when(systemConfigService.getInt(SystemConfigService.RECHARGE_AUTO_CANCEL_MINUTES, 30)).thenReturn(30);
        when(rechargeOrderRepository.findByStatusAndCreatedAtBeforeAfterOrderId(eq("PENDING"), any(), isNull(), eq(500)))
                .thenReturn(java.util.List.of(first));
        when(rechargeOrderRepository.findByStatusAndCreatedAtBeforeAfterOrderId(
                eq("PENDING"), any(), eq("R-1"), eq(500)))
                .thenReturn(java.util.List.of(second));
        when(rechargeOrderRepository.findByIdForUpdate("R-1")).thenReturn(Optional.of(first));
        when(rechargeOrderRepository.findByIdForUpdate("R-2")).thenReturn(Optional.of(second));

        assertEquals(1, paymentService.autoCancelExpiredPending().cancelled());
        // 第二轮从 R-1 之后续扫，拿到 R-2
        assertEquals(1, paymentService.autoCancelExpiredPending().cancelled());
        // 第三轮：游标（R-2）之后已无单 ⇒ 回绕队首重扫；R-1 已取消，幂等不重复计数
        assertEquals(0, paymentService.autoCancelExpiredPending().cancelled());

        verify(rechargeOrderRepository, times(2))
                .findByStatusAndCreatedAtBeforeAfterOrderId(eq("PENDING"), any(), isNull(), eq(500));
        verify(rechargeOrderRepository)
                .findByStatusAndCreatedAtBeforeAfterOrderId(eq("PENDING"), any(), eq("R-1"), eq(500));
        verify(rechargeOrderRepository)
                .findByStatusAndCreatedAtBeforeAfterOrderId(eq("PENDING"), any(), eq("R-2"), eq(500));
    }

    @Test
    void refundRechargeChannelPartial_wechatConfiguredWithoutTxnId_rejects() {
        weChatPayProperties = new WeChatPayProperties(
                true, "app", "mch", "notify", "v3key", "serial", "key", "cert", true);
        securityProperties = new SecurityProperties(false);
        paymentService = new PaymentService(
                rechargeOrderRepository, userInfoRepository, userAccountRepository,
                weChatPayProperties, securityProperties,
                weChatPayClient, v3Signer, notifyService, alipayPayClient, alipayNotifyService,
                balanceLedgerService, systemConfigService, notificationService, payScoreService,
                distributedLockService, paymentOperationRepository, opsAlertDispatcher, memberService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "self", paymentService);

        RechargeOrder order = paidOrder("R-WX", 10001L, 500);
        order.setChannel("WECHAT");
        order.setWxTransactionId(null);
        when(rechargeOrderRepository.findByIdForUpdate("R-WX")).thenReturn(Optional.of(order));
        when(paymentOperationRepository.findRechargeCreditGatewayTradeNo("R-WX")).thenReturn(Optional.empty());
        ObjectNode notPaid = new ObjectMapper().createObjectNode();
        notPaid.put("trade_state", "NOTPAY");
        when(weChatPayClient.queryByOutTradeNo("R-WX")).thenReturn(notPaid);

        assertThrows(ResponseStatusException.class,
                () -> paymentService.refundRechargeChannelPartial("R-WX", 200, "test", "RF-TEST-WX"));

        verify(weChatPayClient).queryByOutTradeNo("R-WX");
        verify(weChatPayClient, never()).createRefund(anyString(), anyString(), anyInt(), anyInt(), anyString());
    }

    @Test
    void refundRechargeChannelPartial_alipayConfiguredWithoutTradeNo_rejects() {
        paymentService = new PaymentService(
                rechargeOrderRepository, userInfoRepository, userAccountRepository,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(false),
                weChatPayClient, v3Signer, notifyService, alipayPayClient, alipayNotifyService,
                balanceLedgerService, systemConfigService, notificationService, payScoreService,
                distributedLockService, paymentOperationRepository, opsAlertDispatcher, memberService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "self", paymentService);
        when(alipayPayClient.isConfigured()).thenReturn(true);

        RechargeOrder order = paidOrder("R-ALI", 10001L, 500);
        order.setChannel("ALIPAY");
        order.setAlipayTradeNo(null);
        when(rechargeOrderRepository.findByIdForUpdate("R-ALI")).thenReturn(Optional.of(order));
        when(paymentOperationRepository.findRechargeCreditGatewayTradeNo("R-ALI")).thenReturn(Optional.empty());
        ObjectNode closed = new ObjectMapper().createObjectNode();
        closed.put("trade_status", "TRADE_CLOSED");
        when(alipayPayClient.queryByOutTradeNo("R-ALI")).thenReturn(closed);

        assertThrows(ResponseStatusException.class,
                () -> paymentService.refundRechargeChannelPartial("R-ALI", 200, "test", "RF-TEST-ALI"));

        verify(alipayPayClient, never()).refund(anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    void refundRechargeChannelPartial_wechatConfigured_backfillsTxnFromCreditOperation() {
        weChatPayProperties = new WeChatPayProperties(
                true, "app", "mch", "notify", "v3key", "serial", "key", "cert", true);
        securityProperties = new SecurityProperties(false);
        paymentService = new PaymentService(
                rechargeOrderRepository, userInfoRepository, userAccountRepository,
                weChatPayProperties, securityProperties,
                weChatPayClient, v3Signer, notifyService, alipayPayClient, alipayNotifyService,
                balanceLedgerService, systemConfigService, notificationService, payScoreService,
                distributedLockService, paymentOperationRepository, opsAlertDispatcher, memberService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "self", paymentService);

        RechargeOrder order = paidOrder("R-WX-BF", 10001L, 500);
        order.setChannel("WECHAT");
        order.setWxTransactionId(null);
        when(rechargeOrderRepository.findByIdForUpdate("R-WX-BF")).thenReturn(Optional.of(order));
        when(paymentOperationRepository.findRechargeCreditGatewayTradeNo("R-WX-BF"))
                .thenReturn(Optional.of("WX-RECHARGE-TXN"));

        paymentService.refundRechargeChannelPartial("R-WX-BF", 200, "test", "RF-TEST-WX-BF");

        assertEquals("WX-RECHARGE-TXN", order.getWxTransactionId());
        verify(rechargeOrderRepository, atLeastOnce()).save(order);
        verify(weChatPayClient).createRefund(eq("R-WX-BF"), anyString(), eq(200), eq(500), eq("test"));
    }

    @Test
    void refundRecharge_timeoutThenProcessing_doesNotCompensateDebit() {
        useConfiguredWeChatPay();
        RechargeOrder order = paidOrder("R-WX-TIMEOUT", 10001L, 500);
        order.setChannel("WECHAT");
        order.setWxTransactionId("WX-TXN-TIMEOUT");
        UserAccount account = new UserAccount();
        account.setUserId(10001L);
        account.setBalanceCents(1000);
        when(rechargeOrderRepository.findByIdForUpdate("R-WX-TIMEOUT")).thenReturn(Optional.of(order));
        when(rechargeOrderRepository.findById("R-WX-TIMEOUT")).thenReturn(Optional.of(order));
        when(userAccountRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(account));
        when(balanceLedgerService.change(eq(10001L), eq(-500), eq("RECHARGE_REFUND"), eq("R-WX-TIMEOUT"),
                anyString(), anyString())).thenReturn(new PaymentOperation());
        when(weChatPayClient.createRefund(anyString(), anyString(), anyInt(), anyInt(), anyString()))
                .thenThrow(new RuntimeException("read timeout"));
        com.aicabinet.trade.payment.WeChatPayV3Client v3 = mock(com.aicabinet.trade.payment.WeChatPayV3Client.class);
        when(weChatPayClient.v3()).thenReturn(v3);
        ObjectNode processing = new ObjectMapper().createObjectNode();
        processing.put("status", "PROCESSING");
        when(v3.queryRefund("R-WX-TIMEOUT", PaymentService.fullRefundNo(order))).thenReturn(processing);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> paymentService.refundRecharge("R-WX-TIMEOUT", "timeout refund"));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(balanceLedgerService, never()).change(eq(10001L), eq(500), eq("RECHARGE_REFUND_COMPENSATE"),
                anyString(), anyString(), anyString());
        assertEquals(0, order.getRefundedCents());
    }

    @Test
    void probeChannelRefundAccepted_whenWeChatRefundNotFound_returnsNotFound() {
        useConfiguredWeChatPay();
        RechargeOrder order = paidOrder("R-WX-PROBE-404", 10001L, 500);
        order.setChannel("WECHAT");
        when(rechargeOrderRepository.findById("R-WX-PROBE-404")).thenReturn(Optional.of(order));
        com.aicabinet.trade.payment.WeChatPayV3Client v3 = mock(com.aicabinet.trade.payment.WeChatPayV3Client.class);
        when(weChatPayClient.v3()).thenReturn(v3);
        when(v3.queryRefund("R-WX-PROBE-404", "BR-PROBE-404"))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_EXISTS"));

        assertEquals(PaymentService.SliceRefundProbe.NOT_FOUND,
                paymentService.probeChannelRefundAccepted("R-WX-PROBE-404", "BR-PROBE-404"));
    }

    @Test
    void confirmRechargeChannelRefundWithoutLocalCompensation_marksFailedWithoutBalanceCredit() {
        useConfiguredWeChatPay();
        RechargeOrder order = paidOrder("R-WX-NOT-FOUND", 10001L, 500);
        order.setChannel("WECHAT");
        RefundResumeService.RechargeRefundContext context = RefundResumeService.rechargeContext(
                "R-WX-NOT-FOUND", "BR-NOT-FOUND", 100, 0, false, "refund");
        PaymentOperation pending = new PaymentOperation();
        pending.setOperationId("OP-NOT-FOUND");
        pending.setOrderId(null);
        pending.setOperationType("RECHARGE_REFUND");
        pending.setAmountCents(100);
        pending.setChannel("WECHAT");
        pending.setStatus("REFUND_PROCESSING");
        pending.setIdempotencyKey("RECHARGE-REFUND:R-WX-NOT-FOUND:100:BR-NOT-FOUND");
        pending.setGatewayTradeNo("BR-NOT-FOUND");
        pending.setReason("refund [refund:PROCESSING]");
        pending.setRefundContextJson(RefundResumeService.rechargeContextJson(context));
        when(rechargeOrderRepository.findByIdForUpdate("R-WX-NOT-FOUND")).thenReturn(Optional.of(order));
        when(paymentOperationRepository.findByIdempotencyKeyForUpdate(pending.getIdempotencyKey()))
                .thenReturn(Optional.of(pending));
        when(paymentOperationRepository.finishProcessingRefund(
                pending.getOperationId(), pending.getReason(), "refund [refund:NOT_FOUND]", "REFUND_FAILED"))
                .thenReturn(1);
        when(paymentOperationRepository.updateRefundContextJson(
                eq(pending.getOperationId()), eq("REFUND_FAILED"), eq(pending.getRefundContextJson()), anyString()))
                .thenReturn(1);

        boolean confirmed = paymentService.confirmRechargeChannelRefundWithoutLocalCompensation(
                "R-WX-NOT-FOUND", pending, "NOT_FOUND", "refund [refund:NOT_FOUND]");

        assertTrue(confirmed);
        verify(balanceLedgerService, never()).change(anyLong(), anyInt(), anyString(), anyString(),
                anyString(), anyString());
        verify(paymentOperationRepository).updateRefundContextJson(
                eq(pending.getOperationId()), eq("REFUND_FAILED"), eq(pending.getRefundContextJson()), anyString());
    }

    @Test
    void confirmRechargeChannelRefund_repeatedSuccess_finalizesAmountOnlyOnce() {
        RechargeOrder order = paidOrder("R-WX-IDEMPOTENT", 10001L, 500);
        order.setChannel("WECHAT");
        RefundResumeService.RechargeRefundContext context = RefundResumeService.rechargeContext(
                "R-WX-IDEMPOTENT", "RF-WX-IDEMPOTENT", 200, 0, false, "refund");
        PaymentOperation pending = new PaymentOperation();
        pending.setOperationId("OP-WX-IDEMPOTENT");
        pending.setOperationType("RECHARGE_REFUND");
        pending.setStatus("COMPLETED");
        pending.setAmountCents(200);
        pending.setIdempotencyKey("RECHARGE-REFUND:R-WX-IDEMPOTENT:200:RF-WX-IDEMPOTENT");
        pending.setRefundContextJson(RefundResumeService.rechargeContextJson(context));
        PaymentOperation finalized = new PaymentOperation();
        finalized.setOperationId(pending.getOperationId());
        finalized.setOperationType("RECHARGE_REFUND");
        finalized.setStatus("COMPLETED");
        finalized.setAmountCents(200);
        finalized.setIdempotencyKey(pending.getIdempotencyKey());
        finalized.setRefundContextJson(RefundResumeService.rechargeContextJson(
                RefundResumeService.withRechargeLocalStatus(context, "CHANNEL_FINALIZED")));
        when(rechargeOrderRepository.findByIdForUpdate("R-WX-IDEMPOTENT")).thenReturn(Optional.of(order));
        when(paymentOperationRepository.findByIdempotencyKeyForUpdate(pending.getIdempotencyKey()))
                .thenReturn(Optional.of(pending), Optional.of(finalized));
        when(paymentOperationRepository.updateRefundContextJson(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        assertTrue(paymentService.confirmRechargeChannelRefund(
                "R-WX-IDEMPOTENT", pending, "SUCCESS", "refund [refund:SUCCESS]"));
        assertTrue(paymentService.confirmRechargeChannelRefund(
                "R-WX-IDEMPOTENT", finalized, "SUCCESS", "refund [refund:SUCCESS]"));

        assertEquals(200, order.getRefundedCents());
        verify(rechargeOrderRepository, times(1)).save(order);
    }

    @Test
    void refundRechargeChannelPartial_processingDoesNotFinalizeRecharge() {
        useConfiguredWeChatPay();
        RechargeOrder order = paidOrder("R-WX-PROCESSING", 10001L, 500);
        order.setChannel("WECHAT");
        order.setWxTransactionId("WX-TXN-PROCESSING");
        when(rechargeOrderRepository.findByIdForUpdate("R-WX-PROCESSING")).thenReturn(Optional.of(order));
        ObjectNode response = new ObjectMapper().createObjectNode();
        response.put("status", "PROCESSING");
        when(weChatPayClient.createRefund(anyString(), anyString(), anyInt(), anyInt(), anyString()))
                .thenReturn(response);

        PaymentService.ChannelRefundResult result = paymentService.refundRechargeChannelPartial(
                "R-WX-PROCESSING", 200, "test", "RF-TEST-PROCESSING");

        assertEquals("PROCESSING", result.status());
        assertEquals(0, order.getRefundedCents());
        verify(rechargeOrderRepository, never()).save(order);
        verify(paymentOperationRepository).save(any(PaymentOperation.class));
    }

    @Test
    void refundRechargeChannelPartial_alipayConfigured_backfillsTradeNoFromGatewayQuery() throws Exception {
        paymentService = new PaymentService(
                rechargeOrderRepository, userInfoRepository, userAccountRepository,
                new WeChatPayProperties(false, "", "", "", "", "", "", "", true),
                new SecurityProperties(false),
                weChatPayClient, v3Signer, notifyService, alipayPayClient, alipayNotifyService,
                balanceLedgerService, systemConfigService, notificationService, payScoreService,
                distributedLockService, paymentOperationRepository, opsAlertDispatcher, memberService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "self", paymentService);
        when(alipayPayClient.isConfigured()).thenReturn(true);

        RechargeOrder order = paidOrder("R-ALI-BF", 10001L, 500);
        order.setChannel("ALIPAY");
        order.setAlipayTradeNo(null);
        when(rechargeOrderRepository.findByIdForUpdate("R-ALI-BF")).thenReturn(Optional.of(order));
        when(paymentOperationRepository.findRechargeCreditGatewayTradeNo("R-ALI-BF"))
                .thenReturn(Optional.empty());
        ObjectNode remote = new ObjectMapper().createObjectNode();
        remote.put("trade_status", "TRADE_SUCCESS");
        remote.put("trade_no", "ALI-RECHARGE-TXN");
        when(alipayPayClient.queryByOutTradeNo(org.mockito.ArgumentMatchers.eq("R-ALI-BF"), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(remote);

        paymentService.refundRechargeChannelPartial("R-ALI-BF", 200, "test", "RF-TEST-ALI-BF");

        assertEquals("ALI-RECHARGE-TXN", order.getAlipayTradeNo());
        verify(alipayPayClient).refund(eq("R-ALI-BF"), anyString(), eq(200), eq("test"), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void createRechargePrepay_whenIdempotencyLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                PaymentService.rechargeIdempotencyLockKey("idem-1"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.createRechargePrepay(10001L, "WECHAT", 500, "idem-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void cancelRecharge_whenOrderLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                PaymentService.rechargeLockKey("R-BUSY"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.cancelRecharge(10001L, "R-BUSY"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void cancelRecharge_whenOrderNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                PaymentService.rechargeLockKey("R-MISS"), 60L, 5L))
                .thenReturn(true);
        when(rechargeOrderRepository.findByIdForUpdate("R-MISS")).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> paymentService.cancelRecharge(10001L, "R-MISS"));

        verify(distributedLockService).unlock(PaymentService.rechargeLockKey("R-MISS"));
    }

    @Test
    void confirmRechargeMock_whenOrderLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                PaymentService.rechargeLockKey("R-CONF"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.confirmRechargeMock(10001L, "R-CONF"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void createRechargePrepay_rejectsAboveConfiguredMax() {
        when(systemConfigService.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000))
                .thenReturn(500_000);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.createRechargePrepay(10001L, "WECHAT", 500_001, "idem-max"));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("5000"));
        verify(rechargeOrderRepository, never()).save(any());
    }

    // ---- 充值幂等终态重放：同 key 命中终态单不得回 mock/收银台参数 ----

    @Test
    void createRechargePrepay_replayPaidAlipay_returnsPaidStatusWithoutMock() {
        when(systemConfigService.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000))
                .thenReturn(500_000);
        RechargeOrder order = paidOrder("R-PAID-ALI", 10001L, 500);
        order.setChannel("ALIPAY");
        when(rechargeOrderRepository.findByIdempotencyKey("idem-paid-ali"))
                .thenReturn(Optional.of(order));

        var resp = paymentService.createRechargePrepay(10001L, "ALIPAY", 500, "idem-paid-ali", "MINI_APP");

        assertEquals("PAID", resp.debugInfo().get("status"));
        assertNull(resp.alipayPay());
        assertNull(resp.wxPay());
        verify(rechargeOrderRepository, never()).save(any());
        verifyNoInteractions(alipayPayClient);
    }

    @Test
    void createRechargePrepay_replayPaidWechat_returnsPaidStatus() {
        when(systemConfigService.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000))
                .thenReturn(500_000);
        RechargeOrder order = paidOrder("R-PAID-WX", 10001L, 500);
        when(rechargeOrderRepository.findByIdempotencyKey("idem-paid-wx"))
                .thenReturn(Optional.of(order));

        var resp = paymentService.createRechargePrepay(10001L, "WECHAT", 500, "idem-paid-wx");

        assertEquals("PAID", resp.debugInfo().get("status"));
        assertNull(resp.wxPay());
        verify(rechargeOrderRepository, never()).save(any());
    }

    @Test
    void createRechargePrepay_replayCancelled_rejectsWithTerminalConflict() {
        when(systemConfigService.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000))
                .thenReturn(500_000);
        RechargeOrder order = pendingOrder("R-CANCELLED", 10001L);
        order.setChannel("ALIPAY");
        order.setStatus("CANCELLED");
        when(rechargeOrderRepository.findByIdempotencyKey("idem-cancelled"))
                .thenReturn(Optional.of(order));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.createRechargePrepay(10001L, "ALIPAY", 500, "idem-cancelled", "MINI_APP"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("已取消或关闭"));
    }

    @Test
    void createRechargePrepay_replayPendingAlipayNotConfiguredMockDisabled_failsClosed() {
        securityProperties = new SecurityProperties(false);
        paymentService = new PaymentService(
                rechargeOrderRepository, userInfoRepository, userAccountRepository,
                weChatPayProperties, securityProperties,
                weChatPayClient, v3Signer, notifyService, alipayPayClient, alipayNotifyService,
                balanceLedgerService, systemConfigService, notificationService, payScoreService,
                distributedLockService, paymentOperationRepository, opsAlertDispatcher, memberService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(paymentService, "self", paymentService);
        when(systemConfigService.getPositiveLimit(SystemConfigService.RECHARGE_MAX_CENTS, 500_000))
                .thenReturn(500_000);
        RechargeOrder order = pendingOrder("R-ALI-NOCFG", 10001L);
        order.setChannel("ALIPAY");
        when(rechargeOrderRepository.findByIdempotencyKey("idem-ali-nocfg"))
                .thenReturn(Optional.of(order));
        when(alipayPayClient.isMiniConfigured()).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.createRechargePrepay(10001L, "ALIPAY", 500, "idem-ali-nocfg", "MINI_APP"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
    }

    @Test
    void insertPendingRechargeOrder_existingKeyOfOtherUser_rejects() {
        RechargeOrder order = pendingOrder("R-OTHER", 99999L);
        when(rechargeOrderRepository.findByIdempotencyKey("idem-other"))
                .thenReturn(Optional.of(order));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> paymentService.insertPendingRechargeOrder(10001L, "WECHAT", 500, "idem-other"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(rechargeOrderRepository, never()).save(any());
    }

    // ---- F5 储值营销：充值赠送（recharge.bonus.percent，0=关闭） ----

    @Test
    void rechargeBonusCents_nonPositiveInputs_areDisabled() {
        assertEquals(0, PaymentService.rechargeBonusCents(10_000, 0));
        assertEquals(0, PaymentService.rechargeBonusCents(10_000, -5));
        assertEquals(0, PaymentService.rechargeBonusCents(0, 10));
        assertEquals(0, PaymentService.rechargeBonusCents(-1, 10));
    }

    @Test
    void rechargeBonusCents_floorsToWholeCents() {
        assertEquals(1_000, PaymentService.rechargeBonusCents(10_000, 10)); // 充 100 送 10
        assertEquals(99, PaymentService.rechargeBonusCents(999, 10));       // 99.9 -> 99
        assertEquals(33, PaymentService.rechargeBonusCents(100, 33));       // 33.0
        assertEquals(0, PaymentService.rechargeBonusCents(9, 10));          // 0.9 -> 0
    }

    @Test
    void confirmRechargeMock_whenBonusEnabled_grantsBonusLedger() {
        RechargeOrder order = pendingOrder("R-BONUS", 10001L);
        order.setAmountCents(10_000);
        when(rechargeOrderRepository.findByIdForUpdate("R-BONUS")).thenReturn(Optional.of(order));
        when(systemConfigService.getInt(SystemConfigService.RECHARGE_BONUS_PERCENT, 0)).thenReturn(10);
        PaymentOperation credit = new PaymentOperation();
        credit.setOperationId("BL-CREDIT");
        when(balanceLedgerService.change(10001L, 10_000, "RECHARGE", "R-BONUS",
                "recharge-credit:R-BONUS", "充值到账（灰度环境测试余额）")).thenReturn(credit);
        PaymentOperation bonus = new PaymentOperation();
        bonus.setOperationId("BL-BONUS");
        when(balanceLedgerService.change(10001L, 1_000, "RECHARGE_BONUS", "R-BONUS",
                "recharge-bonus:R-BONUS", "充值赠送")).thenReturn(bonus);

        var dto = paymentService.confirmRechargeMock(10001L, "R-BONUS");

        assertEquals("PAID", dto.status());
        verify(balanceLedgerService).change(10001L, 1_000, "RECHARGE_BONUS", "R-BONUS",
                "recharge-bonus:R-BONUS", "充值赠送");
    }

    @Test
    void confirmRechargeMock_whenBonusDisabled_doesNotGrantBonus() {
        RechargeOrder order = pendingOrder("R-NOBONUS", 10001L);
        order.setAmountCents(10_000);
        when(rechargeOrderRepository.findByIdForUpdate("R-NOBONUS")).thenReturn(Optional.of(order));
        when(systemConfigService.getInt(SystemConfigService.RECHARGE_BONUS_PERCENT, 0)).thenReturn(0);
        PaymentOperation credit = new PaymentOperation();
        credit.setOperationId("BL-CREDIT");
        when(balanceLedgerService.change(10001L, 10_000, "RECHARGE", "R-NOBONUS",
                "recharge-credit:R-NOBONUS", "充值到账（灰度环境测试余额）")).thenReturn(credit);

        var dto = paymentService.confirmRechargeMock(10001L, "R-NOBONUS");

        assertEquals("PAID", dto.status());
        // 关闭态：只有主充值一条流水，行为与接入前逐字节一致。
        verify(balanceLedgerService, times(1))
                .change(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
        verify(balanceLedgerService, never())
                .change(anyLong(), anyInt(), eq("RECHARGE_BONUS"), anyString(), anyString(), anyString());
    }

    @Test
    void confirmRechargeMock_whenBonusRoundsToZero_skipsLedgerCall() {
        RechargeOrder order = pendingOrder("R-ROUND", 10001L);
        order.setAmountCents(9); // 9 分 × 10% = 0.9 -> 0；不得落 0 元流水（change(0) 会 400）
        when(rechargeOrderRepository.findByIdForUpdate("R-ROUND")).thenReturn(Optional.of(order));
        when(systemConfigService.getInt(SystemConfigService.RECHARGE_BONUS_PERCENT, 0)).thenReturn(10);
        PaymentOperation credit = new PaymentOperation();
        credit.setOperationId("BL-CREDIT");
        when(balanceLedgerService.change(10001L, 9, "RECHARGE", "R-ROUND",
                "recharge-credit:R-ROUND", "充值到账（灰度环境测试余额）")).thenReturn(credit);

        var dto = paymentService.confirmRechargeMock(10001L, "R-ROUND");

        assertEquals("PAID", dto.status());
        verify(balanceLedgerService, never())
                .change(anyLong(), anyInt(), eq("RECHARGE_BONUS"), anyString(), anyString(), anyString());
    }

    private static RechargeOrder pendingOrder(String id, Long userId) {
        RechargeOrder order = new RechargeOrder();
        order.setOrderId(id);
        order.setUserId(userId);
        order.setAmountCents(500);
        order.setChannel("WECHAT");
        order.setStatus("PENDING");
        order.setIdempotencyKey("test:" + id);
        return order;
    }

    private static RechargeOrder paidOrder(String id, Long userId, int amount) {
        RechargeOrder order = pendingOrder(id, userId);
        order.setAmountCents(amount);
        order.setStatus("PAID");
        return order;
    }

    // ── 微信 V3 退款结果通知（2026-10-23 商户平台手工退款同步，防幽灵余额）──

    private ObjectNode refundNotify(String outTradeNo, String refundId, String outRefundNo,
                                    String status, int refundCents) {
        var mapper = new ObjectMapper();
        var node = mapper.createObjectNode();
        node.put("out_trade_no", outTradeNo);
        node.put("refund_id", refundId);
        node.put("out_refund_no", outRefundNo);
        node.put("refund_status", status);
        node.putObject("amount").put("refund", refundCents);
        return node;
    }

    @Test
    void handleWeChatRefundNotify_manualRefund_syncsBalance() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-MANUAL", "RF-1", "", "SUCCESS", 100));
        RechargeOrder order = paidOrder("R-MANUAL", 10001L, 100);
        order.setChannel("WECHAT");
        // outRefundNo 为空（商户平台手工退款常态）⇒ 短路不查 selectCount，直接进同步
        when(rechargeOrderRepository.findById("R-MANUAL")).thenReturn(Optional.of(order));
        when(balanceLedgerService.changeTracked(eq(10001L), eq(-100), eq("RECHARGE_REFUND"), eq("R-MANUAL"),
                eq("channel-refund-sync:RF-1"), anyString()))
                .thenReturn(new BalanceLedgerService.AppliedChange(new PaymentOperation(), true));
        when(rechargeOrderRepository.findByIdForUpdate("R-MANUAL")).thenReturn(Optional.of(order));

        paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial");

        verify(balanceLedgerService).changeTracked(eq(10001L), eq(-100), eq("RECHARGE_REFUND"), eq("R-MANUAL"),
                eq("channel-refund-sync:RF-1"), anyString());
        assertEquals("REFUNDED", order.getStatus());
        assertEquals(100, order.getRefundedCents());
    }

    /**
     * MA-269 钉测（2026-11-15）：同一 {@code refund_id} 的**并发**投递。
     *
     * <p>与下面「顺序重投」用例的区别：那一例靠 {@code findByIdempotencyKey} 快速通道拦住
     * （重投时流水早已提交）；并发时两边都还没看到流水，快速通道双双放行。余额侧因幂等键只扣
     * 一次，若单据推进不看 {@code applied}，就会记两次已退额。</p>
     */
    @Test
    void handleWeChatRefundNotify_concurrentDuplicate_ledgerNotApplied_skipsOrderAdvance() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-CONC", "RF-CONC", "", "SUCCESS", 100));
        RechargeOrder order = paidOrder("R-CONC", 10001L, 500);
        order.setChannel("WECHAT");
        when(rechargeOrderRepository.findById("R-CONC")).thenReturn(Optional.of(order));
        when(paymentOperationRepository.findByIdempotencyKey("channel-refund-sync:RF-CONC"))
                .thenReturn(Optional.empty());
        // 账本侧给出权威答案：流水已存在，本次**没有**扣款
        when(balanceLedgerService.changeTracked(eq(10001L), eq(-100), eq("RECHARGE_REFUND"), eq("R-CONC"),
                eq("channel-refund-sync:RF-CONC"), anyString()))
                .thenReturn(new BalanceLedgerService.AppliedChange(new PaymentOperation(), false));

        paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial");

        verify(rechargeOrderRepository, never()).findByIdForUpdate(anyString());
        assertEquals(0, order.getRefundedCents(), "未扣款的那次投递不得累加 refunded_cents");
        assertEquals("PAID", order.getStatus(), "未扣款的那次投递不得把单据推成 REFUNDED");
    }

    @Test
    void handleWeChatRefundNotify_systemInitiated_skipsDebit() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-SYS", "RF-2", "RN-2", "SUCCESS", 100));
        when(paymentOperationRepository.selectCount(any())).thenReturn(1L);

        paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial");

        verify(balanceLedgerService, never())
                .changeTracked(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
        verify(balanceLedgerService, never())
                .changeTracked(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
        verify(rechargeOrderRepository, never()).findById(anyString());
    }

    @Test
    void handleWeChatRefundNotify_abnormal_sendsAlert() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-AB", "RF-3", "", "ABNORMAL", 100));

        paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial");

        verify(opsAlertDispatcher).sendAfterCommit(eq("WECHAT_REFUND_ABNORMAL"), anyString(), contains("R-AB"));
        verify(balanceLedgerService, never())
                .changeTracked(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void handleWeChatRefundNotify_insufficientBalance_alertsInsteadOfThrow() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-POOR", "RF-4", "", "SUCCESS", 100));
        RechargeOrder order = paidOrder("R-POOR", 10001L, 1000);
        order.setChannel("WECHAT");
        when(rechargeOrderRepository.findById("R-POOR")).thenReturn(Optional.of(order));
        when(balanceLedgerService.changeTracked(eq(10001L), eq(-100), eq("RECHARGE_REFUND"), eq("R-POOR"),
                eq("channel-refund-sync:RF-4"), anyString()))
                .thenThrow(new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "余额不足"));

        assertDoesNotThrow(() ->
                paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial"));

        verify(opsAlertDispatcher).sendAfterCommit(eq("WECHAT_REFUND_SYNC_INSUFFICIENT_BALANCE"), anyString(),
                contains("R-POOR"), anyMap());
        verify(rechargeOrderRepository, never()).findByIdForUpdate(anyString());
    }

    /**
     * MA-088 钉测：缺 {@code refund_id} 会让幂等键塌缩成全局字面量
     * {@code channel-refund-sync:null}，且该键不含订单号 ⇒ 不同订单的第二笔退款会被
     * 静默去吞（不退余额但 {@code refunded_cents} 照常推进 = 幽灵余额窗口）。
     * 现行为是「拒绝入账 + 告警 + 仍返回 204 终止微信重投」，三件事一起钉。
     */
    @Test
    void handleWeChatRefundNotify_missingRefundId_rejectsCreditAndAlerts() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-NOID", null, "", "SUCCESS", 100));

        assertDoesNotThrow(() ->
                paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial"));

        verify(opsAlertDispatcher).sendAfterCommit(eq("WECHAT_REFUND_SYNC_MISSING_REFUND_ID"),
                anyString(), contains("R-NOID"));
        verify(balanceLedgerService, never())
                .changeTracked(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
        verify(rechargeOrderRepository, never()).findById(anyString());
    }

    /** {@code refund_id} 是空白串（不是缺失）也必须走同一道闸——判据是 isBlank 半边。 */
    @Test
    void handleWeChatRefundNotify_blankRefundId_rejectsCreditAndAlerts() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-BLANK", "   ", "", "SUCCESS", 100));

        paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial");

        verify(opsAlertDispatcher).sendAfterCommit(eq("WECHAT_REFUND_SYNC_MISSING_REFUND_ID"),
                anyString(), contains("R-BLANK"));
        verify(balanceLedgerService, never())
                .changeTracked(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
    }

    /**
     * P2-6 钉测（2026-11-12）：微信**重投**同一笔退款通知（同 refund_id）时，单据推进也必须幂等。
     *
     * <p>修前症状：余额侧靠账本幂等键去重（不会多扣），但 {@code finalizeChannelPartialRefund}
     * 无条件 `refundedCents += n` ⇒ 重投一次就把同一笔退款记两次、订单提前置 REFUNDED，
     * 账面比渠道多退。修后判据＝同幂等键的账本流水已存在即整段跳过。</p>
     */
    @Test
    void handleWeChatRefundNotify_duplicateDelivery_doesNotDoubleCountRefunded() {
        when(notifyService.parseAndVerify(anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(refundNotify("R-DUP", "RF-DUP", "", "SUCCESS", 100));
        RechargeOrder order = paidOrder("R-DUP", 10001L, 500);
        order.setChannel("WECHAT");
        when(rechargeOrderRepository.findById("R-DUP")).thenReturn(Optional.of(order));
        // 账本里已存在这笔退款的流水 ⇒ 本次是渠道重投
        when(paymentOperationRepository.findByIdempotencyKey("channel-refund-sync:RF-DUP"))
                .thenReturn(Optional.of(new PaymentOperation()));
        // 闸生效时不会走到 finalize；此处 lenient 预置，是为了让「闸被拆掉」时红在金额断言上而不是 404
        lenient().when(rechargeOrderRepository.findByIdForUpdate("R-DUP")).thenReturn(Optional.of(order));

        paymentService.handleWeChatRefundNotify("body", "ts", "nonce", "sig", "serial");

        verify(balanceLedgerService, never())
                .change(any(), anyInt(), anyString(), anyString(), anyString(), anyString());
        assertEquals(0, order.getRefundedCents(), "重投不得二次累加 refunded_cents");
        assertEquals("PAID", order.getStatus(), "重投不得把单据推成 REFUNDED");
        verify(rechargeOrderRepository, never()).findByIdForUpdate(anyString());
    }
}

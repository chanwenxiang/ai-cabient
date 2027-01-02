package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantOrderCorrectionDto;
import com.aicabinet.common.dto.OrderCorrectionActionRequest;
import com.aicabinet.common.dto.OrderCorrectionExtraRefundRequest;
import com.aicabinet.common.dto.UnpaidOrderActionResultDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.MerchantOrderCorrection;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.MerchantOrderCorrectionMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ④ 订单纠错服务资金/状态机回归钉：从真实外层入口跑有状态内存账本与台账（返回副本、模拟 SQL CAS），
 * 覆盖二轮部分退不双扣、超上限 fail-closed 不静默截断、原幂等键重试与崩溃补偿、在途未决阻断、
 * 催缴冷却未送达不假成功、关单守卫、越权先于回放与归属 fail-closed。
 */
@ExtendWith(MockitoExtension.class)
class MerchantOrderCorrectionServiceTest {

    private static final String ORDER_ID = "ORD-CORR-001";

    @Mock private MerchantOrderCorrectionMapper correctionMapper;
    @Mock private CabinetOrderMapper orderMapper;
    @Mock private PaymentOperationMapper paymentOperationMapper;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private OrderPaymentService orderPaymentService;
    @Mock private UnpaidOrderService unpaidOrderService;
    @Mock private OpsRiskAdminService riskAdminService;
    @Mock private DistributedLockService distributedLockService;

    private MerchantOrderCorrectionService service;

    private final Map<Long, MerchantOrderCorrection> table = new HashMap<>();
    private final Map<String, PaymentOperation> paymentOps = new HashMap<>();
    private final Map<String, CabinetOrder> orders = new HashMap<>();
    private final AtomicLong pkSeq = new AtomicLong(100);
    private final AtomicLong idemCalls = new AtomicLong(0);
    private int ledgerNetCents = 10_000; // 支付流水净实收（已扣历史正常退款后的可退余额）

    @BeforeEach
    void setUp() {
        table.clear();
        paymentOps.clear();
        orders.clear();
        ledgerNetCents = 10_000;

        orders.put(ORDER_ID, order(ORDER_ID, "PAID", "DEV-1"));

        service = new MerchantOrderCorrectionService(correctionMapper, orderMapper, paymentOperationMapper,
                permissionService, merchantScopeService, auditService, orderPaymentService,
                unpaidOrderService, riskAdminService, distributedLockService);

        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        lenient().when(orderMapper.selectById(anyString())).thenAnswer(inv -> orders.get(inv.getArgument(0)));

        // 模拟 MyBatis：每次查询返回新实体副本，insert 回写主键，UPDATE 带 CAS 谓词
        lenient().when(correctionMapper.insert(any())).thenAnswer(inv -> {
            MerchantOrderCorrection r = inv.getArgument(0);
            if (r.getCorrectionId() == null) r.setCorrectionId(pkSeq.getAndIncrement());
            table.put(r.getCorrectionId(), copy(r));
            return 1;
        });
        lenient().when(correctionMapper.selectById(anyLong())).thenAnswer(inv ->
                Optional.ofNullable(table.get(inv.getArgument(0))).map(x -> copy(x)).orElse(null));
        lenient().when(correctionMapper.findByClientRequestNo(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            for (MerchantOrderCorrection r : table.values()) {
                if (r.getClientRequestNo().equals(key)) return Optional.of(copy(r));
            }
            return Optional.empty();
        });
        lenient().when(correctionMapper.finishIfPending(anyLong(), anyString(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    long id = inv.getArgument(0);
                    String nextState = inv.getArgument(1);
                    MerchantOrderCorrection cur = table.get(id);
                    if (cur == null || !"PENDING".equals(cur.getCorrectionState())) return 0;
                    cur.setCorrectionState(nextState);
                    cur.setRefundNo(inv.getArgument(2));
                    cur.setResultMessage(inv.getArgument(3));
                    cur.setErrorMessage(inv.getArgument(4));
                    cur.setUpdatedAt(inv.getArgument(5));
                    return 1;
                });
        lenient().when(correctionMapper.reopenIfFailed(anyLong(), any())).thenAnswer(inv -> {
            MerchantOrderCorrection cur = table.get(inv.getArgument(0));
            if (cur == null || !"FAILED".equals(cur.getCorrectionState())) return 0;
            cur.setCorrectionState("PENDING");
            cur.setErrorMessage(null);
            cur.setResultMessage(null);
            cur.setUpdatedAt(inv.getArgument(1));
            return 1;
        });

        // 支付流水账本
        lenient().when(orderPaymentService.netCompletedCents(ORDER_ID)).thenAnswer(inv -> ledgerNetCents);
        lenient().when(paymentOperationMapper.findByIdempotencyKey(anyString())).thenAnswer(inv ->
                Optional.ofNullable(paymentOps.get(inv.getArgument(0))));
        lenient().when(paymentOperationMapper.findByIdempotencyKeyStartingWith(anyString())).thenAnswer(inv -> {
            String prefix = inv.getArgument(0);
            return paymentOps.entrySet().stream()
                    .filter(e -> e.getKey().startsWith(prefix))
                    .map(Map.Entry::getValue)
                    .collect(java.util.stream.Collectors.toList());
        });
        lenient().when(paymentOperationMapper.selectCount(any())).thenAnswer(inv -> {
            long n = paymentOps.values().stream()
                    .filter(p -> ORDER_ID.equals(p.getOrderId())
                            && ("REFUND_INITIATED".equals(p.getStatus())
                            || "REFUND_PROCESSING".equals(p.getStatus())))
                    .count();
            return n;
        });
        // 默认退款执行器：按指定退款幂等键模拟渠道退款落账（可选覆盖注入异常）
        lenient().when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    int amt = inv.getArgument(1);
                    String key = inv.getArgument(3);
                    ledgerNetCents -= amt;
                    PaymentOperation done = new PaymentOperation();
                    done.setOrderId(ORDER_ID);
                    done.setStatus("COMPLETED");
                    done.setOperationType("REFUND");
                    done.setIdempotencyKey(key);
                    done.setGatewayTradeNo("GRF" + Math.abs(key.hashCode()));
                    done.setAmountCents(amt);
                    paymentOps.put(key, done);
                    return true;
                });
    }

    private static CabinetOrder order(String id, String status, String deviceId) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId(id);
        o.setSessionId("SES-" + id);
        o.setMerchantId("M-1");
        o.setDeviceId(deviceId);
        o.setUserId(999L);
        o.setStatus(status);
        o.setTotalAmountCents(10_000);
        return o;
    }

    private static MerchantOrderCorrection copy(MerchantOrderCorrection src) {
        MerchantOrderCorrection dst = new MerchantOrderCorrection();
        org.springframework.beans.BeanUtils.copyProperties(src, dst);
        return dst;
    }

    private static OrderCorrectionExtraRefundRequest refundReq(long amountCents, String requestNo, boolean confirm) {
        return new OrderCorrectionExtraRefundRequest(amountCents, "商品价格错误补差", "PRICE_FIX", requestNo, confirm);
    }

    private static OrderCorrectionActionRequest actionReq(String reason, String requestNo, Boolean confirm) {
        return new OrderCorrectionActionRequest(reason, requestNo, confirm, null, null);
    }

    private List<MerchantOrderCorrection> rowsOfType(String type) {
        List<MerchantOrderCorrection> out = new ArrayList<>();
        for (MerchantOrderCorrection r : table.values()) {
            if (r.getCorrectionType().equals(type)) out.add(r);
        }
        return out;
    }

    // ── 额外退款 ──────────────────────────────────────────────────────────────

    @Test
    void extraRefund_secondRound_notDoubleSubtractingPriorExtraRefund() {
        // 第一笔额外退 3000（原实收 10000，退后净实收 7000）
        MerchantOrderCorrectionDto r1 = service.extraRefund(1L, ORDER_ID, refundReq(3000L, "REQ_RND_001", true));
        assertEquals("SUCCEEDED", r1.correctionState());
        assertEquals(7000, ledgerNetCents);

        // 第二笔额外退 2500：按支付流水净实收 7000 为上限，扣完余 4500（不被台账累计额外退款二次扣减）
        MerchantOrderCorrectionDto r2 = service.extraRefund(1L, ORDER_ID, refundReq(2500L, "REQ_RND_002", true));
        assertEquals("SUCCEEDED", r2.correctionState());
        assertEquals(4500, ledgerNetCents);
        assertEquals(2, rowsOfType("EXTRA_REFUND").size());
        // 两笔走支付层的退款幂等键不同（不同 clientRequestNo）
        verify(orderPaymentService, times(2)).refundOrder(any(), anyInt(), anyString(), anyString());
    }

    @Test
    void extraRefund_overNetChargedLimit_rejected409WithoutCallingChannel() {
        ledgerNetCents = 1500;
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(2000L, "REQ_LIMIT_1", true)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("1500"), ex.getReason());
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());
        assertTrue(rowsOfType("EXTRA_REFUND").isEmpty(), "前置上限拒绝不应留下台账垃圾行，但必须写审计");
        verify(auditService).appendLog(eq(1L), eq("ORDER_CORRECTION_EXTRA_REFUND_REJECTED"),
                eq("ORDER"), eq(ORDER_ID), anyString());
    }

    @Test
    void extraRefund_succeededReplay_sameKeyReturnsSameResultWithoutSecondRefund() {
        MerchantOrderCorrectionDto first = service.extraRefund(1L, ORDER_ID, refundReq(1200L, "REQ_REPLAY_1", true));
        MerchantOrderCorrectionDto replay = service.extraRefund(1L, ORDER_ID, refundReq(1200L, "REQ_REPLAY_1", true));
        assertEquals(first.correctionNo(), replay.correctionNo());
        assertEquals(8800, ledgerNetCents, "幂等回放绝不能二次扣钱");
        verify(orderPaymentService, times(1)).refundOrder(any(), anyInt(), anyString(), anyString());
    }

    @Test
    void extraRefund_sameKeyDifferentAmountOrDifferentOperator_conflict409() {
        service.extraRefund(1L, ORDER_ID, refundReq(1200L, "REQ_DIFF_1", true));
        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(1300L, "REQ_DIFF_1", true)));
        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(2L, ORDER_ID, refundReq(1200L, "REQ_DIFF_1", true)));
        assertEquals(8800, ledgerNetCents);
    }

    @Test
    void extraRefund_timeoutThenLedgerConfirmed_compensatesSuccessWithoutSecondChannelCall() {
        String reqNo = "REQ_TIMEOUT_1";
        // 第一次：渠道/网络异常且未查到 COMPLETED 行 → 台账 FAILED，且保留原幂等键
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), anyString()))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "渠道退款状态未确认（status=UNKNOWN）"));
        ResponseStatusException first = assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(2000L, reqNo, true)));
        assertEquals(HttpStatus.CONFLICT, first.getStatusCode());
        List<MerchantOrderCorrection> afterFirst = rowsOfType("EXTRA_REFUND");
        assertEquals(1, afterFirst.size());
        assertEquals("FAILED", afterFirst.get(0).getCorrectionState());

        // 后台对账已把该笔退款确认入账（COMPLETED 流水落库），但我们的旧实现没读到
        String expectedKey = MerchantOrderCorrectionService.extraRefundIdemKey(ORDER_ID, reqNo);
        PaymentOperation confirmed = new PaymentOperation();
        confirmed.setOrderId(ORDER_ID);
        confirmed.setStatus("COMPLETED");
        confirmed.setOperationType("REFUND");
        confirmed.setIdempotencyKey(expectedKey);
        confirmed.setGatewayTradeNo("GWECHAT000123");
        confirmed.setAmountCents(2000);
        paymentOps.put(expectedKey, confirmed);
        ledgerNetCents -= 2000;

        // 同 clientRequestNo 同参重试：不再调渠道，直接按流水补标 SUCCEEDED 复用原行与原单号
        MerchantOrderCorrectionDto retried = service.extraRefund(1L, ORDER_ID, refundReq(2000L, reqNo, true));
        assertEquals("SUCCEEDED", retried.correctionState());
        assertEquals(afterFirst.get(0).getCorrectionNo(), retried.correctionNo());
        assertEquals("GWECHAT000123", retried.refundNo());
        verify(orderPaymentService, times(1)).refundOrder(any(), anyInt(), anyString(), anyString());
        assertEquals(1, rowsOfType("EXTRA_REFUND").size(), "重试绝不新增第二行台账");
    }

    @Test
    void extraRefund_failedRetryWithoutLedgerRow_reopensSameRowAndReusesSameRefundIdemKey() {
        String reqNo = "REQ_FAIL_RETRY_1";
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), anyString()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "渠道退款结果异常（ABNORMAL）"))
                .thenAnswer(inv -> {
                    ledgerNetCents -= 1500;
                    String key = inv.getArgument(3);
                    PaymentOperation done = new PaymentOperation();
                    done.setOrderId(ORDER_ID);
                    done.setStatus("COMPLETED");
                    done.setOperationType("REFUND");
                    done.setIdempotencyKey(key);
                    // 成功判定以本键流水为准（P1 审查修复）：流水必须带真实金额，与请求一致才标成功
                    done.setAmountCents(1500);
                    paymentOps.put(key, done);
                    return true;
                });

        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true)));
        MerchantOrderCorrectionDto second = service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true));
        assertEquals("SUCCEEDED", second.correctionState());
        assertEquals(1, rowsOfType("EXTRA_REFUND").size());

        org.mockito.ArgumentCaptor<String> keys = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(orderPaymentService, times(2)).refundOrder(any(), eq(1500), anyString(), keys.capture());
        assertEquals(keys.getAllValues().get(0), keys.getAllValues().get(1),
                "失败重试必须复用同一支付层退款幂等键（原 out_refund_no）");
        assertEquals(MerchantOrderCorrectionService.extraRefundIdemKey(ORDER_ID, reqNo) + ":RM1500",
                keys.getAllValues().get(0), "复审③：渠道键按续退金额派生（RM 前缀）");
    }

    @Test
    void extraRefund_unresolvedInFlightRefund_blocksNewAttemptWith409() {
        PaymentOperation inFlight = new PaymentOperation();
        inFlight.setOrderId(ORDER_ID);
        inFlight.setStatus("REFUND_PROCESSING");
        inFlight.setOperationType("REFUND");
        paymentOps.put("PROC-KEY-1", inFlight);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(500L, "REQ_INFLIGHT_1", true)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("在途"), ex.getReason());
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());
        assertTrue(table.isEmpty());
    }

    @Test
    void extraRefund_requiresConfirmPositiveAmountAndScopeBeforeReplay() {
        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(100L, "REQ_CONFIRM_1", false)));
        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(0L, "REQ_CONFIRM_2", true)));
        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(100L, "short", true)));
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());

        // 已有成功回放行，但操作人越权设备范围：归属校验必须先于回放抛 403
        service.extraRefund(1L, ORDER_ID, refundReq(200L, "REQ_SCOPE_OK", true));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "越权"))
                .when(merchantScopeService).requireDeviceAccess(eq(2L), eq("DEV-1"));
        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(2L, ORDER_ID, refundReq(200L, "REQ_SCOPE_OK", true)));
    }

    @Test
    void extraRefund_missingDeviceId_failClosedConflict() {
        orders.get(ORDER_ID).setDeviceId(null);
        assertThrows(ResponseStatusException.class, () ->
                service.extraRefund(1L, ORDER_ID, refundReq(100L, "REQ_NODEV_1", true)));
        verify(merchantScopeService, never()).requireDeviceAccess(anyLong(), anyString());
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());
    }

    @Test
    void extraRefund_doesNotMutateOrderSettlementAndKeepsStatusUntouched() {
        orders.get(ORDER_ID).setStatus("DISPUTED");
        MerchantOrderCorrectionDto r = service.extraRefund(1L, ORDER_ID, refundReq(800L, "REQ_DISPUTED", true));
        assertEquals("SUCCEEDED", r.correctionState());
        assertEquals("DISPUTED", orders.get(ORDER_ID).getStatus(), "MA-300 口径：不在纠错面顺手迁移订单状态");
        assertEquals(800L, r.amountCents());
        assertEquals(ORDER_ID, r.orderId());
        assertEquals(1L, r.operatorId());
        assertTrue(r.clientRequestNo().startsWith("REQ_DISPUTED"));
    }

    // ── 催缴 / 关单 / 拉黑 / 列表 ─────────────────────────────────────────────

    @Test
    void remindUnpaid_cooldownNotNotified_marksFailedAndReturns409NotFakeSuccess() {
        when(unpaidOrderService.remind(1L, ORDER_ID)).thenReturn(
                new UnpaidOrderActionResultDto(ORDER_ID, "PENDING", "30 分钟内已催付，请稍后再试", false, false));
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.remindUnpaid(1L, ORDER_ID, actionReq("催用户尽快付款", "REQ_REMIND_COOL", true)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("30 分钟"));
        List<MerchantOrderCorrection> rows = rowsOfType("UNPAID_REMIND");
        assertEquals(1, rows.size());
        assertEquals("FAILED", rows.get(0).getCorrectionState());
        assertTrue(rows.get(0).getResultMessage().contains("30 分钟"));
        verify(auditService, never()).appendLog(eq(1L), eq("ORDER_CORRECTION_REMIND"), anyString(), anyString(), anyString());
    }

    @Test
    void remindUnpaid_delivered_marksSucceededWithChannelMessageAndRetriesSameKeyReplays() {
        when(unpaidOrderService.remind(1L, ORDER_ID)).thenReturn(
                new UnpaidOrderActionResultDto(ORDER_ID, "PENDING", "催付订阅消息已发送", true, false));
        MerchantOrderCorrectionDto r = service.remindUnpaid(1L, ORDER_ID, actionReq("催用户尽快付款", "REQ_REMIND_OK1", true));
        assertEquals("SUCCEEDED", r.correctionState());
        assertTrue(r.resultMessage().contains("已发送"));
        // 同幂等键回放不再重复发消息
        service.remindUnpaid(1L, ORDER_ID, actionReq("催用户尽快付款", "REQ_REMIND_OK1", true));
        verify(unpaidOrderService, times(1)).remind(1L, ORDER_ID);
    }

    @Test
    void closeOrder_delegatesGuardedCancel_andCrashRetryAfterCancelRecovers() {
        // 第一次 cancel 抛异常（例：并发扣款中），台账记 FAILED
        when(unpaidOrderService.cancel(eq(1L), eq(ORDER_ID), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "该单已有扣款/在途扣款记录，禁止直接关单"))
                .thenReturn(new UnpaidOrderActionResultDto(ORDER_ID, "CANCELLED", "已关单", false, false));

        assertThrows(ResponseStatusException.class, () ->
                service.closeOrder(1L, ORDER_ID, actionReq("用户超时未支付关单", "REQ_CLOSE_001", true)));
        MerchantOrderCorrectionDto ok = service.closeOrder(1L, ORDER_ID, actionReq("用户超时未支付关单", "REQ_CLOSE_001", true));
        assertEquals("SUCCEEDED", ok.correctionState());

        // 🔴 复审⑤改口径：订单已 CANCELLED ⇒ 即使台账遗留同号 PENDING/FAILED 行，
        //    同号重试也一律 409 并落 FAILED，绝不标 SUCCEEDED（关单动作未发生即假功）
        MerchantOrderCorrection orphan = new MerchantOrderCorrection();
        orphan.setCorrectionId(pkSeq.getAndIncrement());
        orphan.setCorrectionNo("OCORPHAN01");
        orphan.setClientRequestNo("REQ_CLOSE_ORPHAN");
        orphan.setCorrectionType("ORDER_CLOSE");
        orphan.setCorrectionState("PENDING");
        orphan.setOrderId(ORDER_ID);
        orphan.setDeviceId("DEV-1");
        orphan.setMerchantId("M-1");
        orphan.setAmountCents(0L);
        orphan.setReason("孤儿行恢复");
        orphan.setOperatorId(1L);
        table.put(orphan.getCorrectionId(), orphan);
        orders.get(ORDER_ID).setStatus("CANCELLED");

        ResponseStatusException again = assertThrows(ResponseStatusException.class,
                () -> service.closeOrder(1L, ORDER_ID, actionReq("孤儿行恢复", "REQ_CLOSE_ORPHAN", true)));
        assertEquals(409, again.getStatusCode().value());
        List<MerchantOrderCorrection> orphanRows = rowsOfType("ORDER_CLOSE").stream()
                .filter(r -> "REQ_CLOSE_ORPHAN".equals(r.getClientRequestNo())).toList();
        assertEquals(1, orphanRows.size());
        assertEquals("FAILED", orphanRows.get(0).getCorrectionState(),
                "复审⑤：遗留 PENDING 行也必须落 FAILED，不得标 SUCCEEDED");
        verify(unpaidOrderService, times(2)).cancel(eq(1L), eq(ORDER_ID), any());
    }

    @Test
    void closeAndRemindAndRefund_requireConfirmBeforeAnyServiceCall() {
        assertThrows(ResponseStatusException.class, () ->
                service.closeOrder(1L, ORDER_ID, actionReq("不想付了关单", "REQ_CFM_CLOSE", false)));
        assertThrows(ResponseStatusException.class, () ->
                service.remindUnpaid(1L, ORDER_ID, actionReq("催一下付款吧", "REQ_CFM_REMIND", null)));
        assertThrows(ResponseStatusException.class, () ->
                service.blacklistUser(1L, ORDER_ID, actionReq("恶意套现用户", "REQ_CFM_BLACK", false)));
        verify(unpaidOrderService, never()).cancel(anyLong(), anyString(), any());
        verify(unpaidOrderService, never()).remind(anyLong(), anyString());
        verify(riskAdminService, never()).addBlacklist(anyLong(), anyLong(), anyString(), any());
    }

    @Test
    void blacklistUser_validatesDaysAndCallsRiskServiceOnceWithAudit() {
        OrderCorrectionActionRequest bad = new OrderCorrectionActionRequest("刷单风险用户", "REQ_BL_DAYS0", true, null, 0);
        assertThrows(ResponseStatusException.class, () -> service.blacklistUser(1L, ORDER_ID, bad));

        OrderCorrectionActionRequest req = new OrderCorrectionActionRequest("刷单风险用户", "REQ_BL_OK_001", true, null, 14);
        MerchantOrderCorrectionDto r = service.blacklistUser(1L, ORDER_ID, req);
        assertEquals("SUCCEEDED", r.correctionState());
        assertEquals("BLACKLIST", r.correctionType());
        verify(riskAdminService, times(1)).addBlacklist(eq(1L), eq(999L), eq("刷单风险用户"), any(Instant.class));
        service.blacklistUser(1L, ORDER_ID, req);
        verify(riskAdminService, times(1)).addBlacklist(anyLong(), anyLong(), anyString(), any());
        assertNotEquals(null, r.clientRequestNo());
    }

    @Test
    void list_emptyDeviceScope_returnsEmptyWithoutQueryingAllRows() {
        when(merchantScopeService.allowedDeviceIds(77L)).thenReturn(Set.of());
        var page = service.list(77L, null, null, null, null, 0, 20);
        assertEquals(0L, page.total());
        assertTrue(page.items().isEmpty());
        verify(correctionMapper, never()).search(any(), any(), any(), any(), any(), anyInt(), anyInt());
        verify(correctionMapper, never()).count(any(), any(), any(), any(), any());
        org.junit.jupiter.api.Assertions.assertNotNull(table);
        assertNull(table.get(-1L));
    }

    // ── 复审③：支付层静默截断部分退 ⇒ 不标 SUCCEEDED，同键续退剩余 ─────────────

    @Test
    void extraRefund_partialTruncatedRefund_marksFailed409_thenRetryCompletesRemainder() {
        String reqNo = "REQ_TRUNC_1";
        // 第一次：渠道只退了 800/1500（静默截断），流水金额 800 落在本键上
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    int amt = 800;
                    String key = inv.getArgument(3);
                    ledgerNetCents -= amt;
                    PaymentOperation done = new PaymentOperation();
                    done.setOrderId(ORDER_ID);
                    done.setStatus("COMPLETED");
                    done.setOperationType("REFUND");
                    done.setIdempotencyKey(key);
                    done.setAmountCents(amt);
                    paymentOps.put(key, done);
                    return true;
                });

        ResponseStatusException first = assertThrows(ResponseStatusException.class,
                () -> service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true)));
        assertEquals(409, first.getStatusCode().value());
        assertTrue(first.getReason().contains("未标成功"), "截断部分退必须明示未标成功");
        List<MerchantOrderCorrection> rows = rowsOfType("EXTRA_REFUND");
        assertEquals(1, rows.size());
        assertEquals("FAILED", rows.get(0).getCorrectionState(), "截断部分退必须落 FAILED，不得 SUCCEEDED");

        // 第二次同号重试：渠道补退剩余 700（流水合计 1500 == 请求额）⇒ 标成功且不双退
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    int amt = 700;
                    String key = inv.getArgument(3);
                    ledgerNetCents -= amt;
                    PaymentOperation done = new PaymentOperation();
                    done.setOrderId(ORDER_ID);
                    done.setStatus("COMPLETED");
                    done.setOperationType("REFUND");
                    done.setIdempotencyKey(key);
                    done.setAmountCents(amt);
                    paymentOps.put(key, done);
                    return true;
                });
        MerchantOrderCorrectionDto retried = service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true));
        assertEquals("SUCCEEDED", retried.correctionState());
        assertEquals(1, rowsOfType("EXTRA_REFUND").size(), "续退必须复用同一台账行");
        // 续退派生键必须同属本 intent 的 :RM 家族（复审③：同键在支付层天然幂等无法续退，
        // 渠道键按剩余金额派生 baseKey+":RM"+剩余，台账同一行 reopen 续退不双退）
        org.mockito.ArgumentCaptor<String> keys = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<Integer> amts = org.mockito.ArgumentCaptor.forClass(Integer.class);
        verify(orderPaymentService, times(2)).refundOrder(any(), amts.capture(), anyString(), keys.capture());
        String baseKey = MerchantOrderCorrectionService.extraRefundIdemKey(ORDER_ID, reqNo);
        assertTrue(keys.getAllValues().get(0).startsWith(baseKey + ":RM"), keys.getAllValues().toString());
        assertTrue(keys.getAllValues().get(1).startsWith(baseKey + ":RM"), keys.getAllValues().toString());
        assertNotEquals(keys.getAllValues().get(0), keys.getAllValues().get(1), "续退键按剩余金额派生");
        assertEquals(1500, amts.getAllValues().get(0), "首轮续退金额=请求额");
        assertEquals(700, amts.getAllValues().get(1), "二轮续退金额=剩余");
    }

    @Test
    void extraRefund_keyRefundedOverRequest_failClosed409ForManualReview() {
        String reqNo = "REQ_OVER_1";
        // 预置本键流水 2000 > 请求 1500（异常数据/误用他号）：fail-closed 转人工
        String key = MerchantOrderCorrectionService.extraRefundIdemKey(ORDER_ID, reqNo);
        PaymentOperation over = new PaymentOperation();
        over.setOrderId(ORDER_ID);
        over.setStatus("COMPLETED");
        over.setOperationType("REFUND");
        over.setIdempotencyKey(key);
        over.setAmountCents(2000);
        paymentOps.put(key, over);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true)));
        assertEquals(409, ex.getStatusCode().value());
        assertTrue(ex.getReason().contains("人工核对"));
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());
    }

    // ── 复审④：本地腿键集全查（mock/支付宝腿），已退满短路不调渠道 ─────────────

    @Test
    void extraRefund_mockLocalLegKey_reconcilesSuccessWithoutChannelCall() {
        String reqNo = "REQ_MOCKLEG_1";
        String baseKey = MerchantOrderCorrectionService.extraRefundIdemKey(ORDER_ID, reqNo);
        PaymentOperation mockLeg = new PaymentOperation();
        mockLeg.setOrderId(ORDER_ID);
        mockLeg.setStatus("COMPLETED");
        mockLeg.setOperationType("REFUND");
        mockLeg.setIdempotencyKey(baseKey + ":MOCK");
        mockLeg.setAmountCents(1500);
        paymentOps.put(baseKey + ":MOCK", mockLeg);

        MerchantOrderCorrectionDto dto = service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true));
        assertEquals("SUCCEEDED", dto.correctionState(), "纯 mock 本地腿（:MOCK 键）流水必须计入本键口径并标成功");
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());
    }

    @Test
    void extraRefund_alipayLegKey_reconcilesSuccessWithoutChannelCall() {
        String reqNo = "REQ_ALILEG_1";
        String baseKey = MerchantOrderCorrectionService.extraRefundIdemKey(ORDER_ID, reqNo);
        PaymentOperation aliLeg = new PaymentOperation();
        aliLeg.setOrderId(ORDER_ID);
        aliLeg.setStatus("COMPLETED");
        aliLeg.setOperationType("REFUND");
        aliLeg.setIdempotencyKey(baseKey + ":ALIPAY");
        aliLeg.setAmountCents(1500);
        paymentOps.put(baseKey + ":ALIPAY", aliLeg);

        MerchantOrderCorrectionDto dto = service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true));
        assertEquals("SUCCEEDED", dto.correctionState(), "拆腿支付宝本地腿（:ALIPAY 键）流水必须计入本键口径");
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());
    }

    @Test
    void extraRefund_alreadyFullyRefunded_shortCircuitsChannelAndMarksSuccess() {
        String reqNo = "REQ_FULL_1";
        String baseKey = MerchantOrderCorrectionService.extraRefundIdemKey(ORDER_ID, reqNo);
        PaymentOperation done = new PaymentOperation();
        done.setOrderId(ORDER_ID);
        done.setStatus("COMPLETED");
        done.setOperationType("REFUND");
        done.setIdempotencyKey(baseKey);
        done.setAmountCents(1500);
        done.setGatewayTradeNo("GWEBASE001");
        paymentOps.put(baseKey, done);

        MerchantOrderCorrectionDto dto = service.extraRefund(1L, ORDER_ID, refundReq(1500L, reqNo, true));
        assertEquals("SUCCEEDED", dto.correctionState());
        assertEquals("GWEBASE001", dto.refundNo(), "对账补标必须带流水真实渠道退款单号");
        // 已退满必须短路：不再调渠道（复审④），也绝不产生第二行台账
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), anyString());
        assertEquals(1, rowsOfType("EXTRA_REFUND").size());
    }

    // ── 复审⑤：已 CANCELLED 关单（首次与同号重试）一律 409 落 FAILED，不得标成功 ──

    @Test
    void closeOrder_alreadyCancelled_firstAndSameNoRetry_always409NeverSucceeds() {
        orders.put(ORDER_ID, order(ORDER_ID, "CANCELLED", "DEV-1"));
        String reqNo = "REQ_CLOSE_CXL_1";

        ResponseStatusException first = assertThrows(ResponseStatusException.class,
                () -> service.closeOrder(1L, ORDER_ID, closeReq(reqNo, true)));
        assertEquals(409, first.getStatusCode().value());
        assertTrue(first.getReason().contains("未执行任何关单或拉黑动作"));
        verify(unpaidOrderService, never()).cancel(anyLong(), anyString(), any());

        // 同号重试：仍 409，台账保持 FAILED，绝不标 SUCCEEDED
        ResponseStatusException second = assertThrows(ResponseStatusException.class,
                () -> service.closeOrder(1L, ORDER_ID, closeReq(reqNo, true)));
        assertEquals(409, second.getStatusCode().value());
        List<MerchantOrderCorrection> rows = rowsOfType("ORDER_CLOSE");
        assertEquals(1, rows.size(), "重试必须复用同一台账行");
        assertEquals("FAILED", rows.get(0).getCorrectionState(), "已关单假成功防线：同号重试不得标 SUCCEEDED");
        verify(unpaidOrderService, times(0)).cancel(anyLong(), anyString(), any());
    }

    @Test
    void closeOrder_blacklistRequestedButNotExecuted_conflictInsteadOfSuccess() {
        // 订单缺用户信息 ⇒ cancel 实际未执行拉黑（blacklisted=false）⇒ 不记成功（复审⑤附带）
        CabinetOrder noUser = order(ORDER_ID, "PENDING", "DEV-1");
        noUser.setUserId(null);
        orders.put(ORDER_ID, noUser);
        when(unpaidOrderService.cancel(anyLong(), anyString(), any()))
                .thenReturn(new UnpaidOrderActionResultDto(ORDER_ID, "CANCELLED",
                        "待支付订单已关闭，库存已回滚（订单缺少用户信息，未执行附带拉黑）", false, false));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.closeOrder(1L, ORDER_ID,
                        new OrderCorrectionActionRequest("运营复核后关闭并拉黑", "REQ_CLOSE_BL_1", true, true, null)));
        assertEquals(409, ex.getStatusCode().value());
        assertTrue(ex.getReason().contains("附带拉黑未执行"));
        List<MerchantOrderCorrection> rows = rowsOfType("ORDER_CLOSE");
        assertEquals(1, rows.size());
        assertEquals("FAILED", rows.get(0).getCorrectionState(), "附带拉黑未执行不得标成功");
    }

    private static OrderCorrectionActionRequest closeReq(String requestNo, boolean confirm) {
        return new OrderCorrectionActionRequest("运营复核后关闭", requestNo, confirm, null, null);
    }
}

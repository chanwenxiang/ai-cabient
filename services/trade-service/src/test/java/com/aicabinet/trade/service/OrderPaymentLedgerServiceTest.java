package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次C拆分第一刀：OrderPaymentLedgerService 自 OrderPaymentService 纯搬移后的口径钉测。
 * 金额全用非零数字挣（lessons #money-proof）。
 */
class OrderPaymentLedgerServiceTest {

    private static PaymentOperation op(String orderId, String type, int cents, String idemKey, Instant at) {
        PaymentOperation op = new PaymentOperation();
        op.setOrderId(orderId);
        op.setOperationType(type);
        op.setAmountCents(cents);
        op.setIdempotencyKey(idemKey);
        op.setCreatedAt(at);
        return op;
    }

    private static OrderPaymentLedgerService serviceReturning(List<PaymentOperation> ops) {
        PaymentOperationMapper mapper = (PaymentOperationMapper) Proxy.newProxyInstance(
                OrderPaymentLedgerServiceTest.class.getClassLoader(),
                new Class<?>[]{PaymentOperationMapper.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findCompletedPaymentOpsByOrderIds", "selectList" -> ops;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return new OrderPaymentLedgerService(mapper);
    }

    @Test
    void completedLedger_aggregatesWithPerRowClamp() {
        var svc = serviceReturning(List.of(
                op("o1", "CHARGE", 1000, "CHARGE:o1", Instant.now()),
                op("o1", "PREAUTH_CAPTURE", -50, "PREAUTH:o1", Instant.now()),
                op("o1", "REFUND", 300, "REFUND:o1:300", Instant.now()),
                op(" ", "CHARGE", 999, "CHARGE:blank", Instant.now()),
                op("o2", "ADJUST_CHARGE", 200, "ADJUST:o2", Instant.now())));

        Map<String, OrderPaymentService.LedgerTotals> out =
                svc.completedLedgerByOrderIds(List.of("o1", "o2"));

        assertEquals(1000, out.get("o1").chargedCents(), "负入账行逐行 clamp 为 0，不抵扣");
        assertEquals(300, out.get("o1").refundedCents());
        assertEquals(200, out.get("o2").chargedCents());
        assertEquals(2, out.size(), "空白 orderId 行跳过");
    }

    @Test
    void completedLedger_emptyInputReturnsEmpty() {
        var svc = serviceReturning(List.of());
        assertTrue(svc.completedLedgerByOrderIds(List.of()).isEmpty());
        assertTrue(svc.completedLedgerByOrderIds(null).isEmpty());
    }

    @Test
    void completedRefundCents_sumsLatestRequestLegsOnly() {
        Instant older = Instant.parse("2026-12-20T00:00:00Z");
        Instant newer = Instant.parse("2026-12-21T00:00:00Z");
        var svc = serviceReturning(List.of(
                op("o1", "REFUND", 400, "REFUND:o1:1000:L:fp1:WECHAT", newer),
                op("o1", "REFUND", 600, "REFUND:o1:1000:L:fp1:BALANCE", newer),
                op("o1", "REFUND", 250, "REFUND:o1:250:L:fp1", older)));

        assertEquals(1000, svc.findCompletedRefundCentsByFingerprint("o1", "fp1"),
                "组合支付按最新一次请求的各腿汇总，不混入历史请求");
    }

    @Test
    void blankFingerprint_shortCircuits() {
        var svc = serviceReturning(List.of(
                op("o1", "REFUND", 400, "REFUND:o1:400:L:fp1", Instant.now())));
        assertEquals(0, svc.findCompletedRefundCentsByFingerprint("o1", " "));
        assertTrue(svc.findCompletedRefundByFingerprint("", "fp1").isEmpty());
    }
}

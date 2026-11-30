package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrderPaymentRefundFingerprintTest {

    private PaymentOperationMapper paymentOperationMapper;
    private OrderPaymentService service;

    @BeforeEach
    void setUp() {
        paymentOperationMapper = mock(PaymentOperationMapper.class);
        service = mock(OrderPaymentService.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service, "paymentOperationRepository", paymentOperationMapper);
    }

    @Test
    void completedRefundCents_sumsChannelAndBalanceLegsForLatestFingerprintRequest() {
        Instant now = Instant.now();
        PaymentOperation channel = op("REFUND:O-1:500:L:fp", 400, now);
        PaymentOperation balance = op("REFUND:O-1:500:L:fp:BALANCE", 100, now.plusSeconds(1));
        PaymentOperation olderRequest = op("REFUND:O-1:300:L:fp", 300, now.minusSeconds(10));
        when(paymentOperationMapper.selectList(any())).thenReturn(List.of(olderRequest, channel, balance));

        assertEquals(500, service.findCompletedRefundCentsByFingerprint("O-1", "fp"));
    }

    @Test
    void completedRefundCents_returnsZeroWhenNoMatchingCompletedRefund() {
        when(paymentOperationMapper.selectList(any())).thenReturn(List.of());

        assertEquals(0, service.findCompletedRefundCentsByFingerprint("O-1", "missing"));
    }

    @Test
    void refundNotificationKey_partialContextMatchesTerminatorSameSourceKey() {
        // WA-063（clientRefundId 版）：支付层 PARTIAL 通知键必须与终结器同源——
        // partialContext 已把 clientRefundId 版 partialToken 存进 resumeToken，
        // refundNotificationKey 复用它即为同源；无 cid 历史路径两侧同为指纹形态。
        var lines = List.of(new com.aicabinet.common.dto.OrderRefundRequest.PartialRefundLine("SKU-A", 1, false));
        var context = RefundResumeService.partialContext("O-P",
                lines, false, 320, "按行退款");
        var prep = prep("O-P", 320, "idem-p", context);

        String payLayerKey = OrderPaymentService.refundNotificationKey(prep);
        // 与终结器 SettlementPartialRefundService.partialNotificationKey(同参) 逐字一致（无 cid=指纹形态）
        assertEquals(RefundResumeService.partialToken("O-P", lines),
                payLayerKey, "历史无 cid 路径：两侧同为指纹形态");
        // 带 cid 路径：per-op 键（:C: 形态）两侧同源——同额同行集二轮退不再互吞
        var contextCid = RefundResumeService.partialContext("O-P",
                lines, false, 320, "按行退款", "CR-1");
        var prepCid = prep("O-P", 320, "idem-p2", contextCid);
        assertEquals("PARTIAL:O-P:C:CR-1", OrderPaymentService.refundNotificationKey(prepCid),
                "带 cid ⇒ per-op 键");
    }

    @Test
    void refundNotificationKey_fullKeepsResumeToken_noContextKeepsIdemKey() {
        // FULL/无上下文路径幂等键形状一字不改（历史重放/对账按原键收敛）。
        var full = RefundResumeService.fullContext("O-F", false, 800, "整单退款");
        assertEquals("FULL:O-F",
                OrderPaymentService.refundNotificationKey(prep("O-F", 800, "idem-f", full)));
        assertEquals("idem-n",
                OrderPaymentService.refundNotificationKey(prep("O-N", 800, "idem-n", null)));
    }

    private static OrderPaymentService.OrderRefundPrep prep(String orderId, int refundCents,
                                                            String idemKey,
                                                            RefundResumeService.OrderRefundContext context) {
        return new OrderPaymentService.OrderRefundPrep(orderId, 10001L, refundCents, refundCents,
                "退款", idemKey, "WECHAT", "PAY-1", 0, false, false)
                .withRefundContext(context);
    }

    private static PaymentOperation op(String idemKey, int amount, Instant createdAt) {
        PaymentOperation op = new PaymentOperation();
        op.setOrderId("O-1");
        op.setOperationType("REFUND");
        op.setStatus("COMPLETED");
        op.setIdempotencyKey(idemKey);
        op.setAmountCents(amount);
        op.setCreatedAt(createdAt);
        return op;
    }
}

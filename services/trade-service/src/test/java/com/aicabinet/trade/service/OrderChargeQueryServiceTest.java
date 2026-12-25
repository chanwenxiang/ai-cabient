package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.payment.AgreementChargeClient;
import com.aicabinet.trade.payment.AlipayPayClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 批次C拆分第二刀：OrderChargeQueryService 自 OrderPaymentService 纯搬移后的状态映射钉测。
 * 金额全用非零数字挣（lessons #money-proof）；渠道 client 用子类 stub，不打网络。
 */
class OrderChargeQueryServiceTest {

    private static PaymentOperation pending(String channel, int chargeCents) {
        PaymentOperation op = new PaymentOperation();
        op.setOrderId("ORD-QUERY-1");
        op.setAttemptedChannel(channel);
        op.setChargeCents(chargeCents);
        return op;
    }

    private static AgreementChargeClient gateway(boolean configured, String status, String tradeNo) {
        return new AgreementChargeClient(null) {
            @Override
            public boolean isConfigured() {
                return configured;
            }

            @Override
            public Optional<ChargeResponse> queryCharge(String chargeIdOrOutNo) {
                return status == null ? Optional.empty() : Optional.of(new ChargeResponse(tradeNo, status));
            }
        };
    }

    private static AlipayPayClient alipay(boolean configured, String json) {
        return new AlipayPayClient(null, null, null) {
            @Override
            public boolean isConfigured() {
                return configured;
            }

            @Override
            public com.fasterxml.jackson.databind.JsonNode queryByOutTradeNo(String outTradeNo) {
                try {
                    return new ObjectMapper().readTree(json);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
    }

    @Test
    void parseYuanCents_boundaries() {
        assertEquals(1234, OrderChargeQueryService.parseYuanCents("12.34"));
        assertEquals(1, OrderChargeQueryService.parseYuanCents("0.01"));
        assertEquals(1200, OrderChargeQueryService.parseYuanCents("12"));
        assertNull(OrderChargeQueryService.parseYuanCents(null));
        assertNull(OrderChargeQueryService.parseYuanCents("  "));
        assertNull(OrderChargeQueryService.parseYuanCents("not-a-number"));
        assertNull(OrderChargeQueryService.parseYuanCents("99999999999.99"));
    }

    @Test
    void wechatGateway_successAndFailedMapping() {
        OrderChargeQueryService ok = new OrderChargeQueryService(null, gateway(true, "SUCCESS", "GW-TRADE-9"));
        var r = ok.queryPendingCharge(pending("wechat", 3456));
        assertEquals(OrderPaymentService.ChargeQueryStatus.SUCCESS, r.status());
        assertEquals("GW-TRADE-9", r.tradeNo());
        assertEquals(3456, r.amountCents());

        OrderChargeQueryService closed = new OrderChargeQueryService(null, gateway(true, "CLOSED", null));
        assertEquals(OrderPaymentService.ChargeQueryStatus.FAILED,
                closed.queryPendingCharge(pending("WECHAT", 3456)).status());

        OrderChargeQueryService empty = new OrderChargeQueryService(null, gateway(true, null, null));
        assertEquals(OrderPaymentService.ChargeQueryStatus.UNKNOWN,
                empty.queryPendingCharge(pending("WECHAT", 3456)).status());
    }

    @Test
    void alipayNative_successAmountChecked() {
        String json = "{\"trade_status\":\"TRADE_SUCCESS\",\"trade_no\":\"ALI-TRADE-7\",\"total_amount\":\"34.56\"}";
        OrderChargeQueryService svc = new OrderChargeQueryService(alipay(true, json), gateway(false, null, null));
        var r = svc.queryPendingCharge(pending("ALIPAY", 3456));
        assertEquals(OrderPaymentService.ChargeQueryStatus.SUCCESS, r.status());
        assertEquals(3456, r.amountCents());

        // 金额不一致绝不判成功（防错单补收口），降 UNKNOWN 留人工/下一轮。
        var mismatch = svc.queryPendingCharge(pending("ALIPAY", 3400));
        assertEquals(OrderPaymentService.ChargeQueryStatus.UNKNOWN, mismatch.status());
    }

    @Test
    void alipayBothFailed_onlyThenFailed() {
        String json = "{\"trade_status\":\"TRADE_CLOSED\"}";
        OrderChargeQueryService both = new OrderChargeQueryService(alipay(true, json), gateway(true, "FAILED", null));
        assertEquals(OrderPaymentService.ChargeQueryStatus.FAILED,
                both.queryPendingCharge(pending("ALIPAY", 3456)).status());

        // 网关未配置（UNKNOWN）+ native 失败 != 双失败，仍 UNKNOWN。
        OrderChargeQueryService oneSide = new OrderChargeQueryService(alipay(true, json), gateway(false, null, null));
        assertEquals(OrderPaymentService.ChargeQueryStatus.UNKNOWN,
                oneSide.queryPendingCharge(pending("ALIPAY", 3456)).status());
    }

    @Test
    void blankOrUnknownChannel_unknown() {
        OrderChargeQueryService svc = new OrderChargeQueryService(null, null);
        assertEquals(OrderPaymentService.ChargeQueryStatus.UNKNOWN,
                svc.queryPendingCharge(pending(null, 3456)).status());
        assertEquals(OrderPaymentService.ChargeQueryStatus.UNKNOWN,
                svc.queryPendingCharge(pending("BALANCE", 3456)).status());
    }
}

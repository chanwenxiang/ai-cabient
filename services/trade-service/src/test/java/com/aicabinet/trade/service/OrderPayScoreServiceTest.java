package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次C拆分第三刀：OrderPayScoreService 自 OrderPaymentService 纯搬移后的痕迹/取消钉测。
 * 金额用非零数字（lessons #money-proof）；mapper 用动态代理 stub，告警用子类 stub。
 */
class OrderPayScoreServiceTest {

    private final List<PayScoreOrder> inserted = new ArrayList<>();
    private final List<PayScoreOrder> updated = new ArrayList<>();
    private List<PayScoreOrder> byOrderId = List.of();
    private final List<String> alerts = new ArrayList<>();

    private PayScoreOrderMapper mapper() {
        return (PayScoreOrderMapper) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PayScoreOrderMapper.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "insert" -> {
                            inserted.add((PayScoreOrder) args[0]);
                            return 1;
                        }
                        case "updateById" -> {
                            updated.add((PayScoreOrder) args[0]);
                            return 1;
                        }
                        case "findByOrderId" -> {
                            return byOrderId;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private OpsAlertDispatcher alerts() {
        return new OpsAlertDispatcher(null, RestClient.builder(), null) {
            @Override
            public void sendAfterCommit(String type, String title, String message) {
                alerts.add(type);
            }
        };
    }

    private OrderPayScoreService service() {
        return new OrderPayScoreService(mapper(), alerts());
    }

    private static CabinetOrder order() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("ORD-PS-1");
        order.setUserId(42L);
        return order;
    }

    private static UserInfo user() {
        UserInfo user = new UserInfo();
        user.setWxOpenId("openid-1");
        user.setPayscoreContractId("contract-1");
        return user;
    }

    @Test
    void recordWechatCharge_persistsTraceWithActualCents() {
        service().recordPayScoreOrder(order(), user(),
                new PayScoreService.ChargeResult(PayChannels.WECHAT, "trade-1"), 3456);
        assertEquals(1, inserted.size());
        PayScoreOrder row = inserted.get(0);
        assertNotNull(row.getPayscoreOrderId());
        assertEquals("ORD-PS-1", row.getOrderId());
        assertEquals(3456, row.getTotalAmountCents());
        assertEquals(3456, row.getActualAmountCents());
        assertEquals("DONE", row.getOrderState());
        assertEquals("openid-1", row.getOpenId());
        assertEquals("contract-1", row.getServiceId());
    }

    @Test
    void recordNonWechatCharge_skipsTrace() {
        service().recordPayScoreOrder(order(), user(),
                new PayScoreService.ChargeResult(PayChannels.ALIPAY, "trade-2"), 3456);
        assertTrue(inserted.isEmpty());
    }

    @Test
    void cancelDoneOrder_marksRefundRequiredAndAlerts() {
        PayScoreOrder done = new PayScoreOrder();
        done.setPayscoreOrderId("ps-1");
        done.setOrderState("DONE");
        byOrderId = List.of(done);
        service().cancelPayScoreOrdersForSession("ORD-PS-1");
        assertEquals("REFUND_REQUIRED", done.getOrderState());
        assertEquals(1, updated.size());
        assertEquals(List.of("PAYSCORE_ORDER_REFUND_REQUIRED"), alerts);
    }

    @Test
    void cancelOpenOrder_marksCancelledWithoutAlert_andTerminalStatesUntouched() {
        PayScoreOrder open = new PayScoreOrder();
        open.setPayscoreOrderId("ps-2");
        open.setOrderState("CREATED");
        PayScoreOrder cancelled = new PayScoreOrder();
        cancelled.setPayscoreOrderId("ps-3");
        cancelled.setOrderState("CANCELLED");
        PayScoreOrder refundRequired = new PayScoreOrder();
        refundRequired.setPayscoreOrderId("ps-4");
        refundRequired.setOrderState("REFUND_REQUIRED");
        byOrderId = List.of(open, cancelled, refundRequired);
        service().cancelPayScoreOrdersForSession("ORD-PS-1");
        assertEquals("CANCELLED", open.getOrderState());
        assertEquals(1, updated.size());
        assertTrue(alerts.isEmpty());
    }

    @Test
    void cancelBlankOrderId_noop() {
        service().cancelPayScoreOrdersForSession(" ");
        assertTrue(updated.isEmpty());
        assertTrue(alerts.isEmpty());
    }
}

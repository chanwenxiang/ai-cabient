package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * I3 / 对照 I4：PENDING/已扣库订单 WAIVE 回库 vs 仅退款不回库。
 */
@ExtendWith(MockitoExtension.class)
class SettlementWaiveInventoryTest {

    @Mock CabinetOrderMapper orderRepository;
    @Mock InventoryService inventoryService;
    @Mock OrderPaymentService orderPaymentService;
    @Mock RevenueSplitService revenueSplitService;
    @Mock CouponService couponService;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock DistributedLockService distributedLockService;
    @Mock NotificationService notificationService;

    SettlementService settlementService;

    @BeforeEach
    void setUp() {
        SettlementWaiveRefundService waiveRefundService = new SettlementWaiveRefundService(
                sessionRepository, orderRepository, null,
                orderPaymentService, inventoryService, revenueSplitService,
                distributedLockService, couponService,
                org.mockito.Mockito.mock(PlatformCouponCostLedgerService.class), null);
        org.springframework.test.util.ReflectionTestUtils.setField(waiveRefundService, "self", waiveRefundService);
        org.springframework.test.util.ReflectionTestUtils.setField(waiveRefundService, "notificationService", notificationService);
        settlementService = new SettlementService(
                sessionRepository, orderRepository,
                waiveRefundService, null, null, null, null,
                null, distributedLockService);
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        lenient().when(sessionRepository.findByIdForUpdate(anyString())).thenAnswer(inv -> {
            ShoppingSession s = new ShoppingSession();
            s.setSessionId(inv.getArgument(0));
            return Optional.of(s);
        });
        lenient().when(sessionRepository.findById(anyString())).thenAnswer(inv -> {
            ShoppingSession s = new ShoppingSession();
            s.setSessionId(inv.getArgument(0));
            return Optional.of(s);
        });
    }

    /** I3: WAIVE 默认回库 → restoreForOrder，不写 REFUND_KEPT。 */
    @Test
    void waiveAndRefund_restoreTrue_restoresInventory_notKeptGoods() {
        ShoppingSession session = session("S-I3");
        CabinetOrder order = deductedOrder("O-I3", "S-I3");

        when(orderRepository.findBySessionId("S-I3")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-I3")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-I3")).thenReturn(0);
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(inventoryService).restoreForOrder(anyString(), anyList(), anyMap(), anyString());
        doNothing().when(revenueSplitService).voidSplitOnFullRefund("O-I3", "MERCHANT");

        int refunded = settlementService.waiveAndRefund(session, true);

        assertEquals(0, refunded);
        assertFalse(order.isInventoryDeducted());
        assertEquals("REFUNDED", order.getStatus());
        verify(inventoryService).restoreForOrder(
                eq("CAB-001"),
                argThat(items -> items.size() == 1
                        && "SKU-A".equals(items.get(0).skuId())
                        && items.get(0).quantity() == 2),
                argThat(batches -> "BATCH-A".equals(batches.get("SKU-A"))),
                eq("O-I3"));
        verify(inventoryService, never()).recordRefundKeptGoods(anyString(), anyList(), anyMap(), anyString());
        verify(revenueSplitService).voidSplitOnFullRefund("O-I3", "MERCHANT");
    }

    /** I4 对照: restore=false → REFUND_KEPT，保持 inventoryDeducted。 */
    @Test
    void waiveAndRefund_restoreFalse_recordsKeptGoods_keepsDeductedFlag() {
        ShoppingSession session = session("S-I4");
        CabinetOrder order = deductedOrder("O-I4", "S-I4");

        when(orderRepository.findBySessionId("S-I4")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-I4")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-I4")).thenReturn(0);
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(inventoryService).recordRefundKeptGoods(anyString(), anyList(), anyMap(), anyString());
        doNothing().when(revenueSplitService).voidSplitOnFullRefund("O-I4", "MERCHANT");

        settlementService.waiveAndRefund(session, false);

        org.junit.jupiter.api.Assertions.assertTrue(order.isInventoryDeducted());
        verify(inventoryService).recordRefundKeptGoods(
                eq("CAB-001"),
                anyList(),
                argThat(batches -> "BATCH-A".equals(batches.get("SKU-A"))),
                eq("O-I4"));
        verify(inventoryService, never()).restoreForOrder(anyString(), anyList(), anyMap(), anyString());
    }

    @Test
    void waiveAndRefund_retryAfterRefundFailure_recordsKeptGoodsOnlyOnce() {
        ShoppingSession session = session("S-KEPT-RETRY");
        CabinetOrder order = deductedOrder("O-KEPT-RETRY", "S-KEPT-RETRY");
        when(orderRepository.findBySessionId("S-KEPT-RETRY")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-KEPT-RETRY")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-KEPT-RETRY")).thenReturn(700);
        when(orderPaymentService.refundOrder(any(), eq(700), anyString(), any(), any()))
                .thenReturn(false, true);
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> settlementService.waiveAndRefund(session, false));
        verify(inventoryService, never()).recordRefundKeptGoods(anyString(), anyList(), anyMap(), anyString());

        settlementService.waiveAndRefund(session, false);
        verify(inventoryService).recordRefundKeptGoods(anyString(), anyList(), anyMap(), eq("O-KEPT-RETRY"));
        assertEquals("REFUNDED", order.getStatus());
    }

    @Test
    void waiveAndRefund_mockOrBalanceRefund_notifiesOnlyAfterTerminalOrderSave() {
        ShoppingSession session = session("S-NOTIFY");
        CabinetOrder order = deductedOrder("O-NOTIFY", "S-NOTIFY");
        order.setInventoryDeducted(false);
        order.setPayChannel("MOCK");

        when(orderRepository.findBySessionId("S-NOTIFY")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-NOTIFY")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-NOTIFY")).thenReturn(500);
        when(orderPaymentService.refundOrder(eq(order), eq(500), anyString(), any(), any()))
                .thenAnswer(inv -> {
                    order.setRefundedCents(500);
                    return true;
                });
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(revenueSplitService).voidSplitOnFullRefund("O-NOTIFY", "MERCHANT");

        int refunded = settlementService.waiveAndRefund(session, false);

        assertEquals(500, refunded);
        assertEquals("REFUNDED", order.getStatus());
        org.mockito.InOrder ordered = org.mockito.Mockito.inOrder(orderRepository, notificationService);
        ordered.verify(orderRepository).save(order);
        ordered.verify(notificationService).notifyRefundAfterCommit(10001L, "O-NOTIFY", 500, true,
                "FULL:O-NOTIFY");
    }

    private static ShoppingSession session(String id) {
        ShoppingSession s = new ShoppingSession();
        s.setSessionId(id);
        return s;
    }

    private static CabinetOrder deductedOrder(String orderId, String sessionId) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId(orderId);
        order.setSessionId(sessionId);
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setTotalAmountCents(700);
        order.setStatus("PENDING");
        order.setInventoryDeducted(true);
        CabinetOrderLine line = new CabinetOrderLine();
        line.setSkuId("SKU-A");
        line.setSkuName("A");
        line.setQuantity(2);
        line.setUnitPriceCents(350);
        line.setLineAmountCents(700);
        line.setBatchNo("BATCH-A");
        order.setLines(new ArrayList<>(List.of(line)));
        return order;
    }
}

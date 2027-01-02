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
        // P1-2（2026-12-31）：有效实收单源在 mock 下按同式实现 max(流水净额, 冻结实收−已退)，
        // 避免单测口径与 OrderPaymentLedgerService.effectivePaidNetCents 漂移。
        // P1-3（2026-12-31 复审）：应退总额 = 可原路退（流水毛额 − 已退），mock 下按同式委托
        lenient().when(orderPaymentService.refundableCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return 0;
            }
            int charged = orderPaymentService.chargedCompletedCents(o.getOrderId());
            int refunded = Math.max(o.getRefundedCents(), orderPaymentService.refundedCompletedCents(o.getOrderId()));
            if (charged > 0) {
                return Math.max(0, charged - refunded);
            }
            return Math.max(0, orderPaymentService.netCompletedCents(o.getOrderId()));
        });
        lenient().when(orderPaymentService.effectivePaidNetCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return 0;
            }
            // A（2026-12-31 第三轮复审）：单源 = max(0, max(流水毛额, 冻结实收) − max(流水退款, 订单列已退))
            // —— 必须扣「订单列已退」的 excess（流水无 REFUND 行时旧口径会多算）。
            int charged = orderPaymentService.chargedCompletedCents(o.getOrderId());
            int ledgerRefunded = orderPaymentService.refundedCompletedCents(o.getOrderId());
            int ledgerNet = orderPaymentService.netCompletedCents(o.getOrderId());
            int ledgerGross = charged > 0 ? charged : Math.max(0, ledgerNet + ledgerRefunded);
            int gross = Math.max(Math.max(0, ledgerGross), Math.max(0, o.getPaidAmountCents()));
            int refunded = Math.max(Math.max(0, ledgerRefunded), Math.max(0, o.getRefundedCents()));
            return Math.max(0, gross - refunded);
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

    /**
     * P1-3（2026-12-31 复审）：混合形态（流水 600 + 无流水冻结基数 400）免单——
     * 只退流水能退的 600，refunded_cents 只能写 600（不得写成 1000 的虚假已退），
     * 400 的免除部分落 HIGH 卡转人工。
     */
    @Test
    void waiveAndRefund_mixedForm_refundsLedgerPartOnly_andNeverInflatesRefundedCents() {
        ShoppingSession session = session("S-MIX");
        CabinetOrder order = deductedOrder("O-MIX", "S-MIX");
        order.setPaidAmountCents(1000);
        order.setRefundedCents(0);
        order.setInventoryDeducted(false);

        when(orderRepository.findBySessionId("S-MIX")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-MIX")).thenReturn(Optional.of(order));
        // 流水：CHARGE 600（可退 600）；冻结实收 1000（含 400 无流水基数）
        when(orderPaymentService.netCompletedCents("O-MIX")).thenReturn(600);
        when(orderPaymentService.chargedCompletedCents("O-MIX")).thenReturn(600);
        when(orderPaymentService.refundOrder(any(), eq(600), anyString(), any(), any()))
                .thenAnswer(inv -> {
                    order.setRefundedCents(order.getRefundedCents() + 600);
                    return true;
                });
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(revenueSplitService).voidSplitOnFullRefund("O-MIX", "MERCHANT");

        int refunded = settlementService.waiveAndRefund(session, false);

        assertEquals(600, refunded, "只退流水能退的 600（不得把 1000 当退款额）");
        assertEquals(600, order.getRefundedCents(), "refunded_cents 只能写实际退回去的 600");
        assertEquals("REFUNDED", order.getStatus());
    }

    /**
     * A（2026-12-31 第三轮复审）：订单列已退 300、流水只有 CHARGE 1000（无 REFUND 行）时，
     * 有效实收必须扣这 300（=700）⇒ 免单免除额 waived=0，不得虚高成 300。
     */
    @Test
    void waiveAndRefund_excessRefundColumn_doesNotInflateWaivedAmount() {
        ShoppingSession session = session("S-EXC");
        CabinetOrder order = deductedOrder("O-EXC", "S-EXC");
        order.setPaidAmountCents(1000);
        order.setRefundedCents(300);
        order.setInventoryDeducted(false);

        when(orderRepository.findBySessionId("S-EXC")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-EXC")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-EXC")).thenReturn(1000);
        when(orderPaymentService.chargedCompletedCents("O-EXC")).thenReturn(1000);
        when(orderPaymentService.refundOrder(any(), eq(700), anyString(), any(), any()))
                .thenAnswer(inv -> {
                    order.setRefundedCents(order.getRefundedCents() + 700);
                    return true;
                });
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(revenueSplitService).voidSplitOnFullRefund("O-EXC", "MERCHANT");

        int refunded = settlementService.waiveAndRefund(session, false);

        assertEquals(700, refunded, "应退 = 流水毛额 1000 − 订单列已退 300 = 700（不得按 1000 退）");
        assertEquals(1000, order.getRefundedCents(), "已退 300 + 本次 700 = 1000，不超过毛额");
        assertEquals("REFUNDED", order.getStatus());
    }

    /**
     * P1-3：纯免除形态（只有冻结基数 300、无流水）——一分钱也退不回去，不得调用退款，
     * refunded_cents 必须保持 0（不得写虚假已退），状态照常 REFUNDED（免单成立）。
     */
    @Test
    void waiveAndRefund_unmaterializedBaseOnly_waivesWithoutRefundingOrInflatingRefunded() {
        ShoppingSession session = session("S-BASE");
        CabinetOrder order = deductedOrder("O-BASE", "S-BASE");
        order.setPaidAmountCents(300);
        order.setRefundedCents(0);
        order.setInventoryDeducted(false);

        when(orderRepository.findBySessionId("S-BASE")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-BASE")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-BASE")).thenReturn(0);
        when(orderPaymentService.chargedCompletedCents("O-BASE")).thenReturn(0);
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(revenueSplitService).voidSplitOnFullRefund("O-BASE", "MERCHANT");

        int refunded = settlementService.waiveAndRefund(session, false);

        assertEquals(0, refunded, "无流水可退：不产生退款额");
        assertEquals(0, order.getRefundedCents(), "不得把 300 的冻结基数写成已退");
        assertEquals("REFUNDED", order.getStatus(), "免单仍成立（订单置 REFUNDED）");
        verify(orderPaymentService, never()).refundOrder(any(), org.mockito.ArgumentMatchers.anyInt(), anyString(), any(), any());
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

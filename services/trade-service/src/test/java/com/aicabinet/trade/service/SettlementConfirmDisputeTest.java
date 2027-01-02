package com.aicabinet.trade.service;

import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SettlementConfirmDisputeTest {

    @Mock CabinetOrderMapper orderRepository;
    @Mock CabinetOrderLineMapper orderLineRepository;
    @Mock SkuCatalogMapper skuCatalogRepository;
    @Mock DeviceSlotMapper slotRepository;
    @Mock MerchantSkuPricingService skuPricingService;
    @Mock MemberService memberService;
    @Mock UserValidationService userValidationService;
    @Mock InventoryService inventoryService;
    @Mock OrderPaymentService orderPaymentService;
    @Mock RevenueSplitService revenueSplitService;
    @Mock CouponService couponService;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock DistributedLockService distributedLockService;
    @Mock DisplaySnapshotHelper displaySnapshotHelper;

    SettlementService settlementService;
    SettlementConfirmDisputeService confirmDisputeService;

    @BeforeEach
    void setUp() {
        var orderViewAssembler = new com.aicabinet.trade.service.view.OrderViewAssembler();
        SettlementOrderSupport orderSupport = new SettlementOrderSupport(
                skuCatalogRepository, orderRepository, orderLineRepository, slotRepository,
                skuPricingService, memberService, couponService, null,
                revenueSplitService, orderPaymentService, null, orderViewAssembler, null);
        settlementService = new SettlementService(
                sessionRepository, orderRepository,
                null, null, null, null, null,
                orderSupport, distributedLockService);
        SettlementConfirmDisputeService confirmSvc = new SettlementConfirmDisputeService(
                sessionRepository, orderRepository, orderPaymentService, inventoryService,
                userValidationService, revenueSplitService,
                org.mockito.Mockito.mock(OpsAlertDispatcher.class),
                org.mockito.Mockito.mock(OpsExceptionService.class),
                settlementService, orderSupport, couponService,
                org.mockito.Mockito.mock(PlatformCouponCostLedgerService.class), null);
        this.confirmDisputeService = confirmSvc;
        org.springframework.test.util.ReflectionTestUtils.setField(confirmSvc, "self", confirmSvc);
        org.springframework.test.util.ReflectionTestUtils.setField(
                settlementService, "settlementConfirmDisputeService", confirmSvc);
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        lenient().when(sessionRepository.findByIdForUpdate(anyString())).thenAnswer(inv -> {
            ShoppingSession s = new ShoppingSession();
            s.setSessionId(inv.getArgument(0));
            s.setUserId(10001L);
            s.setDeviceId("CAB-1");
            return Optional.of(s);
        });
        lenient().when(sessionRepository.findById(anyString())).thenAnswer(inv -> {
            ShoppingSession s = new ShoppingSession();
            s.setSessionId(inv.getArgument(0));
            s.setUserId(10001L);
            s.setDeviceId("CAB-1");
            return Optional.of(s);
        });
        lenient().when(revenueSplitService.findStatusByOrderId(anyString())).thenReturn(Optional.empty());
        // A1 残留1（2027-01-02 复审）：prepare 按有效实收定 delta、finalize(DISPUTED→PAID) 按独立净实收
        // 判足额证据。本类夹具里原单已付足原价 ⇒ effective == 当前 total（prepare 调用发生在改单前）。
        lenient().when(orderPaymentService.effectivePaidNetCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            return o == null ? 0 : o.getTotalAmountCents();
        });
        lenient().when(orderPaymentService.independentNetReceivedCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            return o == null ? 0 : o.getTotalAmountCents();
        });
    }

    @Test
    void confirmDisputedItems_increase_callsAdjustSplitWithOriginalPayable() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D1");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D1");
        order.setSessionId("S-D1");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(400);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));

        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("A");

        when(orderRepository.findBySessionId("S-D1")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-D1")).thenReturn(Optional.of(order));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(userValidationService.canChargeViaPasswordFree(10001L, null)).thenReturn(true);
        when(inventoryService.adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any())).thenReturn(Map.of());
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderPaymentService).applyPaymentDelta(any(), anyInt());

        var result = settlementService.confirmDisputedItems(
                session,
                List.of(new RecognizedItem("SKU-A", 2, 1f)));

        assertEquals(400, result.originalAmountCents());
        assertEquals(800, result.finalAmountCents());
        assertEquals(400, result.adjustmentCents());
        assertEquals("PAID", order.getStatus());
        verify(revenueSplitService).adjustSplitAfterOrderChange(order, 400, "MERCHANT");
        verify(orderPaymentService).applyPaymentDelta(order, 400);
    }

    @Test
    void confirmDisputedItems_decrease_callsAdjustSplitWithOriginalPayable() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D2");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D2");
        order.setSessionId("S-D2");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(800);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 2, 400))));

        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("A");

        when(orderRepository.findBySessionId("S-D2")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-D2")).thenReturn(Optional.of(order));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(inventoryService.adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any())).thenReturn(Map.of());
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderPaymentService).applyPaymentDelta(any(), eq(-400));

        var result = settlementService.confirmDisputedItems(
                session,
                List.of(new RecognizedItem("SKU-A", 1, 1f)));

        assertEquals(800, result.originalAmountCents());
        assertEquals(400, result.finalAmountCents());
        assertEquals(-400, result.adjustmentCents());
        verify(revenueSplitService).adjustSplitAfterOrderChange(order, 800, "MERCHANT");
        verify(orderPaymentService).applyPaymentDelta(order, -400);
    }

    @Test
    void confirmDisputedItems_withCoupon_recalculatesPayableAndAdjustsSplit() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D3");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D3");
        order.setSessionId("S-D3");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        order.setCouponId(99L);
        order.setCouponDiscountCents(200);
        order.setOriginalAmountCents(800);
        order.setTotalAmountCents(600);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 2, 400))));

        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("A");

        when(orderRepository.findBySessionId("S-D3")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-D3")).thenReturn(Optional.of(order));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(couponService.discountForOrderCoupon(99L, 1200)).thenReturn(200);
        when(userValidationService.canChargeViaPasswordFree(10001L, null)).thenReturn(true);
        when(inventoryService.adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any())).thenReturn(Map.of());
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderPaymentService).applyPaymentDelta(any(), eq(400));

        var result = settlementService.confirmDisputedItems(
                session,
                List.of(new RecognizedItem("SKU-A", 3, 1f)));

        assertEquals(600, result.originalAmountCents());
        assertEquals(1000, result.finalAmountCents());
        assertEquals(400, result.adjustmentCents());
        assertEquals(200, order.getCouponDiscountCents());
        verify(revenueSplitService).adjustSplitAfterOrderChange(order, 600, "MERCHANT");
    }

    /**
     * MA-029 方案 A（①是权威口径）：会员折扣只在单价里生效<b>一次</b>。
     * 目录价 400 → 会员价 392（SILVER 2%）；争议改成 3 件 ⇒ 行合计 1176、应付 = 行合计 − 券 = 1176。
     * 旧 ②口径会拿留档列 `member_discount_cents` 再减一次（1176 − 24 = 1152）＝重复扣减少收 24 分。
     */
    @Test
    void confirmDisputedItems_memberDiscountAppliedOnceNotTwice() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D4");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D4");
        order.setSessionId("S-D4");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        // 原单：2 件会员价 392 ⇒ 行合计 784；会员留档 16（Σ(400−392)×2）、毛额 800
        order.setMemberDiscountCents(16);
        order.setGrossAmountCents(800);
        order.setOriginalAmountCents(784);
        order.setTotalAmountCents(784);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 2, 392))));

        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("A");

        when(orderRepository.findBySessionId("S-D4")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-D4")).thenReturn(Optional.of(order));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(392);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(userValidationService.canChargeViaPasswordFree(10001L, null)).thenReturn(true);
        when(inventoryService.adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any())).thenReturn(Map.of());
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderPaymentService).applyPaymentDelta(any(), eq(392));

        var result = settlementService.confirmDisputedItems(
                session,
                List.of(new RecognizedItem("SKU-A", 3, 1f)));

        assertEquals(784, result.originalAmountCents());
        assertEquals(1176, result.finalAmountCents());
        assertEquals(392, result.adjustmentCents());
        // 留档列随新行重算：Σ(400−392)×3 = 24，毛额 1200
        assertEquals(24, order.getMemberDiscountCents());
        assertEquals(1200, order.getGrossAmountCents());
        // 应付里会员只减过一次：恒等式 gross − member − activity − coupon = total
        assertEquals(1200 - 24 - 0 - 0, order.getTotalAmountCents());
        assertEquals(1176, order.getTotalAmountCents());
        verify(revenueSplitService).adjustSplitAfterOrderChange(order, 784, "MERCHANT");
    }

    /** D3: CONFIRM 加价余额不足 → 412；库存与支付未动。 */
    @Test
    void confirmDisputedItems_increase_balanceInsufficient_skipsInventoryAndPayment() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D3-BAL");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D3-BAL");
        order.setSessionId("S-D3-BAL");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(400);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));

        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("A");

        when(orderRepository.findBySessionId("S-D3-BAL")).thenReturn(Optional.of(order));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(userValidationService.canChargeViaPasswordFree(10001L, null)).thenReturn(false);
        org.mockito.Mockito.doThrow(new BalanceInsufficientException(
                        com.aicabinet.trade.support.ApiMessages.INSUFFICIENT_BALANCE))
                .when(userValidationService).validateSufficientBalanceForCharge(eq(10001L), eq(400));

        org.junit.jupiter.api.Assertions.assertThrows(BalanceInsufficientException.class,
                () -> settlementService.confirmDisputedItems(
                        session,
                        List.of(new RecognizedItem("SKU-A", 2, 1f))));

        verify(inventoryService, org.mockito.Mockito.never())
                .adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any());
        verify(orderPaymentService, org.mockito.Mockito.never()).applyPaymentDelta(any(), anyInt());
        verify(revenueSplitService, org.mockito.Mockito.never()).adjustSplitAfterOrderChange(any(), anyInt());
        verify(orderRepository, org.mockito.Mockito.never()).save(any());
    }

    /** C06：支付差额失败 → 不做任何库存变更、订单不落库（库存调整已移至支付成功后的 finalize）。 */
    @Test
    void confirmDisputedItems_paymentDeltaFails_skipsInventoryAndSave() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D6-PAYFAIL");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D6-PAYFAIL");
        order.setSessionId("S-D6-PAYFAIL");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(400);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));

        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("A");

        when(orderRepository.findBySessionId("S-D6-PAYFAIL")).thenReturn(Optional.of(order));
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(userValidationService.canChargeViaPasswordFree(10001L, null)).thenReturn(true);
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.PAYMENT_REQUIRED, "支付差额失败"))
                .when(orderPaymentService).applyPaymentDelta(any(), eq(400));

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> settlementService.confirmDisputedItems(
                        session,
                        List.of(new RecognizedItem("SKU-A", 2, 1f))));

        verify(inventoryService, org.mockito.Mockito.never())
                .adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any());
        verify(inventoryService, org.mockito.Mockito.never())
                .deductForOrder(anyString(), anyList(), anyString());
        verify(orderRepository, org.mockito.Mockito.never()).save(any());
        verify(revenueSplitService, org.mockito.Mockito.never()).adjustSplitAfterOrderChange(any(), anyInt());
    }

    /**
     * R20-6：CANCELLED 单确认改单 = 扣到钱但单仍取消（收入消失）。必须 409，一行库存/金额都不许动。
     */
    @Test
    void confirmDisputedItems_cancelledOrder_conflicts() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D6");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D6");
        order.setSessionId("S-D6");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("CANCELLED");
        order.setTotalAmountCents(400);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));
        when(orderRepository.findBySessionId("S-D6")).thenReturn(Optional.of(order));

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> settlementService.confirmDisputedItems(
                                session, List.of(new RecognizedItem("SKU-A", 2, 1f))));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        verify(orderPaymentService, org.mockito.Mockito.never()).applyPaymentDelta(any(), anyInt());
        verify(orderRepository, org.mockito.Mockito.never()).save(any());
    }

    /**
     * R20-6：已退过款的单再确认改单 ⇒ delta 按全量重算 ≈ 已退额 ⇒ 重复收款。refundedCents>0 一律 409。
     */
    @Test
    void confirmDisputedItems_partiallyRefundedOrder_conflicts() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-D7");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-D7");
        order.setSessionId("S-D7");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("PAID");
        order.setTotalAmountCents(400);
        order.setRefundedCents(300);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));
        when(orderRepository.findBySessionId("S-D7")).thenReturn(Optional.of(order));

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> settlementService.confirmDisputedItems(
                                session, List.of(new RecognizedItem("SKU-A", 2, 1f))));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        verify(orderPaymentService, org.mockito.Mockito.never()).applyPaymentDelta(any(), anyInt());
    }

    /**
     * R20 P2-3：补货会话不得进「建消费单 + 扣款」链。
     *
     * <p>补货员开门被设备迟到识别报到「有货未结算」，运营在争议单上点确认，旧实现会
     * 直接 finalizeOrder 全新落单，扣的是**补货员本人余额** —— 货是商户自己搬进柜子的。
     * 判据同时钉住「没有落单」与「没有动钱包」。</p>
     */
    @Test
    void confirmDisputedItems_restockSession_rejectedWithoutOrderOrWallet() {
        ShoppingSession restock = new ShoppingSession();
        restock.setSessionId("S-RS");
        restock.setUserId(100000011L);
        restock.setDeviceId("CAB-1");
        restock.setReplenishmentTaskId(9L);
        when(sessionRepository.findById("S-RS")).thenReturn(Optional.of(restock));

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> confirmDisputeService.prepareConfirmDispute(
                                "S-RS", List.of(new RecognizedItem("SKU-A", 1, 1f))));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals(com.aicabinet.trade.support.ApiMessages.NON_CONSUMER_SESSION_NOT_SETTLEABLE,
                ex.getReason());
        verify(orderRepository, org.mockito.Mockito.never()).save(any());
        verify(orderPaymentService, org.mockito.Mockito.never()).applyPaymentDelta(any(), anyInt());
    }

    private static CabinetOrderLine line(String sku, String name, int qty, int unit) {        CabinetOrderLine l = new CabinetOrderLine();
        l.setSkuId(sku);
        l.setSkuName(name);
        l.setQuantity(qty);
        l.setUnitPriceCents(unit);
        l.setLineAmountCents(unit * qty);
        return l;
    }

    /**
     * 审计 §10#61：同一批货再确认一次 = 重放。原实现会「按当前目录价重算 delta」→ 新幂等键
     * （ADJUST_CHARGE:{orderId}:{delta}）→ 二次扣款。货集未变必须早退：不扣款、不改行、不冲分账。
     */
    @Test
    void confirmDisputedItems_identicalItemSet_isIdempotentNoCharge() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-IDEM");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-IDEM");
        order.setSessionId("S-IDEM");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("PAID");
        order.setTotalAmountCents(800);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 2, 400))));

        when(orderRepository.findBySessionId("S-IDEM")).thenReturn(Optional.of(order));

        var result = settlementService.confirmDisputedItems(
                session,
                List.of(new RecognizedItem("SKU-A", 2, 1f)));

        assertEquals(800, result.originalAmountCents());
        assertEquals(800, result.finalAmountCents());
        assertEquals(0, result.adjustmentCents());
        verify(orderPaymentService, org.mockito.Mockito.never()).applyPaymentDelta(any(), anyInt());
        verify(orderRepository, org.mockito.Mockito.never()).save(any());
        verify(revenueSplitService, org.mockito.Mockito.never()).adjustSplitAfterOrderChange(any(), anyInt());
    }
    // ── A1 残留1（2027-01-02 复审）：争议差额扣款也要看的 guard / 有效实收 delta / DISPUTED 收口证据 ──

    /** 部分已付（有效实收 150）改单加价：delta = 新应付 − 有效实收 = 800 − 150 = 650（不再按原价差 400）。 */
    @Test
    void confirmDisputedItems_partiallyPaid_deltaBasedOnEffectivePaid() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-PART");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-PART");
        order.setSessionId("S-PART");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("PAID");
        order.setTotalAmountCents(400);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));

        when(orderRepository.findBySessionId("S-PART")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-PART")).thenReturn(Optional.of(order));
        SkuCatalog skuA = sku("SKU-A");
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(skuA));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", skuA))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(userValidationService.canChargeViaPasswordFree(10001L, null)).thenReturn(true);
        when(inventoryService.adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any())).thenReturn(Map.of());
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doNothing().when(orderPaymentService).applyPaymentDelta(any(), anyInt());
        // 只实收 150（部分已付）——旧口径 delta = 800 − 400 = 400（少收 250）
        lenient().when(orderPaymentService.effectivePaidNetCents(any())).thenReturn(150);

        var result = settlementService.confirmDisputedItems(
                session,
                List.of(new RecognizedItem("SKU-A", 2, 1f)));

        assertEquals(400, result.originalAmountCents());
        assertEquals(800, result.finalAmountCents());
        assertEquals(650, result.adjustmentCents(), "delta = 新应付 800 − 有效实收 150");
        verify(orderPaymentService).applyPaymentDelta(order, 650);
    }

    /** 未物化基数单改单加价：扣款前 guard 用**新应付**拦截（fail 即不调 applyPaymentDelta/不动库存）。 */
    @Test
    void confirmDisputedItems_unmaterializedBase_blockedBeforeCharge() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-UNMAT");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-UNMAT");
        order.setSessionId("S-UNMAT");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(400);
        order.setPaidAmountCents(400);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));

        when(orderRepository.findBySessionId("S-UNMAT")).thenReturn(Optional.of(order));
        SkuCatalog skuA = sku("SKU-A");
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(skuA));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", skuA))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT, "未物化基数拦截"))
                .when(orderPaymentService).guardUnmaterializedBaseBeforeCharge(order, 800);

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> settlementService.confirmDisputedItems(session,
                        List.of(new RecognizedItem("SKU-A", 2, 1f))));

        verify(orderPaymentService).guardUnmaterializedBaseBeforeCharge(order, 800);
        verify(orderPaymentService, org.mockito.Mockito.never()).applyPaymentDelta(any(), anyInt());
        verify(inventoryService, org.mockito.Mockito.never())
                .adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any());
    }

    /** DISPUTED→PAID 证据不足（独立来源净实收 400 < 新应付 800）：不置 PAID、不分账。 */
    @Test
    void finalizeConfirmDispute_disputedUnderpaidEvidence_blocked() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-EVID");
        session.setUserId(10001L);
        session.setDeviceId("CAB-1");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-EVID");
        order.setSessionId("S-EVID");
        order.setUserId(10001L);
        order.setDeviceId("CAB-1");
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(400);
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400))));

        when(orderRepository.findBySessionId("S-EVID")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-EVID")).thenReturn(Optional.of(order));
        SkuCatalog skuA = sku("SKU-A");
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(skuA));
        when(skuPricingService.resolveUnitPriceQuote("CAB-1", skuA))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(400, false, 0));
        when(memberService.applyMemberPriceDiscount(10001L, 400)).thenReturn(400);
        when(slotRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        when(userValidationService.canChargeViaPasswordFree(10001L, null)).thenReturn(true);
        doNothing().when(orderPaymentService).applyPaymentDelta(any(), anyInt());
        // 独立来源净实收只有 400（少收 400）
        lenient().when(orderPaymentService.independentNetReceivedCents(any())).thenReturn(400);

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> settlementService.confirmDisputedItems(session,
                        List.of(new RecognizedItem("SKU-A", 2, 1f))));

        assertEquals("DISPUTED", order.getStatus(), "证据不足不得把 DISPUTED 置 PAID");
        verify(revenueSplitService, org.mockito.Mockito.never())
                .adjustSplitAfterOrderChange(any(), anyInt(), anyString());
        verify(inventoryService, org.mockito.Mockito.never())
                .adjustForOrder(anyString(), anyList(), anyList(), anyMap(), any());
    }

    private static SkuCatalog sku(String id) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(id);
        s.setSkuName(id);
        return s;
    }
}

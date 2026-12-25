package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SettlementPartialRefundTest {

    @Mock CabinetOrderMapper orderRepository;
    @Mock CabinetOrderLineMapper orderLineRepository;
    @Mock InventoryService inventoryService;
    @Mock OrderPaymentService orderPaymentService;
    @Mock RevenueSplitService revenueSplitService;
    @Mock CouponService couponService;
    @Mock DisplaySnapshotHelper displaySnapshotHelper;
    @Mock NotificationService notificationService;

    SettlementService settlementService;
    SettlementPartialRefundService partialRefundService;

    @BeforeEach
    void setUp() {
        var orderViewAssembler = new com.aicabinet.trade.service.view.OrderViewAssembler();
        SettlementOrderSupport orderSupport = new SettlementOrderSupport(
                null, orderRepository, orderLineRepository, null,
                null, null, couponService, null,
                revenueSplitService, orderPaymentService, null, orderViewAssembler, null);
        settlementService = new SettlementService(
                null, orderRepository,
                null, null, null, null, null,
                orderSupport, null);
        partialRefundService = new SettlementPartialRefundService(
                orderRepository, orderPaymentService, inventoryService, revenueSplitService,
                couponService, orderSupport,
                org.mockito.Mockito.mock(PlatformCouponCostLedgerService.class), null);
        org.springframework.test.util.ReflectionTestUtils.setField(partialRefundService, "self", partialRefundService);
        org.springframework.test.util.ReflectionTestUtils.setField(partialRefundService, "notificationService", notificationService);
        org.springframework.test.util.ReflectionTestUtils.setField(
                settlementService, "settlementPartialRefundService", partialRefundService);
        lenient().when(couponService.settleAfterPartialRefund(any(), anyInt(), anyInt())).thenReturn(0);
    }

    @Test
    void partialRefund_rejectsClientRefundIdContainingDelimiter() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-CID");

        var error = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> settlementService.partialRefund(order,
                        List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)),
                        false, "invalid client id", "req:1"));

        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, error.getStatusCode());
        verifyNoInteractions(orderPaymentService, inventoryService, revenueSplitService);
    }

    @Test
    void partialRefund_withCoupon_proratesDiscountBySubtotalRatio() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-C");
        order.setSessionId("S-C");
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setOriginalAmountCents(1000);
        order.setCouponId(99L);
        order.setCouponDiscountCents(200);
        order.setTotalAmountCents(800);
        order.setStatus("PAID");
        order.setInventoryDeducted(false);
        order.setLines(new ArrayList<>(List.of(
                line("SKU-A", "A", 1, 400, "B1"),
                line("SKU-B", "B", 2, 300, "B2"))));

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-C")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-C")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenReturn(true);
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(false), anyString());
        // CB-045 拍板（政府消费券式+比例摊）：oldSubtotal=1000 → newSubtotal=600（退 SKU-A 400），
        // 券抵扣按比例 200×0.6=120（不返券、不重算门槛），退款=800−(600−120)=320
        when(couponService.settleAfterPartialRefund(any(), eq(1000), eq(600))).thenReturn(120);

        var result = settlementService.partialRefund(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)),
                false,
                "coupon partial");

        assertEquals(320, result.refundedCents());
        assertEquals("PARTIAL_REFUNDED", result.status());
        assertEquals(480, order.getTotalAmountCents());
        assertEquals(120, order.getCouponDiscountCents());
        verify(couponService).settleAfterPartialRefund(order, 1000, 600);
        verify(orderPaymentService).refundOrder(eq(order), eq(320), eq("coupon partial"), any(), any());
        // WA-063（clientRefundId 版）：通知键与终结器同源——无 cid 的历史调用方=行集指纹形态
        // （per-op 身份由带 cid 的调用方以 :C: 键承载，同额同行集二轮退不再互吞）。
        verify(notificationService).notifyRefundAfterCommit(10001L, "O-C", 320, true,
                RefundResumeService.partialToken("O-C",
                        List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false))));
    }

    @Test
    void partialRefund_oneOfTwoSkus_restoresOnlyChosenLine() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setSessionId("S-1");
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setTotalAmountCents(1000);
        order.setStatus("PAID");
        order.setInventoryDeducted(true);
        order.setPayChannel("BALANCE");
        CabinetOrderLine a = line("SKU-A", "A", 1, 400, "B1");
        CabinetOrderLine b = line("SKU-B", "B", 2, 300, "B2");
        order.setLines(new ArrayList<>(List.of(a, b)));

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-1")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-1")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenReturn(true);
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(false), anyString());
        doNothing().when(inventoryService).restoreForOrder(anyString(), anyList(), anyMap(), anyString());
        doNothing().when(inventoryService).recordRefundKeptGoods(anyString(), anyList(), anyMap(), anyString());

        var result = settlementService.partialRefund(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, true),
                        new OrderRefundRequest.PartialRefundLine("SKU-B", 1, false)),
                false,
                "partial line refund test");

        assertEquals(700, result.refundedCents()); // 400 + 300
        assertEquals("PARTIAL_REFUNDED", result.status());
        assertEquals(700, order.getRefundedCents());
        assertTrue(result.anyInventoryRestored());
        assertEquals(1, order.getLines().size());
        assertEquals("SKU-B", order.getLines().get(0).getSkuId());
        assertEquals(1, order.getLines().get(0).getQuantity());
        assertEquals(300, order.getTotalAmountCents());

        verify(inventoryService).restoreForOrder(
                eq("CAB-001"), argThat(list -> list != null && list.size() == 1), anyMap(), eq("O-1"));
        verify(inventoryService).recordRefundKeptGoods(
                eq("CAB-001"), argThat(list -> list != null && list.size() == 1), anyMap(), eq("O-1"));
        verify(revenueSplitService, never()).adjustSplitAfterPartialRefund(any(), eq(true), anyString());
    }

    @Test
    void partialRefund_sameLinesDifferentClientIds_areDistinctOperations() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-REPEAT");
        order.setSessionId("S-REPEAT");
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setTotalAmountCents(800);
        order.setStatus("PAID");
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 2, 400, "B1"))));

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-REPEAT")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-REPEAT")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenReturn(true);
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), anyBoolean(), anyString());
        doNothing().when(inventoryService).recordRefundKeptGoods(anyString(), anyList(), anyMap(), anyString());

        var lines = List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false));
        settlementService.partialRefund(order, lines, false, "first refund", "refund-request-A");
        settlementService.partialRefund(order, lines, false, "second refund", "refund-request-B");

        verify(orderPaymentService).refundOrder(eq(order), eq(400), eq("first refund"),
                argThat(key -> key.contains(":C:refund-request-A")), any());
        verify(orderPaymentService).refundOrder(eq(order), eq(400), eq("second refund"),
                argThat(key -> key.contains(":C:refund-request-B")), any());
        verify(orderPaymentService).findCompletedRefundCentsByOperation(eq("O-REPEAT"), anyString(),
                eq("refund-request-A"));
        verify(orderPaymentService).findCompletedRefundCentsByOperation(eq("O-REPEAT"), anyString(),
                eq("refund-request-B"));
        assertEquals(800, order.getRefundedCents());
        assertEquals("REFUNDED", order.getStatus());
    }

    @Test
    void estimatePartialRefund_withCoupon_proratesByRatio_matchingWriteSide() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-E");
        order.setOriginalAmountCents(1000);
        order.setCouponId(99L);
        order.setCouponDiscountCents(200);
        order.setTotalAmountCents(800);
        order.setLines(new ArrayList<>(List.of(
                line("SKU-A", "A", 1, 400, "B1"),
                line("SKU-B", "B", 2, 300, "B2"))));

        // CB-045 比例摊预估（纯函数，不读 couponService）：与写侧同口径（铁律 51）
        int estimate = settlementService.estimatePartialRefundCents(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)));

        assertEquals(320, estimate);
        assertEquals(800, order.getTotalAmountCents(), "estimate must not mutate source order");
    }

    /**
     * MA-029 方案 A：会员档是留档、不是减项 ⇒ 退款额 = 被退行的行金额。
     * 原单 1×392（会员价，目录 400 ⇒ 留档 8）+ 2×300；退 SKU-A ⇒ 应退 392、剩余 600。
     * 若按旧 ②口径把留档再减一次，剩余应付会算成 595 ⇒ 多退 5 分（资损）。
     * 预估与写侧必须同额（铁律 51）。
     */
    @Test
    void partialRefund_withBookedMemberDiscount_estimateMatchesWriteSide() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-M2");
        order.setSessionId("S-M2");
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setGrossAmountCents(1000);
        order.setMemberDiscountCents(8);
        order.setTotalAmountCents(992);
        order.setStatus("PAID");
        order.setInventoryDeducted(false);
        order.setLines(new ArrayList<>(List.of(
                line("SKU-A", "A", 1, 392, "B1"),
                line("SKU-B", "B", 2, 300, "B2"))));

        int estimate = settlementService.estimatePartialRefundCents(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)));
        assertEquals(392, estimate);

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-M2")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-M2")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderLineRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenReturn(true);
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(false), anyString());

        var result = settlementService.partialRefund(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)),
                false,
                "member archive must not reduce payable");

        assertEquals(392, result.refundedCents());
        assertEquals(600, order.getTotalAmountCents());
        // 留档随剩余规模等比缩减：round(8 × 600 / 992) = 5
        assertEquals(5, order.getMemberDiscountCents());
        assertEquals(1, order.getLines().size());
    }

    @Test
    void partialRefund_allLines_becomesFullRefunded() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-2");
        order.setSessionId("S-2");
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setTotalAmountCents(400);
        order.setStatus("PAID");
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400, "B1"))));

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-2")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-2")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenReturn(true);
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(true), anyString());
        doNothing().when(inventoryService).restoreForOrder(anyString(), anyList(), anyMap(), anyString());

        var result = settlementService.partialRefund(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, true)),
                true,
                "full via lines");

        assertEquals(400, result.refundedCents());
        assertEquals("REFUNDED", result.status());
        assertEquals(400, order.getRefundedCents());
        assertTrue(result.anyInventoryRestored());
        assertTrue(order.getLines().isEmpty());
        assertFalse(order.isInventoryDeducted());
        verify(revenueSplitService).adjustSplitAfterPartialRefund(order, true, "MERCHANT");
    }

    /** C04：渠道退款失败时本地零改动——不落库、不动库存/行/分账。 */
    @Test
    void partialRefund_channelFails_localUntouched() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-C04");
        order.setSessionId("S-C04");
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setTotalAmountCents(400);
        order.setStatus("PAID");
        order.setInventoryDeducted(true);
        order.setLines(new ArrayList<>(List.of(line("SKU-A", "A", 1, 400, "B1"))));

        when(orderRepository.findById("O-C04")).thenReturn(Optional.of(order));
        doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "渠道退款失败"))
                .when(orderPaymentService).refundOrder(any(), anyInt(), anyString(), any(), any());

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> settlementService.partialRefund(
                        order,
                        List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, true)),
                        true,
                        "c04 channel fail"));

        verify(orderRepository, never()).save(any());
        verify(orderRepository, never()).findByIdForUpdate(anyString());
        verify(orderLineRepository, never()).deleteByOrderId(anyString());
        verify(inventoryService, never()).restoreForOrder(anyString(), anyList(), anyMap(), anyString());
        verify(revenueSplitService, never()).adjustSplitAfterPartialRefund(any(), anyBoolean(), anyString());
    }

    /** CB-045：比例摊纯函数钉住——递推多次部分退等价于一次性比例摊（每元摊销恒定）。 */
    @Test
    void proportionalProrationMath_recursiveEqualsOneShot() {
        // 1000 元、券 200：先退一半（500）再退一半（250 之外的 250）——递推 200×0.5=100 → 100×0.5=50
        int step1 = SettlementOrderSupport.scaleDiscountForPartialRefund(200, 1000, 500);
        int step2 = SettlementOrderSupport.scaleDiscountForPartialRefund(step1, 500, 250);
        assertEquals(50, step2);
        // 一次性等价：200×0.25=50
        assertEquals(50, SettlementOrderSupport.scaleDiscountForPartialRefund(200, 1000, 250));
        // 只减不增 + 边界
        assertEquals(0, SettlementOrderSupport.scaleDiscountForPartialRefund(200, 1000, 0));
        assertEquals(0, SettlementOrderSupport.scaleDiscountForPartialRefund(0, 1000, 500));
        assertEquals(200, SettlementOrderSupport.scaleDiscountForPartialRefund(200, 500, 1000));
        assertEquals(50, CouponService.proportionalCouponDiscount(200, 1000, 250));
        // 小数边界：券抵扣整数 floor（与核销时 PERCENT_OFF 同口径），会员/活动留档整数 HALF_UP
        assertEquals(1, CouponService.proportionalCouponDiscount(3, 5, 3), "1.8 分 floor=1");
        assertEquals(0, CouponService.proportionalCouponDiscount(1, 2, 1), "0.5 分 floor=0");
        assertEquals(33, CouponService.proportionalCouponDiscount(100, 3, 1), "33.33 分 floor=33");
        assertEquals(200, CouponService.proportionalCouponDiscount(200, 500, 1000), "只减不增");
        assertEquals(2, SettlementOrderSupport.scaleDiscountForPartialRefund(3, 5, 3), "1.8 分 HALF_UP=2");
        assertEquals(1, SettlementOrderSupport.scaleDiscountForPartialRefund(1, 2, 1), "0.5 分 HALF_UP=1");
    }

    /** A4 定点防回归：同一入参下整数 FLOOR 与旧 Math.round((double)…) 相差恰好 1 分。 */
    @Test
    void proportionalCouponDiscount_floorVsLegacyRound_oneCentDifference() {
        int actual = CouponService.proportionalCouponDiscount(1, 2, 1);
        int legacy = (int) Math.round((double) 1 * 1 / 2);
        assertEquals(0, actual, "FLOOR: 1×1/2=0.5 取整为 0");
        assertEquals(1, legacy, "旧 ROUND: 0.5 四舍五入为 1");
        assertEquals(1, legacy - actual, "新旧口径在同入参下相差 1 分（防止回退到 double+ROUND）");
    }

    private static CabinetOrderLine line(String sku, String name, int qty, int unit, String batch) {
        CabinetOrderLine l = new CabinetOrderLine();
        l.setSkuId(sku);
        l.setSkuName(name);
        l.setQuantity(qty);
        l.setUnitPriceCents(unit);
        l.setLineAmountCents(unit * qty);
        l.setBatchNo(batch);
        return l;
    }

    // ── AU-174/175 回归钉（2026-10-18 批次 1） ─────────────────────────────

    private CabinetOrder paidOrder() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-R");
        order.setSessionId("S-R");
        order.setDeviceId("CAB-001");
        order.setUserId(10001L);
        order.setOriginalAmountCents(1000);
        order.setTotalAmountCents(1000);
        order.setStatus("PAID");
        order.setInventoryDeducted(false);
        order.setLines(new ArrayList<>(List.of(
                line("SKU-A", "A", 1, 400, "B1"),
                line("SKU-B", "B", 2, 300, "B2"))));
        return order;
    }

    /** AU-174：支付层正常累加 refundedCents 时，finalize 不得二次累加（旧实现 1000 退 400 账面记 800）。 */
    @Test
    void partialRefund_paymentLayerAlreadyAccumulates_noDoubleCount() {
        CabinetOrder order = paidOrder();
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-R")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(false), anyString());
        // 模拟 refundOrder 真实行为：短事务把本次退款累加进 refundedCents（余额渠道路径，:809 同型）
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            o.setRefundedCents(Math.max(0, o.getRefundedCents()) + inv.getArgument(1, Integer.class));
            return true;
        });

        settlementService.partialRefund(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)),
                false,
                "au174 no double count");

        assertEquals(400, order.getRefundedCents(),
                "退款前已退 0 + 本次 400 = 400；若为 800 即 AU-174 双倍记账复发");
        assertEquals("PARTIAL_REFUNDED", order.getStatus());
    }

    /** AU-175：渠道幂等跳过（skipped）必须 409 中止，不得继续改行/记账/冲正分账。 */
    @Test
    void partialRefund_channelSkipped_aborts409() {
        CabinetOrder order = paidOrder();
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenReturn(false);

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> settlementService.partialRefund(
                        order,
                        List.of(new OrderRefundRequest.PartialRefundLine("SKU-B", 1, false)),
                        false,
                        "au175 skipped must abort"));

        // 渠道没退 ⇒ 本地零改动（不改行、不落库、不冲正分账）
        verify(orderRepository, never()).save(any());
        verify(orderRepository, never()).findByIdForUpdate(anyString());
        verify(orderLineRepository, never()).deleteByOrderId(anyString());
        verify(revenueSplitService, never()).adjustSplitAfterPartialRefund(any(), anyBoolean(), anyString());
    }

    /** AU-175：按行部分退款的幂等键必须带行集指纹（同单同额不同行 = 合法两笔）。 */
    @Test
    void partialRefund_idemKeyCarriesLineFingerprint() {
        CabinetOrder order = paidOrder();
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-R")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(false), anyString());
        when(orderPaymentService.refundOrder(any(), anyInt(), anyString(), any(), any())).thenReturn(true);

        String clientRefundId = "a".repeat(128);
        settlementService.partialRefund(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)),
                false,
                "fingerprint key",
                clientRefundId);

        verify(orderPaymentService).refundOrder(
                eq(order), eq(400), anyString(),
                argThat(key -> key != null && key.contains(":L:") && key.contains(":C:~")
                        && key.length() <= 128), any());
    }

    /** P2-6：渠道已退、本地 finalize 未跑 ⇒ 同参重试补本地收尾，不再 409/不再调渠道。 */
    @Test
    void partialRefund_channelAlreadyCompleted_resumesLocalFinalize() {
        CabinetOrder order = paidOrder();
        order.setRefundedCents(400); // finalizeLiveOrderRefund 已累加本次退款

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-R")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), anyBoolean(), anyString());
        when(orderPaymentService.findCompletedRefundCentsByOperation(eq("O-R"), anyString(), any()))
                .thenReturn(400);

        var result = settlementService.partialRefund(
                order,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false)),
                false,
                "retry after channel success");

        assertEquals(400, result.refundedCents());
        assertEquals("PARTIAL_REFUNDED", result.status());
        verify(orderPaymentService, never()).refundOrder(any(), anyInt(), anyString(), any(), any());
        assertEquals(600, order.getTotalAmountCents());
        assertEquals(400, order.getRefundedCents());
        verify(notificationService).notifyRefundAfterCommit(10001L, "O-R", 400, true,
                RefundResumeService.partialToken("O-R",
                        List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, false))));
    }

    /** 2026-12-03：第 2 笔部分退款走异步确认/故障续跑时，订单已是 PARTIAL_REFUNDED 且 refundedCents 已加本次额，绝不得误判早退。 */
    @Test
    void resumeLocalPartialRefund_secondPartialOnAlreadyPartialOrder_executesPrepareAndFinalize() {
        CabinetOrder order = paidOrder();
        order.setStatus("PARTIAL_REFUNDED");
        order.setTotalAmountCents(600);
        order.setOriginalAmountCents(600);
        // 第 1 笔退 400，第 2 笔退 SKU-B×1（300）已由 OrderPaymentService 累加到 700
        order.setRefundedCents(700);
        order.setLines(new ArrayList<>(List.of(line("SKU-B", "B", 2, 300, "B2"))));

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-R")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(false), anyString());
        when(orderPaymentService.isPartialRefundFinalized(eq("O-R"), anyString(), any())).thenReturn(false);

        List<OrderRefundRequest.PartialRefundLine> secondLines =
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-B", 1, false));
        String token = RefundResumeService.partialToken("O-R", secondLines);

        var result = partialRefundService.resumeLocalPartialRefund(
                "O-R", secondLines, false, 300, token);

        assertEquals(300, result.refundedCents());
        assertEquals("PARTIAL_REFUNDED", result.status());
        assertEquals(300, order.getTotalAmountCents());
        assertEquals(1, order.getLines().size());
        assertEquals(1, order.getLines().get(0).getQuantity());
        verify(revenueSplitService).adjustSplitAfterPartialRefund(order, false, "MERCHANT");
        verify(orderPaymentService).markRefundContextDone("O-R", token);
    }

    /** 2026-12-03：第 2 笔部分退款退完剩余全部商品走异步续跑时，必须转 REFUNDED 并全额冲分账。 */
    @Test
    void resumeLocalPartialRefund_secondPartialClearingRemaining_transitionsToRefunded() {
        CabinetOrder order = paidOrder();
        order.setStatus("PARTIAL_REFUNDED");
        order.setTotalAmountCents(600);
        order.setOriginalAmountCents(600);
        order.setRefundedCents(1000);
        order.setLines(new ArrayList<>(List.of(line("SKU-B", "B", 2, 300, "B2"))));

        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate("O-R")).thenReturn(Optional.of(order));
        doNothing().when(orderLineRepository).deleteByOrderId(anyString());
        doNothing().when(revenueSplitService).adjustSplitAfterPartialRefund(any(), eq(true), anyString());
        when(orderPaymentService.isPartialRefundFinalized(eq("O-R"), anyString(), any())).thenReturn(false);

        List<OrderRefundRequest.PartialRefundLine> finalLines =
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-B", 2, false));
        String token = RefundResumeService.partialToken("O-R", finalLines);

        var result = partialRefundService.resumeLocalPartialRefund(
                "O-R", finalLines, false, 600, token);

        assertEquals("REFUNDED", result.status());
        assertEquals("REFUNDED", order.getStatus());
        assertEquals(0, order.getTotalAmountCents());
        verify(revenueSplitService).adjustSplitAfterPartialRefund(order, true, "MERCHANT");
        verify(orderPaymentService).markRefundContextDone("O-R", token);
    }

    /** 2026-12-03：本笔退款上下文已标 DONE 后重放必须幂等早退，不得重复扣行或冲分账。 */
    @Test
    void resumeLocalPartialRefund_whenContextAlreadyDone_returnsIdempotently() {
        CabinetOrder order = paidOrder();
        order.setStatus("PARTIAL_REFUNDED");
        order.setTotalAmountCents(300);
        order.setRefundedCents(700);
        when(orderRepository.findById("O-R")).thenReturn(Optional.of(order));
        when(orderPaymentService.isPartialRefundFinalized(eq("O-R"), anyString(), any())).thenReturn(true);

        List<OrderRefundRequest.PartialRefundLine> lines =
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-B", 1, false));
        String token = RefundResumeService.partialToken("O-R", lines);

        var result = partialRefundService.resumeLocalPartialRefund(
                "O-R", lines, false, 300, token);

        assertEquals(300, result.refundedCents());
        assertEquals("PARTIAL_REFUNDED", result.status());
        verify(orderRepository, never()).findByIdForUpdate(anyString());
        verify(revenueSplitService, never()).adjustSplitAfterPartialRefund(any(), anyBoolean(), anyString());
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PlatformCouponCostLedgerDto;
import com.aicabinet.common.dto.PlatformCouponCostSummaryDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.PlatformCouponCostLedger;
import com.aicabinet.trade.domain.PromotionActivity;
import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.PlatformCouponCostLedgerMapper;
import com.aicabinet.trade.mapper.PromotionActivityMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * N-002 平台券成本台账：只记自营柜机平台券订单（幂等一行一单）、退款/改单同步成本、报表聚合。
 */
@ExtendWith(MockitoExtension.class)
class PlatformCouponCostLedgerServiceTest {

    @Mock PlatformCouponCostLedgerMapper ledgerMapper;
    @Mock DeviceInfoMapper deviceInfoMapper;
    @Mock UserCouponMapper userCouponMapper;
    @Mock CouponDefinitionMapper couponDefinitionMapper;
    @Mock PromotionActivityMapper activityMapper;

    private PlatformCouponCostLedgerService service;

    @BeforeEach
    void setUp() {
        service = new PlatformCouponCostLedgerService(
                ledgerMapper, deviceInfoMapper, userCouponMapper,
                couponDefinitionMapper, activityMapper);
    }

    private static CabinetOrder order(String status, Long couponId, int discountCents) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId("O-N002-1");
        o.setDeviceId("DEV-1");
        o.setMerchantId("M-ORDER");
        o.setStatus(status);
        o.setCouponId(couponId);
        o.setCouponDiscountCents(discountCents);
        o.setCreatedAt(Instant.parse("2026-12-15T02:00:00Z"));
        return o;
    }

    private static DeviceInfo device(String coopMode) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId("DEV-1");
        d.setMerchantId("M-DEV");
        d.setDeviceName("1号柜机");
        d.setCoopMode(coopMode);
        return d;
    }

    @Test
    void recordOnCollected_selfDeviceWithCoupon_insertsPlatformCostRow() {
        when(deviceInfoMapper.selectById("DEV-1")).thenReturn(device("SELF"));
        UserCoupon uc = new UserCoupon();
        uc.setCouponId(9L);
        uc.setCouponDefId(11L);
        when(userCouponMapper.selectById(9L)).thenReturn(uc);
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(11L);
        def.setActivityId(22L);
        when(couponDefinitionMapper.selectById(11L)).thenReturn(def);

        service.recordOnCollected(order("PAID", 9L, 1000));

        ArgumentCaptor<PlatformCouponCostLedger> captor =
                ArgumentCaptor.forClass(PlatformCouponCostLedger.class);
        verify(ledgerMapper).insertIgnore(captor.capture());
        PlatformCouponCostLedger row = captor.getValue();
        assertEquals("O-N002-1", row.getOrderId());
        assertEquals(9L, row.getUserCouponId());
        assertEquals(11L, row.getCouponDefId());
        assertEquals(22L, row.getActivityId());
        assertEquals("DEV-1", row.getDeviceId());
        assertEquals("M-DEV", row.getMerchantId());
        assertEquals("SELF", row.getCoopMode());
        assertEquals("PLATFORM_COUPON", row.getCostType());
        assertEquals(1000, row.getOriginalCostCents());
        assertEquals(1000, row.getCurrentCostCents());
        assertEquals(0, row.getRefundedCostCents());
        assertEquals(Instant.parse("2026-12-15T02:00:00Z"), row.getOccurredAt());
    }

    @Test
    void recordOnCollected_nonSelfDevice_doesNotRecordPlatformCost() {
        when(deviceInfoMapper.selectById("DEV-1")).thenReturn(device("FRANCHISE"));

        service.recordOnCollected(order("PAID", 9L, 1000));

        verifyNoInteractions(ledgerMapper, userCouponMapper, couponDefinitionMapper);
    }

    @Test
    void recordOnCollected_noCouponOrZeroDiscount_skips() {
        service.recordOnCollected(order("PAID", null, 1000));
        service.recordOnCollected(order("PAID", 9L, 0));

        verifyNoInteractions(ledgerMapper, deviceInfoMapper);
    }

    @Test
    void recordOnCollected_pendingOrder_skipsUntilCollected() {
        service.recordOnCollected(order("PENDING", 9L, 1000));

        verifyNoInteractions(ledgerMapper, deviceInfoMapper);
    }

    @Test
    void syncCostForOrder_partialRefundAdjustsRemainingAndRefunded() {
        PlatformCouponCostLedger existing = new PlatformCouponCostLedger();
        existing.setOrderId("O-N002-1");
        existing.setOriginalCostCents(1000);
        existing.setCurrentCostCents(1000);
        existing.setRefundedCostCents(0);
        when(ledgerMapper.selectByOrderId("O-N002-1")).thenReturn(existing);

        service.syncCostForOrder(order("PARTIAL_REFUNDED", 9L, 600));

        verify(ledgerMapper).updateCost(eq("O-N002-1"), eq(600), eq(400), any(Instant.class));
    }

    @Test
    void syncCostForOrder_fullRefundZeroesRemainingCost() {
        PlatformCouponCostLedger existing = new PlatformCouponCostLedger();
        existing.setOrderId("O-N002-1");
        existing.setOriginalCostCents(1000);
        existing.setCurrentCostCents(600);
        existing.setRefundedCostCents(400);
        when(ledgerMapper.selectByOrderId("O-N002-1")).thenReturn(existing);

        service.syncCostForOrder(order("REFUNDED", null, 0));

        verify(ledgerMapper).updateCost(eq("O-N002-1"), eq(0), eq(1000), any(Instant.class));
    }

    @Test
    void syncCostForOrder_noLedgerRow_skipsHistoricalOrder() {
        when(ledgerMapper.selectByOrderId("O-N002-1")).thenReturn(null);

        service.syncCostForOrder(order("REFUNDED", null, 0));

        verify(ledgerMapper, never()).updateCost(anyString(), anyInt(), anyInt(), any());
    }

    @Test
    void syncCostForOrder_unchangedCost_skipsUpdate() {
        PlatformCouponCostLedger existing = new PlatformCouponCostLedger();
        existing.setOrderId("O-N002-1");
        existing.setOriginalCostCents(1000);
        existing.setCurrentCostCents(1000);
        existing.setRefundedCostCents(0);
        when(ledgerMapper.selectByOrderId("O-N002-1")).thenReturn(existing);

        service.syncCostForOrder(order("PAID", 9L, 1000));

        verify(ledgerMapper, never()).updateCost(anyString(), anyInt(), anyInt(), any());
    }

    @Test
    void summary_aggregatesRowsWithNamesAndTotals() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("activity_id", 22L);
        row.put("coupon_def_id", 11L);
        row.put("order_count", 3L);
        row.put("original_cost_cents", 3000L);
        row.put("current_cost_cents", 1800L);
        row.put("refunded_cost_cents", 1200L);
        when(ledgerMapper.sumGroupedByActivityAndCoupon(any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(row));
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(11L);
        def.setCouponName("满减券");
        when(couponDefinitionMapper.selectBatchIds(anyCollection())).thenReturn(List.of(def));
        PromotionActivity activity = new PromotionActivity();
        activity.setActivityId(22L);
        activity.setActivityName("双十二活动");
        when(activityMapper.selectBatchIds(anyCollection())).thenReturn(List.of(activity));

        PlatformCouponCostSummaryDto summary =
                service.summary(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 15));

        assertEquals(3L, summary.orderCount());
        assertEquals(3000L, summary.originalCostCents());
        assertEquals(1800L, summary.currentCostCents());
        assertEquals(1200L, summary.refundedCostCents());
        assertEquals(1, summary.rows().size());
        assertEquals("双十二活动", summary.rows().get(0).activityName());
        assertEquals("满减券", summary.rows().get(0).couponName());
    }

    @Test
    void summary_invalidRange_throwsBadRequest() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.summary(LocalDate.of(2026, 12, 16), LocalDate.of(2026, 12, 15)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verifyNoInteractions(ledgerMapper);
    }

    @Test
    void ledger_pagesAndEnrichesNames() {
        PlatformCouponCostLedger row = new PlatformCouponCostLedger();
        row.setId(1L);
        row.setOrderId("O-N002-1");
        row.setUserCouponId(9L);
        row.setCouponDefId(11L);
        row.setActivityId(22L);
        row.setDeviceId("DEV-1");
        row.setMerchantId("M-DEV");
        row.setCoopMode("SELF");
        row.setCostType("PLATFORM_COUPON");
        row.setOriginalCostCents(1000);
        row.setCurrentCostCents(600);
        row.setRefundedCostCents(400);
        row.setOccurredAt(Instant.parse("2026-12-15T02:00:00Z"));
        Page<PlatformCouponCostLedger> page = new Page<>(1, 20, 1);
        page.setRecords(List.of(row));
        when(ledgerMapper.selectPage(any(IPage.class), any())).thenReturn(page);
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(11L);
        def.setCouponName("满减券");
        when(couponDefinitionMapper.selectBatchIds(anyCollection())).thenReturn(List.of(def));
        PromotionActivity activity = new PromotionActivity();
        activity.setActivityId(22L);
        activity.setActivityName("双十二活动");
        when(activityMapper.selectBatchIds(anyCollection())).thenReturn(List.of(activity));
        DeviceInfo device = device("SELF");
        when(deviceInfoMapper.selectBatchIds(anyCollection())).thenReturn(List.of(device));

        PageResult<PlatformCouponCostLedgerDto> result =
                service.ledger(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 15), 0, 20);

        assertEquals(1L, result.total());
        assertTrue(result.items().size() == 1);
        PlatformCouponCostLedgerDto dto = result.items().get(0);
        assertEquals("O-N002-1", dto.orderId());
        assertEquals("满减券", dto.couponName());
        assertEquals("双十二活动", dto.activityName());
        assertEquals("1号柜机", dto.deviceName());
        assertEquals(600, dto.currentCostCents());
        assertEquals(400, dto.refundedCostCents());
    }
}

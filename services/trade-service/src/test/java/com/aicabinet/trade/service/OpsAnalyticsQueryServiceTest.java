package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AdminOpsDailyDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OpsAnalyticsQueryServiceTest {

    @Test
    void normalizeTrendDays_keepsTodayAndSnapsTo7_30_90() {
        assertEquals(1, OpsAnalyticsQueryService.normalizeTrendDays(1));
        assertEquals(1, OpsAnalyticsQueryService.normalizeTrendDays(0));
        assertEquals(7, OpsAnalyticsQueryService.normalizeTrendDays(7));
        assertEquals(7, OpsAnalyticsQueryService.normalizeTrendDays(29));
        assertEquals(30, OpsAnalyticsQueryService.normalizeTrendDays(30));
        assertEquals(30, OpsAnalyticsQueryService.normalizeTrendDays(89));
        assertEquals(90, OpsAnalyticsQueryService.normalizeTrendDays(90));
        assertEquals(90, OpsAnalyticsQueryService.normalizeTrendDays(120));
    }

    @Test
    void toOpsDailyPoints_computesRates() {
        Map<LocalDate, long[]> buckets = new LinkedHashMap<>();
        buckets.put(LocalDate.of(2026, 9, 1), new long[]{8, 2});
        buckets.put(LocalDate.of(2026, 9, 2), new long[]{0, 0});

        List<AdminOpsDailyDto> points = OpsAnalyticsQueryService.toOpsDailyPoints(buckets);

        assertEquals(2, points.size());
        assertEquals(0.8, points.get(0).recognitionRate(), 1e-9);
        assertEquals(0.2, points.get(0).disputeRate(), 1e-9);
        // 零数据日（completed=0, disputed=0）→ rate 为 null，前端渲染为占位符
        assertNull(points.get(1).recognitionRate());
        assertNull(points.get(1).disputeRate());
    }

    private static CabinetOrder order(String status, int paidCents, Instant createdAt) {
        CabinetOrder order = new CabinetOrder();
        order.setStatus(status);
        order.setPaidAmountCents(paidCents);
        order.setPayChannel("WECHAT");
        order.setCreatedAt(createdAt);
        return order;
    }

    @Test
    void channelBreakdown_excludesFutureAndNullDateOrders() {
        PermissionService permission = mock(PermissionService.class);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        RechargeOrderMapper recharges = mock(RechargeOrderMapper.class);
        when(scope.allowedDeviceIds(1L)).thenReturn(null);
        when(orders.findByCreatedAtAfter(any())).thenReturn(List.of(
                order("PAID", 1000, Instant.now()),
                order("PAID", 5000, Instant.now().plusSeconds(3L * 24 * 3600)),
                order("PAID", 7000, null)));
        when(recharges.findPaidBetween(any(), any())).thenReturn(List.of());
        OpsAnalyticsQueryService service = new OpsAnalyticsQueryService(
                permission, scope, orders, mock(ShoppingSessionMapper.class), recharges);

        var result = service.channelBreakdown(1L, 7);

        assertEquals(1, result.orderPayChannels().size());
        assertEquals(1, result.orderPayChannels().get(0).count());
        assertEquals(1000, result.orderPayChannels().get(0).amountCents());
    }

    @Test
    void channelBreakdown_rechargeNetByPaidAtAndRestrictedReturnsNull() {
        PermissionService permission = mock(PermissionService.class);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        RechargeOrderMapper recharges = mock(RechargeOrderMapper.class);
        when(orders.findByCreatedAtAfter(any())).thenReturn(List.of());
        RechargeOrder refunded = new RechargeOrder();
        refunded.setStatus("REFUNDED");
        refunded.setChannel("WECHAT");
        refunded.setAmountCents(10000);
        refunded.setRefundedCents(3000);
        refunded.setCreatedAt(Instant.now().minusSeconds(30L * 24 * 3600));
        refunded.setPaidAt(Instant.now());
        when(recharges.findPaidBetween(any(), any())).thenReturn(List.of(refunded));
        OpsAnalyticsQueryService service = new OpsAnalyticsQueryService(
                permission, scope, orders, mock(ShoppingSessionMapper.class), recharges);

        when(scope.allowedDeviceIds(1L)).thenReturn(null);
        var global = service.channelBreakdown(1L, 7);
        assertEquals(1, global.rechargeChannels().size());
        assertEquals(7000, global.rechargeChannels().get(0).amountCents());

        // 域受限：充值段 null（未统计），不是空列表冒充真实无充值
        when(scope.allowedDeviceIds(2L)).thenReturn(Set.of("device-a"));
        when(orders.findByDeviceIdInAndCreatedAtAfter(any(), any())).thenReturn(List.of());
        var restricted = service.channelBreakdown(2L, 7);
        assertNull(restricted.rechargeChannels());
    }
}

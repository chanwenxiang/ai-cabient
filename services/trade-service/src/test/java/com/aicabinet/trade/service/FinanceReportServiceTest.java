package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FinanceReportDto;
import com.aicabinet.common.dto.FinanceSkuDto;
import com.aicabinet.common.dto.FinanceStatsDto;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FinanceReportServiceTest {

    @Test
    void stats_scopesRevenueAndCostsToAllowedDevices() {
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        CabinetOrderLineMapper lines = mock(CabinetOrderLineMapper.class);
        InventoryWriteOffMapper writeOffs = mock(InventoryWriteOffMapper.class);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        FundBillService fundBill = mock(FundBillService.class);
        Set<String> devices = Set.of("CAB-1");
        when(scope.allowedDeviceIds(7L)).thenReturn(devices);
        // P1-24：看板切净额口径（可计状态 + 冻结毛额 − 退款），stub 换到新 mapper 方法。
        // 🔴 statuses 必须与 CommissionBaseCalc.COUNTABLE_STATUSES 同源（eq 精确比对，不是 any()）——
        //    调用方若本地另写状态清单，发佣/分账/看板就会再次口径分裂（P1-24 的病根）。
        when(orders.sumNetRevenue(eq(devices), any(), eq(null), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(1_000L);
        when(lines.sumCogsCountable(eq(devices), any(), eq(null), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(600L, 6_000L);
        when(writeOffs.sumCostCentsByDeviceIdsSince(any(), any())).thenReturn(50L);
        when(writeOffs.sumQuantityByDeviceIdsSince(any(), any())).thenReturn(1L);
        // 客单价分母与营收同源（可计状态计数），不再用无状态过滤的 createdAt 计数。
        when(orders.countCountable(eq(devices), any(), eq(null), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(4L);
        when(orders.sumNetRevenue(eq(devices), eq(null), eq(null), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(10_000L);

        FinanceStatsDto result = new FinanceReportService(orders, lines, writeOffs, scope, fundBill, null).stats(7L);

        assertEquals(1_000L, result.revenueTodayCents());
        assertEquals(400L, result.grossMarginTodayCents());
        assertEquals(250L, result.averageOrderValueTodayCents());
        assertEquals(0.4, result.grossMarginRateToday(), 0.0001);
        verify(orders, never()).sumTotalAmountSince(any(Instant.class));
        verify(orders, never()).sumTotalAmountByDeviceIdInSince(any(), any());
        verify(orders, never()).countByDeviceIdInAndCreatedAtAfter(any(), any());
    }

    /**
     * 🔴 今日订单数（客单价分母）必须与营收同源：按 {@code COUNTABLE_STATUSES} 计数，
     * PENDING/CANCELLED/FAILED/全额退款单一律不计入——旧口径按 createdAt 无状态过滤，
     * 未收到钱的单也进分母 ⇒ 客单价系统性偏低。
     */
    @Test
    void stats_orderTodayCountsOnlyCountableStatuses() {
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        CabinetOrderLineMapper lines = mock(CabinetOrderLineMapper.class);
        InventoryWriteOffMapper writeOffs = mock(InventoryWriteOffMapper.class);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        FundBillService fundBill = mock(FundBillService.class);
        // 全平台分支：显式桩 null（Mockito 对集合返回类型默认给空集合，不是 null ⇒ 会走范围分支）
        when(scope.allowedDeviceIds(9L)).thenReturn(null);
        when(orders.sumNetRevenue(eq(null), any(), eq(null), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(1_000L);
        when(orders.countCountable(eq(null), any(), eq(null), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(2L);

        FinanceStatsDto result = new FinanceReportService(orders, lines, writeOffs, scope, fundBill, null).stats(9L);

        assertEquals(2L, result.orderToday());
        assertEquals(500L, result.averageOrderValueTodayCents());
        verify(orders, never()).countByCreatedAtAfter(any());
        verify(orders, never()).countByDeviceIdInAndCreatedAtAfter(any(), any());
    }

    @Test
    void stats_returnsZerosWithoutQueryingGlobalDataWhenScopeIsEmpty() {
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        CabinetOrderLineMapper lines = mock(CabinetOrderLineMapper.class);
        InventoryWriteOffMapper writeOffs = mock(InventoryWriteOffMapper.class);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        FundBillService fundBill = mock(FundBillService.class);
        when(scope.allowedDeviceIds(8L)).thenReturn(Set.of());

        FinanceStatsDto result = new FinanceReportService(orders, lines, writeOffs, scope, fundBill, null).stats(8L);

        assertEquals(0L, result.revenueTodayCents());
        assertEquals(0L, result.orderToday());
        // 批次3 去假值：无样本客单价/毛利率未知（null），口径与时点随包下发
        org.junit.jupiter.api.Assertions.assertNull(result.averageOrderValueTodayCents());
        org.junit.jupiter.api.Assertions.assertNull(result.grossMarginRateToday());
        assertEquals(com.aicabinet.common.dto.ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND,
                result.basis());
        org.junit.jupiter.api.Assertions.assertNotNull(result.asOf());
        verify(orders, never()).sumTotalAmount();
        verify(orders, never()).sumNetRevenue(any(), any(), any(), any(Collection.class));
    }

    /**
     * MA-658：商品毛利 TOP 必须与 summary/daily 同源——只查可计状态、走净额口径，
     * 不再调用无状态过滤的 skuBreakdownSince（全退单会算成本/负毛利）。
     */
    @Test
    void report_topSkusUsesNetCountableCaliber() {
        CabinetOrderMapper orders = mock(CabinetOrderMapper.class);
        CabinetOrderLineMapper lines = mock(CabinetOrderLineMapper.class);
        InventoryWriteOffMapper writeOffs = mock(InventoryWriteOffMapper.class);
        MerchantScopeService scope = mock(MerchantScopeService.class);
        FundBillService fundBill = mock(FundBillService.class);
        FinanceReportService self = mock(FinanceReportService.class);
        when(scope.allowedDeviceIds(7L)).thenReturn(null);
        when(self.stats(7L)).thenReturn(new FinanceStatsDto(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        when(lines.financeSkuBreakdownSince(any(), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(List.<Object[]>of(new Object[]{"SKU-A", "可乐", 2L, 300L, 200L, 1L}));

        FinanceReportDto report =
                new FinanceReportService(orders, lines, writeOffs, scope, fundBill, self).report(7L, 1);

        FinanceSkuDto sku = report.topSkus().get(0);
        assertEquals("SKU-A", sku.skuId());
        assertEquals(2L, sku.qtySold());
        assertEquals(300L, sku.revenueCents());
        assertEquals(200L, sku.cogsCents());
        assertEquals(100L, sku.grossMarginCents());
        verify(lines).financeSkuBreakdownSince(any(), eq(CommissionBaseCalc.COUNTABLE_STATUSES));
        verify(lines, never()).skuBreakdownSince(any());
    }
}

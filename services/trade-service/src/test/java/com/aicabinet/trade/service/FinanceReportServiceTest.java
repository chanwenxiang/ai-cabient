package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FinanceStatsDto;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Collection;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        when(orders.countByDeviceIdInAndCreatedAtAfter(any(), any())).thenReturn(4L);
        when(orders.sumNetRevenue(eq(devices), eq(null), eq(null), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(10_000L);

        FinanceStatsDto result = new FinanceReportService(orders, lines, writeOffs, scope, fundBill, null).stats(7L);

        assertEquals(1_000L, result.revenueTodayCents());
        assertEquals(400L, result.grossMarginTodayCents());
        assertEquals(250L, result.averageOrderValueTodayCents());
        assertEquals(0.4, result.grossMarginRateToday(), 0.0001);
        verify(orders, never()).sumTotalAmountSince(any(Instant.class));
        verify(orders, never()).sumTotalAmountByDeviceIdInSince(any(), any());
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
        verify(orders, never()).sumTotalAmount();
        verify(orders, never()).sumNetRevenue(any(), any(), any(), any(Collection.class));
    }
}

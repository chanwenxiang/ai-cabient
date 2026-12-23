package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import java.time.YearMonth;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MerchantSettlementBillSchedulerTest {

    private final MerchantSettlementBillService bills = mock(MerchantSettlementBillService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final MerchantSettlementBillScheduler scheduler = new MerchantSettlementBillScheduler(bills, tasks);

    @Test
    void rebuildsWindowMonthsAndRunsDriftDetection() {
        when(tasks.tryBegin("settlement-bill", 1800)).thenReturn(true);
        List<YearMonth> months = List.of(YearMonth.of(2026, 10), YearMonth.of(2026, 11), YearMonth.of(2026, 12));
        when(bills.rebuildWindowMonths(3)).thenReturn(months);
        when(bills.rebuildMonth(YearMonth.of(2026, 10))).thenReturn(2);
        when(bills.rebuildMonth(YearMonth.of(2026, 11))).thenReturn(3);
        when(bills.rebuildMonth(YearMonth.of(2026, 12))).thenReturn(4);
        when(bills.detectConfirmedBillDrift(3)).thenReturn(1);

        scheduler.rebuildMonthlyBills();

        for (YearMonth m : months) {
            verify(bills).rebuildMonth(m);
        }
        verify(bills).detectConfirmedBillDrift(3);
        verify(tasks).finish(eq("settlement-bill"), eq("SUCCESS"), contains("共 9 商户"), anyLong());
    }

    @Test
    void rebuildFailureRecordsFailedNotSuccess() {
        when(tasks.tryBegin("settlement-bill", 1800)).thenReturn(true);
        when(bills.rebuildWindowMonths(3)).thenReturn(List.of(YearMonth.of(2026, 12)));
        when(bills.rebuildMonth(org.mockito.ArgumentMatchers.any())).thenThrow(new RuntimeException("boom"));

        scheduler.rebuildMonthlyBills();

        verify(tasks).finish(eq("settlement-bill"), eq("FAILED"), eq("boom"), anyLong());
        verify(tasks, never()).finish(eq("settlement-bill"), eq("SUCCESS"), anyString(), anyLong());
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.trade.support.ScheduleZones;
import org.junit.jupiter.api.Test;

import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MachinePayeeBillJobTest {

    private final MachinePayeeBillService bills = org.mockito.Mockito.mock(MachinePayeeBillService.class);
    private final ScheduledTaskService tasks = org.mockito.Mockito.mock(ScheduledTaskService.class);
    private final MachinePayeeBillJob job = new MachinePayeeBillJob(bills, tasks);

    @Test
    void lockNotAcquired_doesNothing() {
        when(tasks.tryBegin("machine-payee-bill", 1800)).thenReturn(false);
        job.generateMonthlyBills();
        verifyNoInteractions(bills);
        verify(tasks, never()).finish(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void generatesLastMonthBillsAndRecordsSuccess() {
        when(tasks.tryBegin("machine-payee-bill", 1800)).thenReturn(true);
        YearMonth lastMonth = YearMonth.now(ScheduleZones.ZONE).minusMonths(1);
        when(bills.generateMonthly(lastMonth)).thenReturn(4);

        job.generateMonthlyBills();

        verify(bills).generateMonthly(lastMonth);
        verify(tasks).finish(eq("machine-payee-bill"), eq("SUCCESS"), contains(lastMonth.toString()), anyLong());
    }

    @Test
    void exceptionRecordsFailedNotSuccess() {
        when(tasks.tryBegin("machine-payee-bill", 1800)).thenReturn(true);
        when(bills.generateMonthly(org.mockito.ArgumentMatchers.any())).thenThrow(new RuntimeException("db error"));
        assertDoesNotThrow(() -> job.generateMonthlyBills());
        verify(tasks).finish(eq("machine-payee-bill"), eq("FAILED"), eq("db error"), anyLong());
        verify(tasks, never()).finish(eq("machine-payee-bill"), eq("SUCCESS"), anyString(), anyLong());
    }
}

package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExpiryAlertSchedulerTest {

    private final InventoryLotService lots = mock(InventoryLotService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final ExpiryAlertScheduler scheduler = new ExpiryAlertScheduler(lots, tasks);

    @Test
    void lockNotAcquired_skipsScan() {
        when(tasks.tryBegin("expiry-alert", 600)).thenReturn(false);
        scheduler.scanExpiry();
        verifyNoInteractions(lots);
        verify(tasks, never()).finish(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void scanCountPositive_recordsCountAndZeroRecordsNoAlertSummary() {
        when(tasks.tryBegin("expiry-alert", 600)).thenReturn(true);
        when(lots.scanExpiryAlerts()).thenReturn(5, 0);

        scheduler.scanExpiry();
        verify(tasks).finish(eq("expiry-alert"), eq("SUCCESS"), contains("5 条"), anyLong());

        scheduler.scanExpiry();
        verify(tasks).finish(eq("expiry-alert"), eq("SUCCESS"), eq("本次无临期预警"), anyLong());
        verify(tasks, never()).finish(eq("expiry-alert"), eq("FAILED"), anyString(), anyLong());
    }

    @Test
    void scanFailureRecordsFailedInIndependentFinishAndRethrows() {
        // ScheduledTaskService.finish 用 REQUIRES_NEW：即使本方法 @Transactional 回滚并抛异常，FAILED 记录也不丢
        when(tasks.tryBegin("expiry-alert", 600)).thenReturn(true);
        when(lots.scanExpiryAlerts()).thenThrow(new IllegalStateException("lot scan failed"));

        assertThrows(IllegalStateException.class, () -> scheduler.scanExpiry());

        verify(tasks).finish(eq("expiry-alert"), eq("FAILED"), eq("lot scan failed"), anyLong());
        verify(tasks, never()).finish(eq("expiry-alert"), eq("SUCCESS"), anyString(), anyLong());
    }
}

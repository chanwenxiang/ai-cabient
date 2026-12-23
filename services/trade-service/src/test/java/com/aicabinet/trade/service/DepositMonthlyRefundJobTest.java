package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 押金月退还任务：调度锁互斥、成功记账、失败记 FAILED（不记假 SUCCESS）。 */
class DepositMonthlyRefundJobTest {

    private final DeviceRentalService rental = org.mockito.Mockito.mock(DeviceRentalService.class);
    private final ScheduledTaskService tasks = org.mockito.Mockito.mock(ScheduledTaskService.class);
    private final DepositMonthlyRefundJob job = new DepositMonthlyRefundJob(rental, tasks);

    @Test
    void lockNotAcquired_skipsBusinessAndFinish() {
        when(tasks.tryBegin("deposit-monthly-refund", 1800)).thenReturn(false);
        job.refundMonthly();
        verifyNoInteractions(rental);
        verify(tasks, never()).finish(eq("deposit-monthly-refund"), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), anyLong());
    }

    @Test
    void success_recordsSuccessWithProcessedCount() {
        when(tasks.tryBegin("deposit-monthly-refund", 1800)).thenReturn(true);
        when(rental.runMonthlyRefunds()).thenReturn(7);
        job.refundMonthly();
        verify(tasks).finish(eq("deposit-monthly-refund"), eq("SUCCESS"), contains("7 笔"), anyLong());
        verify(tasks, never()).finish(eq("deposit-monthly-refund"), eq("FAILED"), org.mockito.ArgumentMatchers.any(), anyLong());
    }

    @Test
    void exception_recordsFailedAndDoesNotRethrowOrRecordSuccess() {
        when(tasks.tryBegin("deposit-monthly-refund", 1800)).thenReturn(true);
        when(rental.runMonthlyRefunds()).thenThrow(new IllegalStateException("channel down"));
        assertDoesNotThrow(() -> job.refundMonthly());
        verify(tasks).finish(eq("deposit-monthly-refund"), eq("FAILED"), eq("channel down"), anyLong());
        verify(tasks, never()).finish(eq("deposit-monthly-refund"), eq("SUCCESS"), org.mockito.ArgumentMatchers.anyString(), anyLong());
    }
}

package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RechargeOrderSchedulerTest {

    private final PaymentService payments = mock(PaymentService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final RechargeOrderScheduler scheduler = new RechargeOrderScheduler(payments, tasks);

    @Test
    void partialCancelFailure_recordsFailedSoOverdueOrdersStayVisible() {
        // P2（2026-12-15）：有单取消失败 ⇒ 仍有超期单挂着，不能记 SUCCESS
        when(tasks.tryBegin("recharge-cancel", 600)).thenReturn(true);
        when(payments.autoCancelExpiredPending()).thenReturn(new PaymentService.AutoCancelResult(5, 1));

        scheduler.autoCancelExpired();

        verify(tasks).finish(eq("recharge-cancel"), eq("FAILED"), contains("失败 1 笔"), anyLong());
        verify(tasks, never()).finish(eq("recharge-cancel"), eq("SUCCESS"), anyString(), anyLong());
    }

    @Test
    void allCancelled_recordsSuccess() {
        when(tasks.tryBegin("recharge-cancel", 600)).thenReturn(true);
        when(payments.autoCancelExpiredPending()).thenReturn(new PaymentService.AutoCancelResult(3, 0));
        scheduler.autoCancelExpired();
        verify(tasks).finish(eq("recharge-cancel"), eq("SUCCESS"), contains("3 笔"), anyLong());
    }

    @Test
    void lockNotAcquired_skipsCancel() {
        when(tasks.tryBegin("recharge-cancel", 600)).thenReturn(false);
        scheduler.autoCancelExpired();
        verify(payments, never()).autoCancelExpiredPending();
    }
}

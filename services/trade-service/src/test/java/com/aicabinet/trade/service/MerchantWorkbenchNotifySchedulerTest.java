package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MerchantWorkbenchNotifySchedulerTest {

    private final MerchantNotifyService notify = mock(MerchantNotifyService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final MerchantWorkbenchNotifyScheduler scheduler = new MerchantWorkbenchNotifyScheduler(notify, tasks);

    @Test
    void lockNotAcquired_skipsDispatch() {
        when(tasks.tryBegin("merchant-notify", 600)).thenReturn(false);
        scheduler.pushWorkbenchAlerts();
        verifyNoInteractions(notify);
        verify(tasks, never()).finish(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void allSent_recordsSuccess() {
        when(tasks.tryBegin("merchant-notify", 600)).thenReturn(true);
        when(notify.dispatchWorkbenchAlerts()).thenReturn(new MerchantNotifyService.DispatchResult(6, 0));
        scheduler.pushWorkbenchAlerts();
        verify(tasks).finish(eq("merchant-notify"), eq(ScheduledTaskService.RESULT_SUCCESS), contains("6 条"), anyLong());
    }

    @Test
    void partialUserFailure_recordsFailedInsteadOfFakeSuccess() {
        // P3（2026-12-15）：部分用户推送失败不能记 SUCCESS（调度台假绿）
        when(tasks.tryBegin("merchant-notify", 600)).thenReturn(true);
        when(notify.dispatchWorkbenchAlerts()).thenReturn(new MerchantNotifyService.DispatchResult(4, 2));
        scheduler.pushWorkbenchAlerts();
        verify(tasks).finish(eq("merchant-notify"), eq(ScheduledTaskService.RESULT_FAILED),
                contains("失败 2 个用户"), anyLong());
    }

    @Test
    void exceptionRecordsFailed() {
        when(tasks.tryBegin("merchant-notify", 600)).thenReturn(true);
        when(notify.dispatchWorkbenchAlerts()).thenThrow(new RuntimeException("wx down"));
        scheduler.pushWorkbenchAlerts();
        verify(tasks).finish(eq("merchant-notify"), eq("FAILED"), eq("wx down"), anyLong());
        verify(tasks, never()).finish(eq("merchant-notify"), eq("SUCCESS"), anyString(), anyLong());
    }
}

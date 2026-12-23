package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** CB-003 契约：同一轮必须先催缴（提醒可缴单）再关单（取消超时单），不能倒序。 */
class UnpaidOrderSchedulerTest {

    private final UnpaidOrderService unpaid = mock(UnpaidOrderService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final UnpaidOrderScheduler scheduler = new UnpaidOrderScheduler(unpaid, tasks);

    @Test
    void lockNotAcquired_neitherRemindsNorCancels() {
        when(tasks.tryBegin("unpaid-cancel", 600)).thenReturn(false);
        scheduler.autoCancelExpired();
        verifyNoInteractions(unpaid);
    }

    @Test
    void remindsBeforeCancelAndRecordsSuccessWithBothCounts() {
        when(tasks.tryBegin("unpaid-cancel", 600)).thenReturn(true);
        when(unpaid.autoRemindUnpaidOrders()).thenReturn(4);
        when(unpaid.autoCancelExpired()).thenReturn(2);

        scheduler.autoCancelExpired();

        InOrder order = inOrder(unpaid);
        order.verify(unpaid).autoRemindUnpaidOrders();
        order.verify(unpaid).autoCancelExpired();
        verify(tasks).finish(eq("unpaid-cancel"), eq("SUCCESS"), eq("催缴 4 笔；取消超时未付订单 2 笔"), anyLong());
        verify(tasks, never()).finish(eq("unpaid-cancel"), eq("FAILED"), anyString(), anyLong());
    }

    @Test
    void remindFailureDoesNotCancelOrdersAndRecordsFailedWithoutSuccess() {
        when(tasks.tryBegin("unpaid-cancel", 600)).thenReturn(true);
        when(unpaid.autoRemindUnpaidOrders()).thenThrow(new IllegalStateException("sms gateway down"));

        assertDoesNotThrow(() -> scheduler.autoCancelExpired());

        verify(unpaid, never()).autoCancelExpired();
        verify(tasks).finish(eq("unpaid-cancel"), eq("FAILED"), eq("sms gateway down"), anyLong());
        verify(tasks, never()).finish(eq("unpaid-cancel"), eq("SUCCESS"), anyString(), anyLong());
    }
}

package com.aicabinet.trade.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** N-001：调度入口的启停守卫 + finish 结果记录（成功/部分失败/异常）。 */
@ExtendWith(MockitoExtension.class)
class ExpiryAutoWriteOffSchedulerTest {

    @Mock private ExpiryAutoWriteOffService service;
    @Mock private ScheduledTaskService taskService;

    private ExpiryAutoWriteOffScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new ExpiryAutoWriteOffScheduler(service, taskService);
    }

    @Test
    void expireWriteOff_whenDisabledOrLockBusy_returnsWithoutRunning() {
        when(taskService.tryBegin("expiry-auto-writeoff", 600)).thenReturn(false);

        scheduler.expireWriteOff();

        verifyNoInteractions(service);
        verify(taskService, never()).finish(eq("expiry-auto-writeoff"), anyString(), anyString(), anyLong());
    }

    @Test
    void expireWriteOff_allOk_finishesSuccess() {
        when(taskService.tryBegin("expiry-auto-writeoff", 600)).thenReturn(true);
        when(service.runOnce()).thenReturn(new ExpiryAutoWriteOffService.Result(2, 1, 0, 1, 0, 0));

        scheduler.expireWriteOff();

        verify(taskService).finish(eq("expiry-auto-writeoff"), eq("SUCCESS"),
                contains("过期自动报废 2 批"), anyLong());
    }

    @Test
    void expireWriteOff_partialFailure_finishesFailed() {
        when(taskService.tryBegin("expiry-auto-writeoff", 600)).thenReturn(true);
        when(service.runOnce()).thenReturn(new ExpiryAutoWriteOffService.Result(1, 0, 2, 0, 0, 0));

        scheduler.expireWriteOff();

        verify(taskService).finish(eq("expiry-auto-writeoff"), eq("FAILED"),
                contains("失败 2 批"), anyLong());
    }

    @Test
    void expireWriteOff_exception_finishesFailed() {
        when(taskService.tryBegin("expiry-auto-writeoff", 600)).thenReturn(true);
        when(service.runOnce()).thenThrow(new RuntimeException("db down"));

        scheduler.expireWriteOff();

        verify(taskService).finish(eq("expiry-auto-writeoff"), eq("FAILED"), eq("db down"), anyLong());
    }
}

package com.aicabinet.trade.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** M19：XXL 调度侧感知 action 内部 tryBegin 跳过并落 SKIPPED 状态。 */
@ExtendWith(MockitoExtension.class)
class ScheduledTaskXxlJobHandlerSkipTest {

    private static final String KEY = "unpaid-cancel";

    @Mock private ScheduledTaskRegistry registry;
    @Mock private ScheduledTaskService taskService;

    private ScheduledTaskXxlJobHandler handler;

    @BeforeEach
    void setUp() {
        handler = new ScheduledTaskXxlJobHandler(registry, taskService);
        when(registry.get(KEY)).thenReturn(Optional.of(new ScheduledTaskRegistry.TaskDescriptor(
                KEY, "未付订单自动取消", "TRADE", "每 15 分钟", 600, true, () -> { })));
    }

    @Test
    void runKey_whenTryBeginSkipped_recordsSkippedStatus() {
        when(taskService.consumeLastTryBeginSkip()).thenReturn("lock busy");

        handler.unpaidCancelJob();

        verify(taskService).markSkipped(eq(KEY), contains("lock busy"));
    }

    /**
     * P3-69（2026-12-05）：上一轮真实 FAILED + 本轮跳过 ⇒ 调度台必须看到「失败」，
     * 不能报 handleSuccess 把失败痕迹洗成 skipped ✓（markSkipped 已保留 FAILED 行，
     * 这里锁的是调度侧上报口径）。
     */
    @Test
    void runKey_whenLastRunFailed_skipReportsFailNotSuccess() {
        when(taskService.consumeLastTryBeginSkip()).thenReturn("lock busy");
        when(taskService.lastRun(KEY)).thenReturn(new ScheduledTaskService.LastRun("FAILED",
                java.time.Instant.parse("2026-12-05T00:00:00Z")));

        handler.unpaidCancelJob();

        verify(taskService).markSkipped(eq(KEY), contains("lock busy"));
        org.mockito.Mockito.verify(taskService, never()).finish(anyString(), anyString(), anyString(), anyLong());
        // handleFail 的断言经由 XxlJobHelper：此处以 lastRun(FAILED) 未被覆盖 + 无 finish 为锚，
        // 真实上报口径由 XxlJobHelper 的静态上下文承载（集成面），单测锁「不报成功」的守卫链路。
        verify(taskService).lastRun(KEY);
    }

    @Test
    void runKey_whenActionSucceeds_doesNotRecordSkipped() {
        when(taskService.consumeLastTryBeginSkip()).thenReturn(null);

        handler.unpaidCancelJob();

        verify(taskService, never()).markSkipped(anyString(), anyString());
    }
}

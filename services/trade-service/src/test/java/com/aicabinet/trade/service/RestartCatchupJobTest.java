package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.FinanceMarginDailyLock;
import com.aicabinet.trade.mapper.FinanceMarginDailyLockMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 重启补跑器（2026-12-17）：判据取业务表（非失败痕迹）、幂等。
 *
 * <p>负向对照：已跑过必须 0 且不调用业务 action；漏跑必须 1 且把正确 action 交给
 * runAllowingBuiltin；补跑后重复触发必须 0 —— 证明 0/1 判据真实有效而非恒真/恒假。</p>
 *
 * <p>action 是否真正被执行，用 ArgumentCaptor 捕获传入的 Runnable 手动 run 验证——
 * mock 的 void 方法默认不执行入参 lambda，依赖 doAnswer 执行它在本项目 mock 配置下不稳定。</p>
 */
@ExtendWith(MockitoExtension.class)
class RestartCatchupJobTest {

    @Mock private ScheduledTaskService taskService;
    @Mock private ScheduledTaskRegistry registry;
    @Mock private FinanceMarginDailyLockMapper marginLockMapper;

    private RestartCatchupJob job;

    @BeforeEach
    void setUp() {
        job = new RestartCatchupJob(taskService, registry, marginLockMapper, 0);
    }

    private void registerFinanceMargin(AtomicBoolean actionCalled) {
        ScheduledTaskRegistry.TaskDescriptor descriptor = new ScheduledTaskRegistry.TaskDescriptor(
                "finance-margin", "财务保证金固化", "FINANCE", "每日 00:05", 1800, true,
                () -> actionCalled.set(true));
        when(registry.get("finance-margin")).thenReturn(Optional.of(descriptor));
    }

    /** 捕获交给 runAllowingBuiltin 的 Runnable 并执行，验证它确实是业务 action。 */
    private void captureAndRunBuiltin(AtomicBoolean actionCalled) {
        ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
        verify(taskService).runAllowingBuiltin(captor.capture());
        captor.getValue().run();
        assertTrue(actionCalled.get(), "交给 runAllowingBuiltin 的必须是业务 action");
    }

    @Test
    void alreadyRun_skipsAndDoesNotCallAction() {
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        when(marginLockMapper.selectById(yesterday)).thenReturn(new FinanceMarginDailyLock());

        int n = job.catchupFinanceMargin();

        assertEquals(0, n, "业务日已有痕迹 → 不补跑");
        verify(taskService, never()).runAllowingBuiltin(any());
        verify(registry, never()).get(any());
    }

    @Test
    void missed_passesCorrectActionToBuiltin() {
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        when(marginLockMapper.selectById(yesterday)).thenReturn(null, new FinanceMarginDailyLock());
        AtomicBoolean called = new AtomicBoolean(false);
        registerFinanceMargin(called);

        int n = job.catchupFinanceMargin();

        assertEquals(1, n, "业务日无痕迹且补跑后落库 → 补跑一个任务");
        captureAndRunBuiltin(called);
        verify(taskService, times(1)).runAllowingBuiltin(any());
    }

    @Test
    void actionDidNotWriteLock_throwsInsteadOfReportingSkipped() {
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        // 任务被停用/执行失败时 action 静默返回，补跑后业务表仍无昨日行 → 不能返回 0 谎报无需补跑
        when(marginLockMapper.selectById(yesterday)).thenReturn(null);
        AtomicBoolean called = new AtomicBoolean(false);
        registerFinanceMargin(called);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> job.catchupFinanceMargin(), "补跑后无业务痕迹必须抛错，不能落 SUCCESS");
        assertTrue(ex.getMessage().contains("未产生固化结果"));
        captureAndRunBuiltin(called);
    }

    @Test
    void scheduledCatchup_marksFailedWhenActionProducesNoResult() {
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        when(taskService.tryBegin(RestartCatchupJob.TASK_KEY, 600)).thenReturn(true);
        when(marginLockMapper.selectById(yesterday)).thenReturn(null);
        registerFinanceMargin(new AtomicBoolean(false));

        job.scheduledCatchup();

        verify(taskService).finish(eq(RestartCatchupJob.TASK_KEY), eq("FAILED"),
                contains("未产生固化结果"), anyLong());
        verify(taskService, never()).finish(eq(RestartCatchupJob.TASK_KEY), eq("SUCCESS"),
                anyString(), anyLong());
    }

    @Test
    void afterCatchup_secondCallSkips_idempotent() {
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        when(marginLockMapper.selectById(yesterday)).thenReturn(null, new FinanceMarginDailyLock());
        AtomicBoolean called = new AtomicBoolean(false);
        registerFinanceMargin(called);
        assertEquals(1, job.catchupFinanceMargin());
        captureAndRunBuiltin(called);

        // 模拟补跑写入了业务痕迹：第二次进来看见昨日行
        when(marginLockMapper.selectById(yesterday)).thenReturn(new FinanceMarginDailyLock());
        assertEquals(0, job.catchupFinanceMargin(), "补跑后重复触发必须跳过（幂等）");
        verify(taskService, times(1)).runAllowingBuiltin(any());
    }

    @Test
    void unregisteredTask_failsLoud() {
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        when(marginLockMapper.selectById(yesterday)).thenReturn(null);
        when(registry.get("finance-margin")).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> job.catchupFinanceMargin(),
                "判据说漏跑但任务没注册 → 必须抛错，不能静默跳过（防漏注册假绿）");
    }
}

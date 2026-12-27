package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ScheduledTaskDto;
import com.aicabinet.common.dto.UpdateScheduledTaskMetaRequest;
import com.aicabinet.trade.domain.ScheduledTask;
import com.aicabinet.trade.mapper.ScheduledTaskMapper;
import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ScheduledTaskServiceTest {

    private final ScheduledTaskMapper mapper = mock(ScheduledTaskMapper.class);
    private final ScheduledTaskRegistry registry = mock(ScheduledTaskRegistry.class);
    private final DistributedLockService locks = mock(DistributedLockService.class);
    private final AdminAuditService audit = mock(AdminAuditService.class);

    private ScheduledTaskService service(boolean xxlEnabled) {
        when(registry.get(anyString())).thenReturn(java.util.Optional.empty());
        return new ScheduledTaskService(mapper, registry, locks, audit, null, xxlEnabled);
    }

    @Test
    void setRemark_trimsAndAudits() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("unpaid-cancel");
        row.setTaskName("未付订单自动取消");
        when(locks.tryLock(ScheduledTaskService.scheduledTaskAdminLockKey("unpaid-cancel"), 60, 5))
                .thenReturn(true);
        when(mapper.findByIdForUpdate("unpaid-cancel")).thenReturn(java.util.Optional.of(row));

        ScheduledTaskDto dto = service(false).setRemark(100L, "unpaid-cancel", " 超时关单并回滚库存 ");

        assertEquals("超时关单并回滚库存", dto.remark());
        verify(audit).appendLog(eq(100L), eq("SCHEDULED_TASK_REMARK"),
                eq("SCHEDULED_TASK"), eq("unpaid-cancel"), anyString());
        verify(locks).unlock(ScheduledTaskService.scheduledTaskAdminLockKey("unpaid-cancel"));
    }

    /**
     * updatedAt 是超期看护 NEVER_RUN 宽限起点：配置编辑（改名/说明/备注）刷它会给
     * 从未执行的任务无限续期宽限、永不告警，故这些写路径刻意不推进 updatedAt。
     */
    @Test
    void updateMetaAndRemark_doNotRefreshUpdatedAt() {
        java.time.Instant seededAt = java.time.Instant.parse("2026-12-01T00:00:00Z");
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("unpaid-cancel");
        row.setTaskName("未付订单自动取消");
        row.setEnabled(true);
        row.setUpdatedAt(seededAt);
        when(locks.tryLock(ScheduledTaskService.scheduledTaskAdminLockKey("unpaid-cancel"), 60, 5))
                .thenReturn(true);
        when(mapper.findByIdForUpdate("unpaid-cancel")).thenReturn(java.util.Optional.of(row));
        ScheduledTaskService svc = service(false);

        svc.updateMeta(100L, "unpaid-cancel", new UpdateScheduledTaskMetaRequest(
                "未付订单取消（改名）", "TRADE", "每 5 分钟", "新备注"));
        assertEquals(seededAt, row.getUpdatedAt(), "改名/说明/备注不得续期 NEVER_RUN 宽限");

        svc.setRemark(100L, "unpaid-cancel", "再改备注");
        assertEquals(seededAt, row.getUpdatedAt(), "改备注不得续期 NEVER_RUN 宽限");
    }

    /**
     * 启停只在状态真变时推进 updatedAt：刚启用要给首轮调度宽限（真变刷），
     * 对已启用任务重复点启用不得续期（未真变不刷）。
     */
    @Test
    void setEnabled_refreshesUpdatedAtOnlyOnTransition() {
        java.time.Instant seededAt = java.time.Instant.parse("2026-12-01T00:00:00Z");
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("expiry-auto-writeoff");
        row.setTaskName("过期批次自动报废");
        row.setEnabled(true);
        row.setUpdatedAt(seededAt);
        when(locks.tryLock(ScheduledTaskService.scheduledTaskAdminLockKey("expiry-auto-writeoff"), 60, 5))
                .thenReturn(true);
        when(mapper.findByIdForUpdate("expiry-auto-writeoff")).thenReturn(java.util.Optional.of(row));
        ScheduledTaskService svc = service(false);

        svc.setEnabled(100L, "expiry-auto-writeoff", true);
        assertEquals(seededAt, row.getUpdatedAt(), "重复启用（状态未真变）不得续期宽限");

        row.setEnabled(false);
        svc.setEnabled(100L, "expiry-auto-writeoff", true);
        assertTrue(row.getUpdatedAt().isAfter(seededAt), "停用→启用真变须推进宽限起点");
        assertTrue(Boolean.TRUE.equals(row.getEnabled()));
    }

    @Test
    void tryBegin_skipsDisabledTaskWithoutLock() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("x");
        row.setEnabled(false);
        when(mapper.selectById("x")).thenReturn(row);

        assertFalse(service(false).tryBegin("x", 600));
        verifyNoInteractions(locks);
    }

    @Test
    void tryBegin_acquiresLockWhenEnabled() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("x");
        row.setEnabled(true);
        when(mapper.selectById("x")).thenReturn(row);
        when(locks.tryLock("job:x", 600, 0)).thenReturn(true);

        assertTrue(service(false).tryBegin("x", 600));
    }

    @Test
    void tryBegin_yieldsManagedTaskWhenXxlEnabled() {
        assertFalse(service(true).tryBegin("unpaid-cancel", 600));
        verifyNoInteractions(locks);
    }

    @Test
    void tryBegin_allowsManagedTaskWhenForcedBuiltin() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("unpaid-cancel");
        row.setEnabled(true);
        when(mapper.selectById("unpaid-cancel")).thenReturn(row);
        when(locks.tryLock("job:unpaid-cancel", 600, 0)).thenReturn(true);

        ScheduledTaskService svc = service(true);
        boolean[] began = {false};
        svc.runAllowingBuiltin(() -> began[0] = svc.tryBegin("unpaid-cancel", 600));

        assertTrue(began[0]);
    }

    @Test
    void tryBegin_stillRunsUnmanagedWhenXxlEnabled() {
        // 业务任务全量托管后，清单外只剩超期看护（Spring 常驻）—— 它必须不受 XXL 开关影响，
        // 否则调度中心故障时它会与被看护任务同时停跑，等于拆掉唯一的报警器。
        String key = ScheduledTaskStaleMonitor.TASK_KEY;
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey(key);
        row.setEnabled(true);
        when(mapper.selectById(key)).thenReturn(row);
        when(locks.tryLock("job:" + key, 600, 0)).thenReturn(true);

        assertTrue(service(true).tryBegin(key, 600));
    }

    @Test
    void leaseLoss_interruptsHolderAndMakesGuardFail() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("x");
        row.setEnabled(true);
        when(mapper.selectById("x")).thenReturn(row);
        when(locks.tryLock("job:x", 600, 0)).thenReturn(true);
        ScheduledTaskService svc = service(false);
        assertTrue(svc.tryBegin("x", 600));
        try {
            svc.stopLeaseAndInterrupt("x", Thread.currentThread().getId(), "TEST_LOST");
            assertTrue(Thread.currentThread().isInterrupted());
            assertThrows(IllegalStateException.class, () -> svc.ensureLeaseHeld("x"));
        } finally {
            Thread.interrupted();
            svc.finish("x", "FAILED", "lease lost", System.nanoTime());
        }
    }

    @Test
    void finish_writesProvidedResultMessage() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("coupon-expire");
        when(mapper.findByIdForUpdate("coupon-expire")).thenReturn(java.util.Optional.of(row));

        service(false).finish("coupon-expire", "SUCCESS", "过期优惠券 3 张", System.nanoTime());

        assertEquals("SUCCESS", row.getLastResult());
        assertEquals("过期优惠券 3 张", row.getLastMessage());
        verify(mapper).save(row);
        verify(locks).unlock("job:coupon-expire");
    }

    @Test
    void finish_failedIncrementsDedicatedFailureCounter() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("reconciliation");
        when(mapper.findByIdForUpdate("reconciliation")).thenReturn(java.util.Optional.of(row));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        ScheduledTaskService svc = new ScheduledTaskService(mapper, registry, locks, audit, meters, false);

        svc.finish("reconciliation", "FAILED", "tradebill 500", System.nanoTime());
        svc.finish("reconciliation", "SUCCESS", "ok", System.nanoTime());

        assertEquals(1.0, meters.get("aicabinet.scheduled.task.failures")
                .tag("task_key", "reconciliation").counter().count());
    }

    /**
     * F1（收敛计划 2026-11-17）：跳过**不得**推进 last_run_at。
     * 看护的唯一判据就是它 —— 一旦跳过也刷新，「让位给 XXL 但调度中心从不派发」
     * 这种全量停摆就永远显示「刚跑过」，2026-09 那次 19 小时停摆正是这个形态。
     */
    @Test
    void markSkipped_doesNotAdvanceLastRunAt() {
        java.time.Instant lastRealRun = java.time.Instant.parse("2026-11-01T00:00:00Z");
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("reconciliation");
        row.setLastRunAt(lastRealRun);
        when(mapper.findByIdForUpdate("reconciliation")).thenReturn(java.util.Optional.of(row));

        service(false).markSkipped("reconciliation", "skipped: builtin scheduler yields to xxl-job");

        assertEquals(lastRealRun, row.getLastRunAt(), "跳过不是执行，last_run_at 必须保持上次真执行的时间");
        assertEquals("SKIPPED", row.getLastResult());
        assertTrue(row.getLastMessage().contains("yields to xxl-job"));
        verify(mapper).save(row);
    }

    /** 从未跑过的任务被跳过时，last_run_at 必须保持 null —— 否则看护的 NEVER_RUN 判据永远看不见它。 */
    @Test
    void markSkipped_keepsNeverRunRowsVisible() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("settlement-bill");
        when(mapper.findByIdForUpdate("settlement-bill")).thenReturn(java.util.Optional.of(row));

        service(false).markSkipped("settlement-bill", "skipped: builtin scheduler yields to xxl-job");

        assertNull(row.getLastRunAt(), "从未执行过的任务被跳过后仍应保持「无执行记录」，看护才能报 NEVER_RUN");
        assertEquals("SKIPPED", row.getLastResult());
    }

    /**
     * P3-69（2026-12-05）：上一轮真实失败（FAILED）痕迹不得被「跳过」覆盖。
     * 运维「立即执行」与定时触发重叠时，失败原因一旦被 SKIPPED 覆盖，调度台排障线索丢失；
     * 跳过只是「这轮没轮到我跑」，FAILED 痕迹保留到下一次真实执行（finish）为止。
     */
    @Test
    void markSkipped_preservesFailedTrace() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("reconciliation");
        row.setLastResult("FAILED");
        row.setLastMessage("tradebill 500");
        java.time.Instant lastRealRun = java.time.Instant.parse("2026-12-05T00:00:00Z");
        row.setLastRunAt(lastRealRun);
        when(mapper.findByIdForUpdate("reconciliation")).thenReturn(java.util.Optional.of(row));

        service(false).markSkipped("reconciliation", "skipped: manual rerun overlapped");

        assertEquals("FAILED", row.getLastResult(), "跳过不得覆盖上一轮 FAILED 痕迹");
        assertEquals("tradebill 500", row.getLastMessage(), "失败原因必须原样保留");
        assertEquals(lastRealRun, row.getLastRunAt());
        verify(mapper, never()).save(any());
    }

    /**
     * F1：心跳续租的前置判据三态。替一个已终止的线程续租，等于把锁钉死到续租上限，
     * 全集群在该任务上静默空转 —— 这比「锁自然过期后被接管」糟糕得多。
     */
    @Test
    void renewalGuard_distinguishesFlagGoneFromDeadThread() {
        Thread current = Thread.currentThread();
        assertEquals(ScheduledTaskService.RenewalGuard.CONTINUE,
                ScheduledTaskService.inspectRenewalGuard(current, current.getId()));
        assertEquals(ScheduledTaskService.RenewalGuard.STOP_FLAG_GONE,
                ScheduledTaskService.inspectRenewalGuard(null, current.getId()));

        Thread other = new Thread(() -> { }, "other-holder");
        assertEquals(ScheduledTaskService.RenewalGuard.STOP_FLAG_GONE,
                ScheduledTaskService.inspectRenewalGuard(other, current.getId()));

        Thread dead = new Thread(() -> { }, "dead-holder");
        dead.start();
        try {
            dead.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待线程结束被中断", e);
        }
        assertEquals(ScheduledTaskService.RenewalGuard.STOP_THREAD_DEAD,
                ScheduledTaskService.inspectRenewalGuard(dead, dead.getId()));
    }

    /**
     * MA-435：失锁后任务体仍可能带着「成功」回来。finish 必须把它改写成 FAILED 并保留原文，
     * 否则调度台会显示两个实例都成功，而实际这一轮的结果已不可信。
     */
    @Test
    void finish_forcesFailedWhenLeaseWasAborted() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("x");
        when(mapper.findByIdForUpdate("x")).thenReturn(java.util.Optional.of(row));

        ScheduledTaskService svc = service(false);
        // 模拟心跳判定 LOST：这里 holder 不在 map 里，不会真的 interrupt 当前线程。
        svc.stopLeaseAndInterrupt("x", Thread.currentThread().getId(), "LOST");

        svc.finish("x", ScheduledTaskService.RESULT_SUCCESS, "处理 10 条", System.nanoTime());

        assertEquals(ScheduledTaskService.RESULT_FAILED, row.getLastResult());
        assertTrue(row.getLastMessage().contains("锁已丢失"), row.getLastMessage());
        assertTrue(row.getLastMessage().contains("处理 10 条"), "原文必须保留以便排障");
    }

    /** 未失锁时 finish 行为不变：这条用例防「加了改写后把所有成功都判红」。 */
    @Test
    void finish_keepsSuccessWhenNoLeaseAbort() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("y");
        when(mapper.findByIdForUpdate("y")).thenReturn(java.util.Optional.of(row));

        service(false).finish("y", ScheduledTaskService.RESULT_SUCCESS, "ok", System.nanoTime());

        assertEquals(ScheduledTaskService.RESULT_SUCCESS, row.getLastResult());
        assertEquals("ok", row.getLastMessage());
    }

    /** 失锁标记是一次性的：同一 taskKey 收尾后，下一轮成功不得再被改写。 */
    @Test
    void finish_abortFlagIsSingleUse() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("z");
        when(mapper.findByIdForUpdate("z")).thenReturn(java.util.Optional.of(row));

        ScheduledTaskService svc = service(false);
        svc.stopLeaseAndInterrupt("z", Thread.currentThread().getId(), "MAX_RENEWALS");
        svc.finish("z", ScheduledTaskService.RESULT_SUCCESS, "first", System.nanoTime());
        assertEquals(ScheduledTaskService.RESULT_FAILED, row.getLastResult());

        svc.finish("z", ScheduledTaskService.RESULT_SUCCESS, "second", System.nanoTime());
        assertEquals("second", row.getLastMessage());
        assertEquals(ScheduledTaskService.RESULT_SUCCESS, row.getLastResult());
    }

    /** R19-B：锁前启用、抢锁后被停用，本轮不得执行且必须释放刚抢到的锁。 */
    @Test
    void tryBegin_rechecksEnabledAfterLock() {
        ScheduledTask enabled = new ScheduledTask();
        enabled.setTaskKey("x");
        enabled.setEnabled(true);
        ScheduledTask disabled = new ScheduledTask();
        disabled.setTaskKey("x");
        disabled.setEnabled(false);
        when(mapper.selectById("x")).thenReturn(enabled, disabled);
        when(locks.tryLock("job:x", 600, 0)).thenReturn(true);

        assertFalse(service(false).tryBegin("x", 600));
        verify(locks).unlock("job:x");
    }

    /** 抢锁后复核查库抛错时必须立即解锁，不能等租约到期才恢复调度。 */
    @Test
    void tryBegin_unlocksWhenAfterLockRecheckFails() {
        ScheduledTask enabled = new ScheduledTask();
        enabled.setTaskKey("x");
        enabled.setEnabled(true);
        when(mapper.selectById("x"))
                .thenReturn(enabled)
                .thenThrow(new IllegalStateException("db unavailable"));
        when(locks.tryLock("job:x", 600, 0)).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> service(false).tryBegin("x", 600));
        verify(locks).unlock("job:x");
    }

    /** R19-B：长批处理中途被停用，ensureLeaseHeld 必须止住后续批次。 */
    @Test
    void ensureLeaseHeld_throwsWhenDisabledDuringRun() {
        ScheduledTask enabled = new ScheduledTask();
        enabled.setTaskKey("x");
        enabled.setEnabled(true);
        ScheduledTask disabled = new ScheduledTask();
        disabled.setTaskKey("x");
        disabled.setEnabled(false);
        when(mapper.selectById("x")).thenReturn(enabled, enabled, disabled);
        when(locks.tryLock("job:x", 600, 0)).thenReturn(true);
        ScheduledTaskService svc = service(false);
        assertTrue(svc.tryBegin("x", 600));
        try {
            assertThrows(IllegalStateException.class, () -> svc.ensureLeaseHeld("x"));
        } finally {
            svc.finish("x", "FAILED", "disabled during run", System.nanoTime());
        }
    }

    /** R19-B：嵌套子任务 finish 后，外层任务的 ensureLeaseHeld 仍须有效。 */
    @Test
    void nestedTasks_restoreOuterCurrentTask() {
        ScheduledTask row = new ScheduledTask();
        row.setEnabled(true);
        when(mapper.selectById(anyString())).thenReturn(row);
        when(locks.tryLock(anyString(), eq(600L), eq(0L))).thenReturn(true);
        ScheduledTaskService svc = service(false);
        assertTrue(svc.tryBegin("outer", 600));
        assertTrue(svc.tryBegin("inner", 600));
        svc.finish("inner", "SUCCESS", "ok", System.nanoTime());
        // 若当前任务被子任务清空，这里会静默放行（旧单值 ThreadLocal 的缺陷）。
        svc.ensureLeaseHeld();
        svc.finish("outer", "SUCCESS", "ok", System.nanoTime());
    }

    /** R19-B：旧代线程迟到 finish 不得解锁/覆盖正在跑的新一代。 */
    @Test
    void finish_fromNonHolderThread_doesNotUnlockOrRecord() throws Exception {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("x");
        row.setEnabled(true);
        when(mapper.selectById("x")).thenReturn(row);
        when(locks.tryLock("job:x", 600, 0)).thenReturn(true);
        ScheduledTaskService svc = service(false);
        java.util.concurrent.CountDownLatch began = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread holder = new Thread(() -> {
            svc.tryBegin("x", 600);
            began.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            svc.finish("x", "SUCCESS", "holder done", System.nanoTime());
        }, "holder-generation");
        holder.start();
        began.await();
        // 主线程模拟旧代迟到收尾：持锁标志是 holder 线程，必须整段忽略。
        svc.finish("x", "SUCCESS", "stale generation", System.nanoTime());
        verify(locks, never()).unlock("job:x");
        verify(mapper, never()).save(any());
        release.countDown();
        holder.join();
        verify(locks).unlock("job:x");
    }

    /**
     * L-04：失锁标记按 generation 判代际，不按线程 id。旧代失锁后同一线程被池复用
     * 跑新一代，新一代成功不得被旧代残留标记误判 FAILED；旧代迟到 finish 被忽略
     * 并清理自己的标记，之后再跑一代仍为 SUCCESS。
     */
    @Test
    void abortedMarker_doesNotFailNextGenerationOnReusedThread() {
        ScheduledTask row = new ScheduledTask();
        row.setTaskKey("x");
        row.setEnabled(true);
        when(mapper.selectById("x")).thenReturn(row);
        when(mapper.findByIdForUpdate("x")).thenReturn(java.util.Optional.of(row));
        when(locks.tryLock("job:x", 600, 0)).thenReturn(true);
        ScheduledTaskService svc = service(false);

        // 第一代：失锁被中断，finish 迟迟未到（标记残留）
        assertTrue(svc.tryBegin("x", 600));
        svc.stopLeaseAndInterrupt("x", Thread.currentThread().getId(), "LOST");
        Thread.interrupted();

        // 第二代复用同一线程：成功不得误判 FAILED
        assertTrue(svc.tryBegin("x", 600));
        svc.finish("x", "SUCCESS", "second generation ok", System.nanoTime());
        assertEquals("SUCCESS", row.getLastResult());
        assertEquals("second generation ok", row.getLastMessage());

        // 第一代迟到 finish：旧代忽略，不覆盖第二代结果，并清理残留标记
        svc.finish("x", "SUCCESS", "stale first generation", System.nanoTime());
        assertEquals("second generation ok", row.getLastMessage());

        // 第三代同线程再跑：仍 SUCCESS（标记已清/代际不等）
        assertTrue(svc.tryBegin("x", 600));
        svc.finish("x", "SUCCESS", "third generation ok", System.nanoTime());
        assertEquals("SUCCESS", row.getLastResult());
        assertEquals("third generation ok", row.getLastMessage());
    }
}

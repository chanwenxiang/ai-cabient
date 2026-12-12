package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.service.wallet.WalletMutationOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SplitReversalReplayScheduler} 回归钉 + 二审 P0 回归钉：
 * ① 清账必须 set(0L)（V537 该列 NOT NULL，set(null) 撞约束 ⇒ 扣款已提交清账失败 ⇒
 *    每 30 分钟重复扣款——首版实 BUG，此处锁死 0L 口径）；
 * ② APPLIED 时扣款在前清账在后（事务原子由 @Transactional + FOR UPDATE 承载）；
 * ③ FROZEN_DEFERRED 不动清列；
 * ④ 外层循环必须经 self 代理调 replayOne（直调 this = 无事务 = P0 复现形态）；
 * ⑤ 无欠账行整轮空转不碰钱包。
 */
@ExtendWith(MockitoExtension.class)
class SplitReversalReplaySchedulerTest {

    static {
        // Wrappers.lambda 需 TableInfo 缓存（OpsWarehouseControllerTest 同款初始化）
        com.baomidou.mybatisplus.core.MybatisConfiguration cfg = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(cfg, ""),
                OrderRevenueSplit.class);
    }

    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private ScheduledTaskService taskService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private SplitReversalReplayScheduler self;

    private SplitReversalReplayScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new SplitReversalReplayScheduler(
                splitRepository, merchantWalletService, taskService, opsExceptionService, self);
    }

    private OrderRevenueSplit split(String splitId, String merchantId, long pending) {
        OrderRevenueSplit split = new OrderRevenueSplit();
        split.setSplitId(splitId);
        split.setMerchantId(merchantId);
        split.setOrderId("O-" + splitId);
        split.setWalletReversalPendingCents(pending);
        split.setFailureReason("钱包冲正待人工：冲回将击穿提现冻结（ALERT_WALLET_FROZEN_REVERSAL_DEFERRED）");
        return split;
    }

    @Test
    @SuppressWarnings("unchecked")
    void replayAppliesThenClearsPendingToZero_notNull() {
        OrderRevenueSplit row = split("S-7", "M-1", 250);
        when(splitRepository.selectOne(any())).thenReturn(row);
        when(merchantWalletService.debitIfAbsentGuarded(eq("M-1"), eq(250L), eq("SPLIT_PARTIAL_REVERSE"),
                eq("SPLIT_REPLAY"), anyString(), anyString())).thenReturn(WalletMutationOutcome.APPLIED);
        when(splitRepository.update(any(), any())).thenReturn(1);

        String outcome = scheduler.replayOne("S-7", "20261202120000");

        assertEquals("REPLAYED", outcome);
        // 二审 P0 回归钉：清账 set 的必须是 0L，绝不能是 null（V537 NOT NULL）。
        // getSqlSet 需 MyBatis lambda cache（单测环境无 TableInfo），故静态钉源码形态
        try {
            String src = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "src/main/java/com/aicabinet/trade/service/SplitReversalReplayScheduler.java"));
            assertTrue(src.contains("set(OrderRevenueSplit::getWalletReversalPendingCents, 0L)"),
                    "清账必须 set(0L)——set(null) 撞 V537 NOT NULL ⇒ 每轮重复扣款（首版实 BUG）");
            assertTrue(!src.contains("getWalletReversalPendingCents, null"),
                    "不得 set(null)：V537 NOT NULL ⇒ 每轮重复扣款");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("读源码失败（测试须从 trade-service 模块根运行）", e);
        }
        // 扣款在前、清账在后（同事务由 @Transactional 承载）
        InOrder inOrder = inOrder(merchantWalletService, splitRepository);
        inOrder.verify(merchantWalletService).debitIfAbsentGuarded(any(), anyLong(), anyString(), anyString(), anyString(), anyString());
        inOrder.verify(splitRepository).update(any(), any());
    }

    @Test
    void frozenDeferredKeepsPendingUntouched() {
        OrderRevenueSplit row = split("S-8", "M-2", 300);
        when(splitRepository.selectOne(any())).thenReturn(row);
        when(merchantWalletService.debitIfAbsentGuarded(eq("M-2"), eq(300L), anyString(), anyString(),
                anyString(), anyString())).thenReturn(WalletMutationOutcome.FROZEN_DEFERRED);

        String outcome = scheduler.replayOne("S-8", "20261202120000");

        assertEquals("FROZEN", outcome);
        verify(splitRepository, never()).update(any(), any());
    }

    @Test
    void zeroPendingSkipsWallet() {
        when(splitRepository.selectOne(any())).thenReturn(split("S-9", "M-3", 0));

        String outcome = scheduler.replayOne("S-9", "20261202120000");

        assertEquals("SKIP", outcome);
        verify(merchantWalletService, never()).debitIfAbsentGuarded(any(), anyLong(), any(), any(), any(), any());
        verify(splitRepository, never()).update(any(), any());
    }

    @Test
    void roundScansAndDelegatesToSelfProxy() {
        // 外层循环必须经 self 代理调 replayOne（直调 this = 无事务 = P0 复现形态）
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        OrderRevenueSplit row = split("S-7", "M-1", 250);
        when(splitRepository.selectList(any())).thenReturn(List.of(row));
        when(self.replayOne(eq("S-7"), anyString())).thenReturn("REPLAYED");

        scheduler.replayDeferredReversals();

        verify(self).replayOne(eq("S-7"), anyString());
        verify(taskService).finish(eq(SplitReversalReplayScheduler.TASK_KEY), eq("SUCCESS"), anyString(), anyLong());
    }

    @Test
    void emptyRoundFinishesWithoutWallet() {
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        when(splitRepository.selectList(any())).thenReturn(List.of());

        scheduler.replayDeferredReversals();

        verify(self, never()).replayOne(anyString(), anyString());
        verify(merchantWalletService, never()).debitIfAbsentGuarded(any(), anyLong(), any(), any(), any(), any());
        verify(taskService).finish(eq(SplitReversalReplayScheduler.TASK_KEY), eq("SUCCESS"), anyString(), anyLong());
    }

    @Test
    void singleRowFailureIsIsolatedAndRemainingRowsStillReplay() {
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        OrderRevenueSplit bad = split("S-1", "M-1", 100);
        OrderRevenueSplit good = split("S-2", "M-2", 200);
        when(splitRepository.selectList(any())).thenReturn(List.of(bad, good));
        when(self.replayOne(eq("S-1"), anyString())).thenThrow(new RuntimeException("钱包锁超时 409"));
        when(self.replayOne(eq("S-2"), anyString())).thenReturn("REPLAYED");

        scheduler.replayDeferredReversals();

        verify(self).replayOne(eq("S-1"), anyString());
        verify(self).replayOne(eq("S-2"), anyString());
        verify(taskService).finish(eq(SplitReversalReplayScheduler.TASK_KEY), eq("FAILED"),
                org.mockito.ArgumentMatchers.contains("行失败=1"), anyLong());
    }

    /**
     * 2026-12-12 回归钉：前 50 行全是 FROZEN 时，第 51 行之后仍能被扫到。
     *
     * <p>旧实现每轮都「按 split_id 升序取前 50」，冻结行欠账原样保留、永远占着结果集前部，
     * split_id 更大的欠账永久挂账而任务仍记 SUCCESS。轮转游标必须让第二轮从上一轮末尾之后续扫。</p>
     */
    @Test
    void frozenHeadRows_doNotStarveRowsBehindCursor() {
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        List<OrderRevenueSplit> head = new java.util.ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            head.add(split(String.format("S-%03d", i), "M-" + i, 100));
        }
        OrderRevenueSplit tail = split("S-051", "M-51", 100);
        when(splitRepository.selectList(any())).thenReturn(head, List.of(tail));
        when(self.replayOne(anyString(), anyString())).thenReturn("FROZEN");

        scheduler.replayDeferredReversals();
        scheduler.replayDeferredReversals();

        verify(self).replayOne(eq("S-051"), anyString());
    }

    /** 同一 split 连续 3 轮仍 FROZEN ⇒ 单独告警（计数归零，不每轮刷屏）。 */
    @Test
    void frozenStreak_reportsOnceThresholdReached() {
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        OrderRevenueSplit row = split("S-7", "M-1", 250);
        when(splitRepository.selectList(any())).thenReturn(List.of(row));
        when(self.replayOne(eq("S-7"), anyString())).thenReturn("FROZEN");

        scheduler.replayDeferredReversals();
        scheduler.replayDeferredReversals();
        verify(opsExceptionService, never()).report(anyString(), anyString(), any(), anyString(), anyString());
        scheduler.replayDeferredReversals();

        verify(opsExceptionService).report(eq("SPLIT_REVERSAL_REPLAY_FROZEN_STUCK"), eq("HIGH"),
                any(), anyString(), anyString());
    }
}

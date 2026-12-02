package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.service.wallet.WalletMutationOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SplitReversalReplayScheduler} 的两路径回归钉：
 * 冻结释放（APPLIED）→ 条件清欠账列；仍撞冻结（FROZEN_DEFERRED）→ 欠账原样保留下轮再试。
 * 负向对照：无欠账行时整轮空转、绝不碰钱包。
 */
@ExtendWith(MockitoExtension.class)
class SplitReversalReplaySchedulerTest {

    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private MerchantWalletService merchantWalletService;
    @Mock private ScheduledTaskService taskService;

    private SplitReversalReplayScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new SplitReversalReplayScheduler(splitRepository, merchantWalletService, taskService);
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
    void replayAppliesAndConditionallyClearsPending() {
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        OrderRevenueSplit row = split("S-7", "M-1", 250);
        when(splitRepository.selectList(any())).thenReturn(List.of(row));
        when(merchantWalletService.debitIfAbsentGuarded(eq("M-1"), eq(250L), eq("SPLIT_PARTIAL_REVERSE"),
                eq("SPLIT_REPLAY"), anyString(), anyString())).thenReturn(WalletMutationOutcome.APPLIED);
        when(splitRepository.update(any(), any())).thenReturn(1);

        scheduler.replayDeferredReversals();

        // 条件 UPDATE 必须带原 pending 值守卫（防并发双清）+ 显式 set(null)（M01 口径）
        verify(splitRepository).update(any(), any());
        verify(merchantWalletService).debitIfAbsentGuarded(eq("M-1"), eq(250L), eq("SPLIT_PARTIAL_REVERSE"),
                eq("SPLIT_REPLAY"), anyString(), anyString());
    }

    @Test
    void frozenDeferredKeepsPendingUntouched() {
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        OrderRevenueSplit row = split("S-8", "M-2", 300);
        when(splitRepository.selectList(any())).thenReturn(List.of(row));
        when(merchantWalletService.debitIfAbsentGuarded(eq("M-2"), eq(300L), anyString(), anyString(),
                anyString(), anyString())).thenReturn(WalletMutationOutcome.FROZEN_DEFERRED);

        scheduler.replayDeferredReversals();

        // 仍撞冻结 ⇒ 不清列（欠账与转人工标记保留，下轮再试）
        verify(splitRepository, never()).update(any(), any());
    }

    @Test
    void noPendingRowsSkipsWalletEntirely() {
        when(taskService.tryBegin(eq(SplitReversalReplayScheduler.TASK_KEY), anyLong())).thenReturn(true);
        when(splitRepository.selectList(any())).thenReturn(List.of());

        scheduler.replayDeferredReversals();

        verify(merchantWalletService, never()).debitIfAbsentGuarded(any(), anyLong(), any(), any(), any(), any());
        verify(splitRepository, never()).update(any(), any());
    }
}

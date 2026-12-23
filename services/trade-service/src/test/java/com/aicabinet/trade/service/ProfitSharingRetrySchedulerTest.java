package com.aicabinet.trade.service;

import com.aicabinet.trade.config.ProfitSharingProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.OrderSplitReturnLeg;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.OrderSplitReturnLegMapper;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProfitSharingRetrySchedulerTest {

    private final OrderRevenueSplitMapper splits = mock(OrderRevenueSplitMapper.class);
    private final OrderSplitReturnLegMapper legs = mock(OrderSplitReturnLegMapper.class);
    private final MerchantMapper merchants = mock(MerchantMapper.class);
    private final WeChatProfitSharingService wxPs = mock(WeChatProfitSharingService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);

    private ProfitSharingRetryScheduler scheduler(ProfitSharingProperties props) {
        return new ProfitSharingRetryScheduler(props, splits, legs, merchants, wxPs, tasks);
    }

    @Test
    void disabledOrApiNotReady_finishesSuccessWithReasonAndQueriesNothing() {
        when(tasks.tryBegin("profit-sharing-retry", 600)).thenReturn(true);

        // 分账开关关：早退但在 finally 记 SUCCESS 并写明原因
        scheduler(new ProfitSharingProperties(false, false, true, 10)).retryFailedSplits();
        verify(tasks).finish(eq("profit-sharing-retry"), eq("SUCCESS"), eq("分账未启用"), anyLong());

        ProfitSharingRetryScheduler readyBlocked = scheduler(
                new ProfitSharingProperties(true, false, true, 10));
        when(wxPs.isApiReady()).thenReturn(false);
        readyBlocked.retryFailedSplits();
        verify(tasks).finish(eq("profit-sharing-retry"), eq("SUCCESS"), eq("分账接口未就绪"), anyLong());

        verify(splits, never()).findTop20ByStatusOrderByCreatedAtAsc(anyString());
        verify(legs, never()).findOpenLegs(anyInt());
    }

    @Test
    void batchCappedAt20AndLegSplitMergesMerchants() {
        ProfitSharingProperties props = new ProfitSharingProperties(true, false, true, 50);
        when(tasks.tryBegin("profit-sharing-retry", 600)).thenReturn(true);
        when(wxPs.isApiReady()).thenReturn(true);

        List<OrderRevenueSplit> failedSplits = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            OrderRevenueSplit s = mock(OrderRevenueSplit.class);
            when(s.getMerchantId()).thenReturn(i < 3 ? "M-SAME" : "M-" + i);
            failedSplits.add(s);
        }
        when(splits.findTop20ByStatusOrderByCreatedAtAsc("WECHAT_FAILED")).thenReturn(failedSplits);

        OrderSplitReturnLeg failedLeg = mock(OrderSplitReturnLeg.class);
        when(failedLeg.getStatus()).thenReturn(ProfitSharingReturnLegService.STATUS_FAILED);
        when(failedLeg.getSplitId()).thenReturn("S-LEG-1");
        OrderSplitReturnLeg pendingLeg = mock(OrderSplitReturnLeg.class);
        when(pendingLeg.getStatus()).thenReturn("PENDING");
        when(pendingLeg.getSplitId()).thenReturn("S-LEG-2");
        List<OrderSplitReturnLeg> openLegs = List.of(failedLeg, pendingLeg);
        when(legs.findOpenLegs(20)).thenReturn(openLegs);

        OrderRevenueSplit legSplit = mock(OrderRevenueSplit.class);
        when(legSplit.getMerchantId()).thenReturn("M-LEG");
        when(splits.selectBatchIds(any())).thenReturn(List.of(legSplit));

        Merchant m = mock(Merchant.class);
        when(m.getMerchantId()).thenReturn("M-SAME");
        when(merchants.findAllById(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(m));

        when(wxPs.retryFailedSplits(anyList(), anyMap())).thenReturn(2);
        when(wxPs.pollOpenReturnLegs(openLegs)).thenReturn(1);
        when(wxPs.retryFailedReturnLegs(anyList(), anyMap())).thenReturn(3);

        scheduler(props).retryFailedSplits();

        // batch=50 被封顶到 20：findOpenLegs(20) 与 retryFailedSplits 列表截断 20 条
        verify(legs).findOpenLegs(20);
        verify(wxPs).retryFailedSplits(org.mockito.ArgumentMatchers.argThat(l -> l.size() == 20), anyMap());
        // 只有 FAILED 腿进入「重试回退」，PENDING 腿只进入「轮询确认」
        verify(wxPs).pollOpenReturnLegs(openLegs);
        verify(wxPs).retryFailedReturnLegs(
                org.mockito.ArgumentMatchers.argThat(l -> l.size() == 1 && l.get(0) == failedLeg), anyMap());
        verify(tasks).finish(eq("profit-sharing-retry"), eq("SUCCESS"),
                eq("重试分账 2 条；确认回退 1 条；重试回退 3 条"), anyLong());
    }

    @Test
    void serviceExceptionRecordsFailedAndRethrows() {
        when(tasks.tryBegin("profit-sharing-retry", 600)).thenReturn(true);
        when(wxPs.isApiReady()).thenReturn(true);
        when(splits.findTop20ByStatusOrderByCreatedAtAsc("WECHAT_FAILED")).thenReturn(List.of());
        when(legs.findOpenLegs(anyInt())).thenReturn(List.of());
        when(wxPs.retryFailedSplits(anyList(), anyMap())).thenThrow(new IllegalStateException("wechat timeout"));

        assertThrows(IllegalStateException.class, () ->
                scheduler(new ProfitSharingProperties(true, false, true, 10)).retryFailedSplits());

        verify(tasks).finish(eq("profit-sharing-retry"), eq("FAILED"), eq("wechat timeout"), anyLong());
        verify(tasks, never()).finish(eq("profit-sharing-retry"), eq("SUCCESS"), anyString(), anyLong());
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FinanceMarginLockDto;
import com.aicabinet.trade.support.ScheduleZones;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FinanceMarginLockSchedulerTest {

    private final FundBillService fundBills = mock(FundBillService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final FinanceMarginLockScheduler scheduler = new FinanceMarginLockScheduler(fundBills, tasks);

    @Test
    void lockNotAcquired_doesNotSolidify() {
        when(tasks.tryBegin("finance-margin", 1800)).thenReturn(false);
        scheduler.solidifyYesterday();
        verify(fundBills, never()).solidifyMargin(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(tasks, never()).finish(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void solidifiesYesterdayForFullScopeWithNullOperatorId() {
        when(tasks.tryBegin("finance-margin", 1800)).thenReturn(true);
        LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
        FinanceMarginLockDto dto = mock(FinanceMarginLockDto.class);
        when(dto.orderCount()).thenReturn(42L);
        when(fundBills.solidifyMargin(isNull(), eq(yesterday))).thenReturn(dto);

        scheduler.solidifyYesterday();

        // operatorId 必须传 null（全平台口径），不能拿调度上下文伪造 operatorId
        verify(fundBills).solidifyMargin(isNull(), eq(yesterday));
        verify(tasks).finish(eq("finance-margin"), eq("SUCCESS"), contains("42"), anyLong());
    }

    @Test
    void solidifyFailureRecordsFailed() {
        when(tasks.tryBegin("finance-margin", 1800)).thenReturn(true);
        when(fundBills.solidifyMargin(isNull(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT, "formula mismatch"));
        scheduler.solidifyYesterday();
        verify(tasks).finish(eq("finance-margin"), eq("FAILED"), org.mockito.ArgumentMatchers.anyString(), anyLong());
        verify(tasks, never()).finish(eq("finance-margin"), eq("SUCCESS"), anyString(), anyLong());
    }
}

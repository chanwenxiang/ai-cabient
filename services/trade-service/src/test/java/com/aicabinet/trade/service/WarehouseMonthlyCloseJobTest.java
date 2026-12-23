package com.aicabinet.trade.service;

import com.aicabinet.common.dto.WarehouseDto;
import com.aicabinet.trade.support.ScheduleZones;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WarehouseMonthlyCloseJobTest {

    private final WarehouseMonthlyCloseSheetService sheets = mock(WarehouseMonthlyCloseSheetService.class);
    private final WarehouseService warehouses = mock(WarehouseService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final WarehouseMonthlyCloseJob job = new WarehouseMonthlyCloseJob(sheets, warehouses, tasks);

    private static String expectedMonthLabel() {
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
        YearMonth target = today.getDayOfMonth() >= 26 ? YearMonth.from(today) : YearMonth.from(today).minusMonths(1);
        return target.toString();
    }

    @Test
    void onlyActiveWarehousesAreDraftedWithSystemOperatorAndPartialFailureMarksTaskFailed() {
        when(tasks.tryBegin(WarehouseMonthlyCloseJob.TASK_KEY, 1800)).thenReturn(true);
        String month = expectedMonthLabel();
        when(warehouses.listWarehouses()).thenReturn(List.of(
                new WarehouseDto("WH-OK", "正常仓", null, "ACTIVE", null, null, List.of()),
                new WarehouseDto("WH-INACTIVE", "停用仓", null, "DISABLED", null, null, List.of()),
                new WarehouseDto("WH-BAD", "异常仓", null, "active", null, null, List.of())));
        when(sheets.ensureDraft(0L, "WH-OK", month)).thenReturn(true);
        when(sheets.ensureDraft(0L, "WH-BAD", month)).thenThrow(new RuntimeException("stock missing"));

        job.ensureLastClosedPeriodSheets();

        // 系统操作者 user_id=0；状态忽略大小写 ACTIVE；停用仓跳过
        verify(sheets).ensureDraft(eq(0L), eq("WH-OK"), eq(month));
        verify(sheets, never()).ensureDraft(anyLong(), eq("WH-INACTIVE"), anyString());
        verify(sheets).ensureDraft(eq(0L), eq("WH-BAD"), eq(month));
        // 单个仓失败不影响其它仓，但整体任务必须标 FAILED 让运营台看见 partial failure
        verify(tasks).finish(eq(WarehouseMonthlyCloseJob.TASK_KEY), eq("FAILED"),
                contains("WH-BAD"), anyLong());
        verify(tasks, times(2)).ensureLeaseHeld();
    }

    @Test
    void allSuccessOrSkippedRecordsSuccess() {
        when(tasks.tryBegin(WarehouseMonthlyCloseJob.TASK_KEY, 1800)).thenReturn(true);
        String month = expectedMonthLabel();
        when(warehouses.listWarehouses()).thenReturn(List.of(
                new WarehouseDto("WH-1", "一仓", null, "ACTIVE", null, null, List.of())));
        when(sheets.ensureDraft(0L, "WH-1", month)).thenReturn(false);

        job.ensureLastClosedPeriodSheets();

        verify(tasks).finish(eq(WarehouseMonthlyCloseJob.TASK_KEY), eq("SUCCESS"),
                contains("已有单跳过 1 仓"), anyLong());
    }

    @Test
    void outerFailureRecordsFailedAndRethrows() {
        when(tasks.tryBegin(WarehouseMonthlyCloseJob.TASK_KEY, 1800)).thenReturn(true);
        when(warehouses.listWarehouses()).thenThrow(new IllegalStateException("pg down"));

        assertThrows(IllegalStateException.class, () -> job.ensureLastClosedPeriodSheets());

        verify(tasks).finish(eq(WarehouseMonthlyCloseJob.TASK_KEY), eq("FAILED"), eq("pg down"), anyLong());
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.EmptyOrderRateMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 柜机空单率监控：阈值（默认 >30%）+ 样本下限（默认 ≥10）+ 分级
 * （≥50% CRITICAL）+ 同柜同日 dedup 锚定。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EmptyOrderRateMonitorServiceTest {

    @Mock private EmptyOrderRateMapper emptyOrderRateMapper;
    @Mock private OpsExceptionService opsExceptionService;

    private EmptyOrderRateMonitorService service;
    private final LocalDate day = LocalDate.of(2026, 12, 23);

    @BeforeEach
    void setUp() {
        service = new EmptyOrderRateMonitorService(emptyOrderRateMapper, opsExceptionService);
    }

    private static LinkedHashMap<String, Object> row(String deviceId, long total, long empty) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("device_id", deviceId);
        row.put("total_sessions", total);
        row.put("empty_sessions", empty);
        return row;
    }

    @Test
    void evaluateDay_rateAboveThreshold_reportsHighWithDeviceDayDedup() {
        when(emptyOrderRateMapper.selectDailyEmptyOrderRate(any(), any(), eq(10)))
                .thenReturn(List.of(row("D1", 20, 8)));

        EmptyOrderRateMonitorService.Result result = service.evaluateDay(day);

        assertEquals(1, result.evaluatedDevices());
        assertEquals(1, result.alertedDevices());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(opsExceptionService).report(eq("DEVICE_EMPTY_ORDER_RATE"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("D1:2026-12-23"), eq("柜机空单率异常"), detail.capture());
        assertTrue(detail.getValue().contains("空单 8 / 完成会话 20"));
    }

    @Test
    void evaluateDay_rateAtCritical_reportsCritical() {
        when(emptyOrderRateMapper.selectDailyEmptyOrderRate(any(), any(), eq(10)))
                .thenReturn(List.of(row("D1", 20, 10)));

        service.evaluateDay(day);

        verify(opsExceptionService).report(eq("DEVICE_EMPTY_ORDER_RATE"), eq("CRITICAL"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("D1:2026-12-23"), eq("柜机空单率异常"), any());
    }

    @Test
    void evaluateDay_rateAtThreshold_noAlert() {
        // 恰 30% 不超阈值（严格大于才告警）
        when(emptyOrderRateMapper.selectDailyEmptyOrderRate(any(), any(), eq(10)))
                .thenReturn(List.of(row("D1", 20, 6)));

        EmptyOrderRateMonitorService.Result result = service.evaluateDay(day);

        assertEquals(0, result.alertedDevices());
        verify(opsExceptionService, never()).report(any(), any(), any(), any(), any(), any());
    }

    @Test
    void evaluateDay_belowMinSamples_noAlertEvenIfAllEmpty() {
        when(emptyOrderRateMapper.selectDailyEmptyOrderRate(any(), any(), eq(10)))
                .thenReturn(List.of(row("D1", 9, 9)));

        EmptyOrderRateMonitorService.Result result = service.evaluateDay(day);

        assertEquals(0, result.alertedDevices());
        verify(opsExceptionService, never()).report(any(), any(), any(), any(), any(), any());
    }

    @Test
    void evaluateDay_queryFails_returnsZeroWithoutThrowing() {
        when(emptyOrderRateMapper.selectDailyEmptyOrderRate(any(), any(), eq(10)))
                .thenThrow(new RuntimeException("db down"));

        EmptyOrderRateMonitorService.Result result = service.evaluateDay(day);

        assertEquals(0, result.evaluatedDevices());
        assertEquals(0, result.alertedDevices());
    }
}

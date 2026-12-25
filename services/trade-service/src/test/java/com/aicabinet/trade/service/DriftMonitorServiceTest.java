package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.DriftMonitorMapper;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V613 漂移监控：柜漂移率/409 信号、SKU 争议·退款率阈值 + 样本下限防误报。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DriftMonitorServiceTest {

    @Mock private DriftMonitorMapper driftMonitorMapper;
    @Mock private OpsExceptionService opsExceptionService;

    private DriftMonitorService service;
    private final LocalDate day = LocalDate.of(2026, 12, 23);

    @BeforeEach
    void setUp() {
        service = new DriftMonitorService(driftMonitorMapper, opsExceptionService);
        when(driftMonitorMapper.selectSkuDrift(any(), any(), eq(null), eq(1)))
                .thenReturn(List.of());
    }

    private static LinkedHashMap<String, Object> deviceRow(long total, long drift, long signals) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("device_id", "D1");
        row.put("total_orders", total);
        row.put("empty_orders", drift);
        row.put("dispute_orders", 0L);
        row.put("refunded_orders", 0L);
        row.put("drift_orders", drift);
        row.put("deduct_shortfall_signals", signals);
        row.put("inventory_mismatch_cards", 0L);
        return row;
    }

    private static LinkedHashMap<String, Object> skuRow(long orders, long dispute, long refund) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("device_id", "D1");
        row.put("sku_id", "SKU1");
        row.put("order_count", orders);
        row.put("quantity", orders);
        row.put("dispute_order_count", dispute);
        row.put("refund_order_count", refund);
        row.put("deduct_shortfall_signals", 0L);
        return row;
    }

    @Test
    void evaluateDay_deviceDriftAboveThreshold_alertsWithDeviceDayDedup() {
        when(driftMonitorMapper.selectDeviceDrift(any(), any(), eq(null)))
                .thenReturn(List.of(deviceRow(20, 8, 0)));
        when(driftMonitorMapper.selectSkuDrift(any(), any(), eq(null), eq(10)))
                .thenReturn(List.of());

        DriftMonitorService.Result result = service.evaluateDay(day);

        assertEquals(1, result.alerted());
        verify(opsExceptionService).report(eq("INVENTORY_DRIFT_DEVICE"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("D1:2026-12-23"), eq("柜机库存/识别漂移异常"), any());
    }

    @Test
    void evaluateDay_shortfallSignalsAlertEvenBelowMinSamples() {
        when(driftMonitorMapper.selectDeviceDrift(any(), any(), eq(null)))
                .thenReturn(List.of(deviceRow(2, 0, 3)));
        when(driftMonitorMapper.selectSkuDrift(any(), any(), eq(null), eq(10)))
                .thenReturn(List.of());

        assertEquals(1, service.evaluateDay(day).alerted());
    }

    @Test
    void evaluateDay_skuDisputeRateAboveThreshold_alerts() {
        when(driftMonitorMapper.selectDeviceDrift(any(), any(), eq(null)))
                .thenReturn(List.of());
        when(driftMonitorMapper.selectSkuDrift(any(), any(), eq(null), eq(10)))
                .thenReturn(List.of(skuRow(20, 5, 0)));

        assertEquals(1, service.evaluateDay(day).alerted());
        verify(opsExceptionService).report(eq("RECOGNITION_SKU_DRIFT"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("D1:SKU1:2026-12-23"), eq("SKU识别率漂移异常"), any());
    }

    @Test
    void evaluateDay_belowMinSamples_noSkuAlert() {
        when(driftMonitorMapper.selectDeviceDrift(any(), any(), eq(null)))
                .thenReturn(List.of());
        // mapper 已按 minSamples 过滤，此处再钉服务层兜底：9 单全争议也不告警
        when(driftMonitorMapper.selectSkuDrift(any(), any(), eq(null), eq(10)))
                .thenReturn(List.of(skuRow(9, 9, 9)));

        assertEquals(0, service.evaluateDay(day).alerted());
        verify(opsExceptionService, never()).report(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rateBps_zeroDenominator_null() {
        assertNull(DriftMonitorService.rateBps(1, 0));
        assertEquals(2500, DriftMonitorService.rateBps(1, 4));
    }
}

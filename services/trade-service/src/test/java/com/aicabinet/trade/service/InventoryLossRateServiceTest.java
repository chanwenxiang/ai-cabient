package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.aicabinet.common.dto.InventoryLossRateRowDto;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class InventoryLossRateServiceTest {

    @Test
    void lossRateBps_roundsAndNullWhenNoOutbound() {
        assertEquals(250, InventoryLossRateService.lossRateBps(250, 10_000));
        assertEquals(333, InventoryLossRateService.lossRateBps(1, 30));
        assertNull(InventoryLossRateService.lossRateBps(100, 0));
        assertEquals(0, InventoryLossRateService.lossRateBps(0, 10_000));
    }

    @Test
    void mergeDeviceRows_unionsWriteOffAndOutboundDevices() {
        List<InventoryLossRateRowDto> rows = InventoryLossRateService.mergeDeviceRows(
                "2026-12",
                List.of(Map.of("device_id", "DEV-1", "write_off_count", 2L,
                        "write_off_qty", 3L, "write_off_cost_cents", 500L,
                        "missing_cost_count", 1L)),
                List.of(
                        Map.of("device_id", "DEV-1", "outbound_qty", 100L,
                                "outbound_cost_cents", 10_000L, "outbound_line_count", 40L,
                                "costed_line_count", 38L),
                        Map.of("device_id", "DEV-2", "outbound_qty", 10L,
                                "outbound_cost_cents", 2_000L, "outbound_line_count", 5L,
                                "costed_line_count", 5L)),
                Map.of("DEV-1", "一号柜"));
        assertEquals(2, rows.size());
        InventoryLossRateRowDto dev1 = rows.get(0);
        assertEquals("DEV-1", dev1.deviceId());
        assertEquals("一号柜", dev1.deviceName());
        assertEquals(500, dev1.lossRateBps());
        assertEquals(1, dev1.missingCostCount());
        assertEquals("DEVICE", dev1.outboundBasis());
        // 无报损的柜也出行，率=0 是真实基线而非缺失
        assertEquals("DEV-2", rows.get(1).deviceId());
        assertEquals(0, rows.get(1).lossRateBps());
    }

    @Test
    void mergeOperatorRows_usesMonthTotalDenominator() {
        List<InventoryLossRateRowDto> rows = InventoryLossRateService.mergeOperatorRows(
                "2026-12",
                List.of(Map.of("operator_id", 7L, "write_off_count", 1L,
                        "write_off_qty", 2L, "write_off_cost_cents", 300L,
                        "missing_cost_count", 0L)),
                Map.of("outbound_qty", 100L, "outbound_cost_cents", 30_000L,
                        "outbound_line_count", 50L, "costed_line_count", 50L));
        assertEquals(1, rows.size());
        assertEquals(7L, rows.get(0).operatorId());
        assertEquals(100, rows.get(0).lossRateBps());
        assertEquals("MONTH_TOTAL", rows.get(0).outboundBasis());
    }

    @Test
    void monthlyLossRate_emptyDeviceScopeReturnsEmptyWithoutQuery() {
        var lossMapper = org.mockito.Mockito.mock(
                com.aicabinet.trade.mapper.InventoryLossRateMapper.class);
        var deviceMapper = org.mockito.Mockito.mock(
                com.aicabinet.trade.mapper.DeviceInfoMapper.class);
        var scope = org.mockito.Mockito.mock(MerchantScopeService.class);
        org.mockito.Mockito.when(scope.pushdownDeviceIds(7L, null))
                .thenReturn(java.util.Set.of());
        var service = new InventoryLossRateService(lossMapper, deviceMapper, scope);

        assertEquals(List.of(), service.monthlyLossRate(7L, "2026-12", "DEVICE"));
        org.mockito.Mockito.verifyNoInteractions(lossMapper);
    }

    @Test
    void parseMonth_rejectsBadFormat() {
        assertEquals("2026-12", InventoryLossRateService.parseMonth("2026-12").toString());
        assertThrows(ResponseStatusException.class,
                () -> InventoryLossRateService.parseMonth("2026/12"));
    }
}

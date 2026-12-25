package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CabinetMonthlyPnlDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.RevenueSplitStatuses;
import com.aicabinet.trade.mapper.CabinetMonthlyPnlMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import java.time.Instant;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CabinetMonthlyPnlServiceTest {

    private final CabinetMonthlyPnlMapper mapper = mock(CabinetMonthlyPnlMapper.class);
    private final DeviceInfoMapper deviceMapper = mock(DeviceInfoMapper.class);
    private final MerchantScopeService scope = mock(MerchantScopeService.class);
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final OpsExceptionService exceptions = mock(OpsExceptionService.class);
    private final CabinetMonthlyPnlService service =
            new CabinetMonthlyPnlService(mapper, deviceMapper, scope, config, exceptions);

    private static DeviceInfo device(String id) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(id);
        d.setDeviceName(id + "-name");
        d.setMerchantId("M-1");
        return d;
    }

    private static LinkedHashMap<String, Object> row(Object... kv) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }

    private void stubEmptyAggs() {
        when(mapper.selectOrderAgg(any(), any(), any(), any())).thenReturn(List.of());
        when(mapper.selectLineAgg(any(), any(), any(), any())).thenReturn(List.of());
        when(mapper.selectSplitAgg(any(), any(), any(), any())).thenReturn(List.of());
        when(mapper.selectRentAgg(any(), anyString())).thenReturn(List.of());
        when(mapper.selectDataFeeAgg(any(), anyString())).thenReturn(List.of());
        when(mapper.selectWriteOffAgg(any(), any(), any())).thenReturn(List.of());
        when(mapper.selectMileageAgg(any(), any(), any())).thenReturn(List.of());
    }

    /**
     * 公式：(净额 100000 − COGS 60000) − 分账 10000 − 租金 5000 − 货损 1000 = 24000。
     * 里程单价未配只报米数不折钱；数据费 3000 是向商户收取项，只备查不扣减；
     * 成本覆盖率 80/100 件 = 8000bps 必须暴露并进 missingItems。
     */
    @Test
    void list_appliesFormulaCoverageAndMissingItems() {
        stubEmptyAggs();
        when(scope.allowedDevices(7L)).thenReturn(List.of(device("CAB-1")));
        when(mapper.selectOrderAgg(any(), any(), any(), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 50L, "c2", 100_000L)));
        when(mapper.selectLineAgg(any(), any(), any(), eq(CommissionBaseCalc.COUNTABLE_STATUSES)))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 100L, "c2", 80L, "c3", 60_000L)));
        // 分账状态集必须同源 RevenueSplitStatuses.EARNED，本地另写清单会在此 eq 处露馅
        when(mapper.selectSplitAgg(any(), any(), any(), eq(RevenueSplitStatuses.EARNED)))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 10_000L)));
        when(mapper.selectRentAgg(any(), anyString()))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 5_000L, "c2", 1L)));
        when(mapper.selectDataFeeAgg(any(), anyString()))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 3_000L, "c2", 1L)));
        when(mapper.selectWriteOffAgg(any(), any(), any()))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 1_000L, "c2", 2L, "c3", 1L)));
        when(mapper.selectMileageAgg(any(), any(), any()))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 4L, "c2", 1L, "c3", 12_000L)));
        when(config.getInt(CabinetMonthlyPnlService.MILEAGE_CENTS_PER_KM_KEY, 0)).thenReturn(0);

        CabinetMonthlyPnlDto dto = service.list(7L, "2026-11", 1, 50).items().get(0);

        assertEquals("2026-11", dto.month());
        assertEquals("Asia/Shanghai", dto.timezone());
        assertEquals(40_000L, dto.grossProfitCents());
        assertEquals(8000, dto.costCoverageBps());
        assertEquals(12_000L, dto.mileageMeters());
        assertNull(dto.mileageCentsPerKm());
        assertNull(dto.mileageCostCents());
        assertEquals(3_000L, dto.dataFeeBilledCents());
        assertEquals(24_000L, dto.pnlCents());
        assertTrue(dto.missingItems().contains("COST_COVERAGE_INCOMPLETE"));
        assertTrue(dto.missingItems().contains("MILEAGE_UNIT_PRICE_NOT_CONFIGURED"));
        assertTrue(dto.missingItems().contains("MILEAGE_UNKNOWN_TASKS"));
        assertTrue(dto.missingItems().contains("WRITE_OFF_COST_MISSING"));
        assertTrue(dto.missingItems().contains("SIM_CARRIER_COST_NO_SOURCE"));
    }

    /** 里程单价已配（150 分/km）时折钱扣减：10000 米 → 1500 分。 */
    @Test
    void list_subtractsMileageCostWhenUnitPriceConfigured() {
        stubEmptyAggs();
        when(scope.allowedDevices(7L)).thenReturn(List.of(device("CAB-1")));
        when(mapper.selectOrderAgg(any(), any(), any(), any()))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 1L, "c2", 10_000L)));
        when(mapper.selectMileageAgg(any(), any(), any()))
                .thenReturn(List.of(row("c0", "CAB-1", "c1", 2L, "c2", 0L, "c3", 10_000L)));
        when(config.getInt(CabinetMonthlyPnlService.MILEAGE_CENTS_PER_KM_KEY, 0)).thenReturn(150);

        CabinetMonthlyPnlDto dto = service.list(7L, "2026-11", 1, 50).items().get(0);

        assertEquals(150, dto.mileageCentsPerKm());
        assertEquals(1_500L, dto.mileageCostCents());
        assertEquals(8_500L, dto.pnlCents());
    }

    /** 月窗按 Asia/Shanghai：2026-11 的 start 应为 2026-10-31T16:00:00Z。 */
    @Test
    void list_monthWindowUsesShanghaiTimezone() {
        stubEmptyAggs();
        when(scope.allowedDevices(7L)).thenReturn(List.of(device("CAB-1")));

        service.list(7L, "2026-11", 1, 50);

        ArgumentCaptor<Instant> starts = ArgumentCaptor.forClass(Instant.class);
        verify(mapper, org.mockito.Mockito.atLeastOnce())
                .selectOrderAgg(any(), starts.capture(), any(), any());
        assertTrue(starts.getAllValues().contains(Instant.parse("2026-10-31T16:00:00Z")));
    }

    @Test
    void consecutiveNegativeMonths_stopsAtNonNegative() {
        assertEquals(3, CabinetMonthlyPnlService.consecutiveNegativeMonths(List.of(-1L, -2L, -3L)));
        assertEquals(2, CabinetMonthlyPnlService.consecutiveNegativeMonths(List.of(-1L, -2L, 0L)));
        assertEquals(1, CabinetMonthlyPnlService.consecutiveNegativeMonths(List.of(-1L, 5L, -3L)));
        assertEquals(0, CabinetMonthlyPnlService.consecutiveNegativeMonths(List.of(0L, -2L, -3L)));
        assertEquals(0, CabinetMonthlyPnlService.consecutiveNegativeMonths(List.of(100L, -2L, -3L)));
    }

    /**
     * 连续 3 月为负开异常卡（dedupScope=deviceId 同柜去重）；已恢复且有未关卡的柜自动关卡；
     * 已恢复且无卡的柜不调用 resolveSystem（不刷审计）。
     */
    @Test
    void evaluateAlerts_opensForStreakAndResolvesOnRecovery() {
        stubEmptyAggs();
        when(deviceMapper.findAllOrderByDeviceIdAsc())
                .thenReturn(List.of(device("CAB-NEG"), device("CAB-OK")));
        // 两柜每月租金 1000；CAB-OK 每月净额 5000 为正，CAB-NEG 无销售每月 -1000
        when(mapper.selectRentAgg(any(), anyString())).thenReturn(List.of(
                row("c0", "CAB-NEG", "c1", 1_000L, "c2", 1L),
                row("c0", "CAB-OK", "c1", 1_000L, "c2", 1L)));
        when(mapper.selectOrderAgg(any(), any(), any(), any()))
                .thenReturn(List.of(row("c0", "CAB-OK", "c1", 10L, "c2", 5_000L)));
        when(exceptions.hasOpen(CabinetMonthlyPnlService.EXCEPTION_TYPE, "CAB-OK")).thenReturn(true);

        var result = service.evaluateNegativeStreakAlerts(YearMonth.of(2026, 11));

        assertEquals(2, result.devicesChecked());
        assertEquals(1, result.alertsOpen());
        assertEquals(1, result.alertsResolved());
        verify(exceptions).report(eq(CabinetMonthlyPnlService.EXCEPTION_TYPE), eq("MEDIUM"),
                any(), eq("CAB-NEG"), anyString(), anyString());
        verify(exceptions, never()).report(anyString(), anyString(), any(), eq("CAB-OK"),
                anyString(), anyString());
        verify(exceptions).resolveSystem(eq(CabinetMonthlyPnlService.EXCEPTION_TYPE),
                eq("CAB-OK"), anyString());
    }

    @Test
    void list_rejectsFutureAndMalformedMonth() {
        assertThrows(ResponseStatusException.class, () -> service.list(7L, "2999-01", 1, 50));
        assertThrows(ResponseStatusException.class, () -> service.list(7L, "2026-13", 1, 50));
        assertThrows(ResponseStatusException.class, () -> service.list(7L, "Nov", 1, 50));
    }

    @Test
    void list_emptyScopeReturnsEmptyWithoutAggregating() {
        when(scope.allowedDevices(8L)).thenReturn(List.of());

        var page = service.list(8L, "2026-11", 1, 50);

        assertEquals(0, page.total());
        verify(mapper, never()).selectOrderAgg(any(), any(), any(), any());
    }
}

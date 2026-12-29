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
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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

    /** 7-6 SQL 行：分项 + 公式结果 pnl_cents + 窗口 total_rows，金额整数分。 */
    private static LinkedHashMap<String, Object> pnlRow(String deviceId, long pnlCents,
                                                        long totalRows) {
        var row = new LinkedHashMap<String, Object>();
        row.put("device_id", deviceId);
        row.put("device_name", deviceId + "-name");
        row.put("merchant_id", "M-1");
        row.put("order_count", 0L);
        row.put("net_revenue_cents", 0L);
        row.put("cogs_cents", 0L);
        row.put("sold_qty", 0L);
        row.put("cost_known_qty", 0L);
        row.put("merchant_split_cents", 0L);
        row.put("site_rent_cents", 0L);
        row.put("rent_bill_count", 1L);
        row.put("write_off_cost_cents", 0L);
        row.put("write_off_qty", 0L);
        row.put("write_off_cost_missing_count", 0L);
        row.put("replenishment_task_count", 0L);
        row.put("mileage_meters", 0L);
        row.put("mileage_unknown_task_count", 0L);
        row.put("mileage_cost_cents", null);
        row.put("data_fee_billed_cents", 0L);
        row.put("data_fee_bill_count", 0L);
        row.put("pnl_cents", pnlCents);
        row.put("total_rows", totalRows);
        return row;
    }

    private static LinkedHashMap<String, Object> centsRow(String deviceId, long pnlCents) {
        var row = new LinkedHashMap<String, Object>();
        row.put("c0", deviceId);
        row.put("c1", pnlCents);
        return row;
    }

    private void stubPnlRows(List<LinkedHashMap<String, Object>> rows) {
        when(mapper.selectPnlRows(any(), any(), any(), anyString(), any(), any(),
                any(), anyBoolean(), any(), anyLong())).thenReturn(rows);
    }

    /**
     * 公式在 SQL：(净额 100000 − COGS 60000) − 分账 10000 − 租金 5000 − 货损 1000 = 24000。
     * 里程单价未配只报米数不折钱；数据费 3000 是向商户收取项，只备查不扣减；
     * 成本覆盖率 80/100 件 = 8000bps 必须暴露并进 missingItems。
     * 状态集必须同源下推（eq 精确比对，本地另写清单会在此露馅）。
     */
    @Test
    void list_appliesFormulaCoverageAndMissingItems() {
        when(scope.allowedDeviceIds(7L)).thenReturn(Set.of("CAB-1"));
        var row = pnlRow("CAB-1", 24_000L, 1L);
        row.put("order_count", 50L);
        row.put("net_revenue_cents", 100_000L);
        row.put("cogs_cents", 60_000L);
        row.put("sold_qty", 100L);
        row.put("cost_known_qty", 80L);
        row.put("merchant_split_cents", 10_000L);
        row.put("site_rent_cents", 5_000L);
        row.put("data_fee_billed_cents", 3_000L);
        row.put("data_fee_bill_count", 1L);
        row.put("write_off_cost_cents", 1_000L);
        row.put("write_off_qty", 2L);
        row.put("write_off_cost_missing_count", 1L);
        row.put("replenishment_task_count", 4L);
        row.put("mileage_meters", 12_000L);
        row.put("mileage_unknown_task_count", 1L);
        when(mapper.selectPnlRows(eq(Set.of("CAB-1")), any(), any(), eq("2026-11"),
                eq(CommissionBaseCalc.COUNTABLE_STATUSES), eq(RevenueSplitStatuses.EARNED),
                isNull(), eq(true), eq(50), eq(0L))).thenReturn(List.of(row));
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

    /** 里程单价已配（150 分/km）时下推 SQL 折钱：10000 米 → 1500 分，pnl 已扣减。 */
    @Test
    void list_subtractsMileageCostWhenUnitPriceConfigured() {
        when(scope.allowedDeviceIds(7L)).thenReturn(Set.of("CAB-1"));
        var row = pnlRow("CAB-1", 8_500L, 1L);
        row.put("order_count", 1L);
        row.put("net_revenue_cents", 10_000L);
        row.put("replenishment_task_count", 2L);
        row.put("mileage_meters", 10_000L);
        row.put("mileage_cost_cents", 1_500L);
        when(mapper.selectPnlRows(any(), any(), any(), anyString(), any(), any(),
                eq(150), anyBoolean(), any(), anyLong())).thenReturn(List.of(row));
        when(config.getInt(CabinetMonthlyPnlService.MILEAGE_CENTS_PER_KM_KEY, 0)).thenReturn(150);

        CabinetMonthlyPnlDto dto = service.list(7L, "2026-11", 1, 50).items().get(0);

        assertEquals(150, dto.mileageCentsPerKm());
        assertEquals(1_500L, dto.mileageCostCents());
        assertEquals(8_500L, dto.pnlCents());
    }

    /** 月窗按 Asia/Shanghai：2026-11 的 start 应为 2026-10-31T16:00:00Z。 */
    @Test
    void list_monthWindowUsesShanghaiTimezone() {
        when(scope.allowedDeviceIds(7L)).thenReturn(Set.of("CAB-1"));
        stubPnlRows(List.of(pnlRow("CAB-1", 0L, 1L)));

        service.list(7L, "2026-11", 1, 50);

        ArgumentCaptor<Instant> starts = ArgumentCaptor.forClass(Instant.class);
        verify(mapper).selectPnlRows(any(), starts.capture(), any(), anyString(),
                any(), any(), any(), anyBoolean(), any(), anyLong());
        assertEquals(Instant.parse("2026-10-31T16:00:00Z"), starts.getValue());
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
     * 历史月只回溯当月为负的子集（CAB-NEG），CAB-OK 不进回溯查询。
     */
    @Test
    void evaluateAlerts_opensForStreakAndResolvesOnRecovery() {
        stubPnlRows(List.of(pnlRow("CAB-NEG", -1_000L, 2L), pnlRow("CAB-OK", 4_000L, 2L)));
        when(mapper.selectPnlCents(eq(List.of("CAB-NEG")), any(), any(), anyString(),
                any(), any(), any(), eq(false)))
                .thenReturn(List.of(centsRow("CAB-NEG", -1_000L)));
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
        // 全平台预警 deviceIds=null 下推，不物化全量柜机清单
        verify(mapper).selectPnlRows(isNull(), any(), any(), eq("2026-11"),
                any(), any(), any(), eq(true), isNull(), eq(0L));
    }

    @Test
    void list_rejectsFutureAndMalformedMonth() {
        assertThrows(ResponseStatusException.class, () -> service.list(7L, "2999-01", 1, 50));
        assertThrows(ResponseStatusException.class, () -> service.list(7L, "2026-13", 1, 50));
        assertThrows(ResponseStatusException.class, () -> service.list(7L, "Nov", 1, 50));
    }

    /** 当月 P&L 非负时连续负月为 0，不回溯前两月。 */
    @Test
    void list_nonNegativeCurrentMonth_skipsHistoryAggregation() {
        when(scope.allowedDeviceIds(7L)).thenReturn(Set.of("CAB-1"));
        stubPnlRows(List.of(pnlRow("CAB-1", 10_000L, 1L)));

        CabinetMonthlyPnlDto dto = service.list(7L, "2026-11", 1, 50).items().get(0);

        assertEquals(0, dto.consecutiveNegativeMonths());
        verify(mapper, never()).selectPnlCents(any(), any(), any(), anyString(),
                any(), any(), any(), anyBoolean());
    }

    /** 7-6 真分页：LIMIT/OFFSET 下推、total 取窗口总数、连续负月只回溯本页负柜。 */
    @Test
    void list_paginatesInSqlAndStreakOnlyPageNegatives() {
        when(scope.allowedDeviceIds(7L)).thenReturn(null);
        stubPnlRows(List.of(pnlRow("CAB-3", -500L, 5L), pnlRow("CAB-4", 100L, 5L)));
        // 7-6：连续负月按「当月→前一月→前二月」逐月收窄回溯；前一月负(-100)、前二月非负(空)
        when(mapper.selectPnlCents(eq(List.of("CAB-3")), any(), any(), anyString(),
                any(), any(), any(), eq(false)))
                .thenReturn(List.of(centsRow("CAB-3", -100L)))
                .thenReturn(List.of());

        var page = service.list(7L, "2026-11", 2, 2);

        assertEquals(5, page.total());
        assertEquals(2, page.items().size());
        assertEquals(2, page.items().get(0).consecutiveNegativeMonths());
        verify(mapper).selectPnlRows(isNull(), any(), any(), eq("2026-11"),
                any(), any(), any(), eq(true), eq(2), eq(2L));
    }

    /** 空页（offset 越界）total 走 selectPnlCount 补，不假 0。 */
    @Test
    void list_emptyPageTotalFromCountQuery() {
        when(scope.allowedDeviceIds(7L)).thenReturn(Set.of("CAB-1"));
        stubPnlRows(List.of());
        when(mapper.selectPnlCount(Set.of("CAB-1"))).thenReturn(1L);

        var page = service.list(7L, "2026-11", 3, 50);

        assertEquals(0, page.items().size());
        assertEquals(1, page.total());
    }

    @Test
    void list_emptyScopeReturnsEmptyWithoutAggregating() {
        when(scope.allowedDeviceIds(8L)).thenReturn(Set.of());

        var page = service.list(8L, "2026-11", 1, 50);

        assertEquals(0, page.total());
        verify(mapper, never()).selectPnlRows(any(), any(), any(), anyString(),
                any(), any(), any(), anyBoolean(), any(), anyLong());
    }

    /** 单柜：范围校验后同公式查询取一行，柜不存在 404。 */
    @Test
    void single_returnsRowAnd404WhenMissing() {
        when(deviceMapper.findByDeviceIdIn(List.of("CAB-1"))).thenReturn(List.of(device("CAB-1")));
        stubPnlRows(List.of(pnlRow("CAB-1", -100L, 1L)));
        when(mapper.selectPnlCents(any(), any(), any(), anyString(),
                any(), any(), any(), eq(false))).thenReturn(List.of());

        CabinetMonthlyPnlDto dto = service.single(7L, "CAB-1", "2026-11");
        assertEquals(-100L, dto.pnlCents());
        assertEquals(1, dto.consecutiveNegativeMonths());
        verify(scope).requireDeviceAccess(7L, "CAB-1");

        when(deviceMapper.findByDeviceIdIn(List.of("CAB-X"))).thenReturn(List.of());
        assertThrows(ResponseStatusException.class,
                () -> service.single(7L, "CAB-X", "2026-11"));
    }
}

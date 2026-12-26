package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 财务毛利报表（净额对账口径，P1-24/MA-658）。
 *
 * <p>summary 与 daily：仅计 {@code CommissionBaseCalc.COUNTABLE_STATUSES}，营收=实付/应收−退款；
 * topSkus 同口径（MA-658 起全额退款单不再进入榜单，不再计成本产生负毛利）。
 * 设备经营报表的今日/累计营收与近 N 日趋势为毛额口径（不减退款），两者差异是设计。
 * 批次3 起随包下发 {@code basis}/{@code asOf}，与销售报表/导出对账时先看口径标识。</p>
 */
public record FinanceReportDto(
        FinanceStatsDto summary,
        List<FinanceDailyDto> daily,
        List<FinanceSkuDto> topSkus,
        String basis,
        Instant asOf
) {
    public FinanceReportDto(FinanceStatsDto summary, List<FinanceDailyDto> daily,
                            List<FinanceSkuDto> topSkus) {
        this(summary, daily, topSkus,
                ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND, Instant.now());
    }
}

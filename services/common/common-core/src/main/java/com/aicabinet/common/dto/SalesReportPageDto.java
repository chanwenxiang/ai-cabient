package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 销售报表分页结果（含筛选条件下合计）。
 *
 * <p>批次3：随包下发 {@code basis}（净额对账：冻结毛额 paid&gt;0 优先回落成交额、减退款、
 * 毛利=净营收−可计成本）与 {@code asOf} 数据时点；运营销售汇总导出为实付口径
 * （{@link ReportBasis#PAID_ONLY_MINUS_REFUND}），两数差额先按口径解释，勿当数据错误。</p>
 */
public record SalesReportPageDto(
        List<SalesReportRowDto> items,
        int page,
        int size,
        long total,
        SalesReportSummaryDto summary,
        String basis,
        Instant asOf
) {
    public SalesReportPageDto(List<SalesReportRowDto> items, int page, int size, long total,
                              SalesReportSummaryDto summary) {
        this(items, page, size, total, summary,
                ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND, Instant.now());
    }
}

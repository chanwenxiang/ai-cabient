package com.aicabinet.common.dto;

/**
 * 销售报表筛选条件下的合计（全量，非本页）。
 *
 * <p>口径同 {@link SalesReportRowDto}（MA-658）：净营收=营收−退款；毛利=各行毛利之和=净营收−可计成本。</p>
 */
public record SalesReportSummaryDto(
        long rowCount,
        long orderCount,
        long qty,
        long revenueCents,
        long refundedCents,
        long refundOrderCount,
        long netRevenueCents,
        long cogsCents,
        long marginCents
) {
    public static SalesReportSummaryDto from(java.util.List<SalesReportRowDto> rows) {
        if (rows == null || rows.isEmpty()) {
            return new SalesReportSummaryDto(0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        long orderCount = 0;
        long qty = 0;
        long revenue = 0;
        long refunded = 0;
        long refundOrders = 0;
        long cogs = 0;
        long margin = 0;
        for (SalesReportRowDto r : rows) {
            orderCount += r.orderCount();
            qty += r.qty();
            revenue += r.revenueCents();
            refunded += r.refundedCents();
            refundOrders += r.refundOrderCount();
            cogs += r.cogsCents();
            margin += r.marginCents();
        }
        return new SalesReportSummaryDto(
                rows.size(),
                orderCount,
                qty,
                revenue,
                refunded,
                refundOrders,
                // 不钳 0：与行净额/CSV/前端推导同口径，退款>营收时合计净额为负且毛利=净额−成本可勾稽
                revenue - refunded,
                cogs,
                margin
        );
    }

    /**
     * 用去重后的订单数/退款单数覆盖行求和值。
     *
     * <p>商品/毛利/品类维一行一个 SKU/品类，多商品订单在多行各计一次，行求和会把
     * 一张多件单算成多张单，KPI「订单数」与订单列表对不上。调用方须传同筛选条件下的
     * COUNT(DISTINCT order_id)（见 CabinetOrderLineMapper.selectSalesReportOrderCounts）。</p>
     */
    public SalesReportSummaryDto withOrderCounts(long distinctOrderCount, long distinctRefundOrderCount) {
        return new SalesReportSummaryDto(rowCount, distinctOrderCount, qty, revenueCents,
                refundedCents, distinctRefundOrderCount, netRevenueCents, cogsCents, marginCents);
    }
}

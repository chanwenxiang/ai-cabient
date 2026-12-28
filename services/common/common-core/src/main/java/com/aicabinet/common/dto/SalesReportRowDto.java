package com.aicabinet.common.dto;

/**
 * 销售报表一行（商品 / 货柜 / 商户 / 毛利 / 支付渠道维共用）。
 *
 * <p>MA-658（2026-12-17，对照 CB-057）口径：营收=订单实付/应收（优惠后，paid&gt;0 优先回落 total），
 * 退款=订单实际退款（商品维按行金额占比分摊），净营收=营收−退款；成本只计可计状态
 * （PAID/COMPLETED/PARTIAL_REFUNDED），毛利=净营收−成本（全额退款单不再计成本产生负毛利）。
 * 与财务毛利页净额对账口径同源；设备经营报表的今日/累计营收为毛额趋势口径，差异是设计。</p>
 *
 * @param dimKey           维度编码（SKU / 设备 ID / 商户 ID / 支付渠道码）
 * @param dimLabel         维度名称
 * @param orderCount       订单数
 * @param qty              销量（件数）
 * @param revenueCents     营收（分，订单实付/应收，商品维按行金额占比分摊）
 * @param cogsCents        成本（分，仅可计状态）
 * @param marginCents      毛利（分）= 净营收 − 成本
 * @param refundedCents    退款金额（分，实际退款；商品维按行金额占比分摊）
 * @param refundOrderCount 发生过退款的订单数
 */
public record SalesReportRowDto(
        String dimKey,
        String dimLabel,
        long orderCount,
        long qty,
        long revenueCents,
        long cogsCents,
        long marginCents,
        long refundedCents,
        long refundOrderCount
) {
    /**
     * 净营收（分）= 营收 - 退款（不钳 0）。
     *
     * <p>退款大于营收（跨期/数据异常）时净额为负必须如实呈现：钳 0 会让行净额、
     * 合计净额、CSV 净额与前端推导净额（report-metrics 同样不钳 0）四处对不上，
     * 且毛利 = 净营收 − 成本的勾稽关系被破坏。单笔订单的净额下限已在 SQL 侧
     * （sumNetRevenue / financeSkuBreakdown 的 GREATEST(...,0)）处理，聚合层不再钳。</p>
     */
    public long netRevenueCents() {
        return revenueCents - Math.max(0L, refundedCents);
    }
}

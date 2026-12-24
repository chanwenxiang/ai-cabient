package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 库存/识别漂移只读报表（V611）。金额字段均为分（Cents）；率均为万分比 bps，
 * 分母为 0 时为 null（不伪造 0%）。
 *
 * <p>口径：device 行以窗口内 cabinet_order 为分母，driftOrders = 空单（0 元无行）
 * 或有关联争议工单或已退款（refunded_cents&gt;0）的订单数；deductShortfallSignals
 * 为识别扣减库存不足 409 落的 inventory_drift_signal 计数（V611 起才有信号，
 * 历史 409 无落库不可追溯）；inventoryMismatchCards 为同期 INVENTORY_MISMATCH
 * 异常卡数。sku 行以含该 SKU 的订单数为分母，争议/退款为订单级归因到行内 SKU
 * （一单多 SKU 时各 SKU 均计数，属识别漂移定位口径而非财务分摊）。</p>
 */
public record DriftMonitorReportDto(
        int windowDays,
        Instant fromInclusive,
        Instant toExclusive,
        List<DeviceRow> devices,
        List<SkuRow> skus) {

    public record DeviceRow(
            String deviceId,
            long totalOrders,
            long emptyOrders,
            long disputeOrders,
            long refundedOrders,
            long deductShortfallSignals,
            long inventoryMismatchCards,
            long driftOrders,
            Integer driftRateBps,
            Integer emptyRateBps,
            Integer disputeRateBps,
            Integer refundRateBps) {}

    public record SkuRow(
            String deviceId,
            String skuId,
            long orderCount,
            long quantity,
            long disputeOrderCount,
            long refundOrderCount,
            long deductShortfallSignals,
            Integer disputeRateBps,
            Integer refundRateBps) {}
}

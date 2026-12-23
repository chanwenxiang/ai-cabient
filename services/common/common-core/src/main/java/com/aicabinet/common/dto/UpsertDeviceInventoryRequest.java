package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * 运营补货柜机库存保存请求（2026-12-23 边界防呆）：
 * quantity 为可空 Integer，不传表示只更新容量/阈值，不触发调库（区别于显式传 0 的清零/报损）。
 * 其余字段与 {@link DeviceInventoryDto} 写面保持兼容。
 */
@Schema(description = "运营补货柜机库存保存请求；quantity 不传=只更新容量/阈值，不触发调库")
public record UpsertDeviceInventoryRequest(
        @Schema(description = "设备ID") String deviceId,
        @Schema(description = "SKU ID") String skuId,
        @Schema(description = "目标库存数量；不传=不调库，仅更新容量/阈值") Integer quantity,
        @Schema(description = "容量") int capacity,
        @Schema(description = "低库存阈值") int lowThreshold,
        @Schema(description = "更新时间") Instant updatedAt,
        @Schema(description = "汇总库存乐观锁版本") long inventoryVersion,
        @Schema(description = "上次配送后库存快照") Integer lastRestockQty,
        @Schema(description = "商品名（忽略）") String skuName,
        @Schema(description = "商品图（忽略）") String imageUrl,
        @Schema(description = "计价单位（忽略）") String unit,
        @Schema(description = "待审批标记（忽略）") Boolean pendingApproval,
        @Schema(description = "待审批单号（忽略）") String pendingApprovalDocNo
) {

    /** 兼容 JiangyiShelfWriter 等只写基础字段的调用方。 */
    public UpsertDeviceInventoryRequest(String deviceId, String skuId, int quantity, int capacity,
                                        int lowThreshold, Instant updatedAt, long inventoryVersion) {
        this(deviceId, skuId, quantity, capacity, lowThreshold, updatedAt, inventoryVersion,
                null, null, null, null, null, null);
    }

    /** 转为账本写侧原语入参；quantity 由调用方按语义决定（未传时传当前值，避免把 null 当 0）。 */
    public DeviceInventoryDto toDeviceInventoryDto(int effectiveQuantity) {
        return new DeviceInventoryDto(deviceId, skuId, effectiveQuantity, capacity, lowThreshold,
                updatedAt, inventoryVersion, lastRestockQty, skuName, imageUrl, unit,
                pendingApproval, pendingApprovalDocNo);
    }
}

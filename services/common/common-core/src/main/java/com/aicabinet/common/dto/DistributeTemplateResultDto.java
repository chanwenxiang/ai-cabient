package com.aicabinet.common.dto;

import java.util.List;

/**
 * 模板铺货结果（逐柜）。口径：缺库存行时新建 quantity=0 / capacity=生效容量 / low_threshold=2；
 * 已有行只同步 capacity（不动 quantity）；仅在解析出覆盖价/条目价时写 device_sku_price（否则按目录原价）；
 * 重复铺货幂等（createdRows/updatedCapacityRows/priceUpserts 均为 0）。
 */
public record DistributeTemplateResultDto(
        Long templateId,
        int deviceCount,
        int itemCount,
        int createdInventoryRows,
        int updatedCapacityRows,
        int priceUpserts,
        List<DeviceResult> results
) {
    public record DeviceResult(
            String deviceId,
            String deviceName,
            boolean ok,
            String message,
            int createdRows,
            int updatedRows,
            int priceRows
    ) {}
}

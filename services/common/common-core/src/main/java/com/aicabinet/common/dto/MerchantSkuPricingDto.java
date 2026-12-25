package com.aicabinet.common.dto;

import java.time.Instant;

public record MerchantSkuPricingDto(
        String deviceId,
        String deviceName,
        String skuId,
        String skuName,
        int basePriceCents,
        Integer overridePriceCents,
        int effectivePriceCents,
        Integer minPriceCents,
        Integer maxPriceCents,
        int inventoryQty,
        Instant priceUpdatedAt,
        String imageUrl,
        String barcode,
        /** 柜机改价乐观锁版本；无覆盖价时为 0。 */
        long priceVersion,
        /**
         * 第六轮路B定价洞察：每支成本（分），= SkuCatalog.unitCostPerPieceCents()
         * （purchaseCostCents 是每件价，已按 packQty 折支）；未录成本为 null，前端显示「成本未录」不得按 0 算毛利。
         */
        Integer unitCostCents
) {
    /** 兼容构造（不带成本）：存量调用方/测试保持可编译，成本为 null。 */
    public MerchantSkuPricingDto(
            String deviceId, String deviceName, String skuId, String skuName,
            int basePriceCents, Integer overridePriceCents, int effectivePriceCents,
            Integer minPriceCents, Integer maxPriceCents, int inventoryQty,
            Instant priceUpdatedAt, String imageUrl, String barcode, long priceVersion) {
        this(deviceId, deviceName, skuId, skuName, basePriceCents, overridePriceCents,
                effectivePriceCents, minPriceCents, maxPriceCents, inventoryQty,
                priceUpdatedAt, imageUrl, barcode, priceVersion, null);
    }
}

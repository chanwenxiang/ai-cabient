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
        Integer unitCostCents,
        /** 商户端下架标记（V677）：true=已下架（不在售，仍留在定价页供改价/上架）；false=在售。 */
        boolean offShelf,
        /** 下架范围（V677）：CABINET=单柜下架 / STORE=全店下架；未下架为 null。 */
        String offShelfScope
) {
    /** 兼容构造（不带成本与下架标记）：存量调用方/测试保持可编译。 */
    public MerchantSkuPricingDto(
            String deviceId, String deviceName, String skuId, String skuName,
            int basePriceCents, Integer overridePriceCents, int effectivePriceCents,
            Integer minPriceCents, Integer maxPriceCents, int inventoryQty,
            Instant priceUpdatedAt, String imageUrl, String barcode, long priceVersion) {
        this(deviceId, deviceName, skuId, skuName, basePriceCents, overridePriceCents,
                effectivePriceCents, minPriceCents, maxPriceCents, inventoryQty,
                priceUpdatedAt, imageUrl, barcode, priceVersion, null, false, null);
    }

    /** 兼容构造（带成本、无下架标记）：V677 之前的调用方/测试保持可编译。 */
    public MerchantSkuPricingDto(
            String deviceId, String deviceName, String skuId, String skuName,
            int basePriceCents, Integer overridePriceCents, int effectivePriceCents,
            Integer minPriceCents, Integer maxPriceCents, int inventoryQty,
            Instant priceUpdatedAt, String imageUrl, String barcode, long priceVersion,
            Integer unitCostCents) {
        this(deviceId, deviceName, skuId, skuName, basePriceCents, overridePriceCents,
                effectivePriceCents, minPriceCents, maxPriceCents, inventoryQty,
                priceUpdatedAt, imageUrl, barcode, priceVersion, unitCostCents, false, null);
    }
}

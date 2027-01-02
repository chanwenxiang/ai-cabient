package com.aicabinet.common.dto;

/**
 * 铺货模板商品行。生效口径（铺货写设备时）：
 * 生效价 = priceCents（模板覆盖）→ 条目 priceCents → sku_catalog 原价；
 * 生效容量 = capacity（模板覆盖）→ 条目 capacity → 8。
 */
public record DistributionTemplateItemDto(
        Long itemId,
        Long libraryItemId,
        String skuId,
        String skuName,
        String displayName,
        String barcode,
        String imageUrl,
        Integer priceCents,
        Integer capacity,
        Integer effectivePriceCents,
        int effectiveCapacity,
        Integer libraryPriceCents,
        int libraryCapacity,
        int sortOrder
) {}

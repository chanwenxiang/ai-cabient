package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 商品库条目（CB-109）：平台共享（PLATFORM）或商户自有（MERCHANT），引用 sku_catalog。
 *
 * <p>priceCents=库内覆盖价（null=沿用目录原价 catalogPriceCents）；capacity=默认容量（铺货建行用）。
 * orgMerchantIds 仅 PLATFORM 条目有意义：空=全平台共享可见；非空=仅列出组织可见。
 */
public record ProductLibraryItemDto(
        Long itemId,
        String ownerType,
        String ownerMerchantId,
        String ownerMerchantName,
        String skuId,
        String skuName,
        String displayName,
        String barcode,
        String category,
        Integer catalogPriceCents,
        Integer priceCents,
        int capacity,
        String status,
        String remark,
        List<String> orgMerchantIds,
        List<String> orgMerchantNames,
        int orgCount,
        Instant createdAt,
        Instant updatedAt
) {}

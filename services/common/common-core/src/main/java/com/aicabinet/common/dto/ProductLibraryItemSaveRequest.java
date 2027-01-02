package com.aicabinet.common.dto;

/**
 * 商品库条目新建/编辑请求。
 *
 * <p>新建：ownerType（PLATFORM/MERCHANT，商户端强制 MERCHANT）+ merchantId（MERCHANT 必填）+
 * skuId（必须在 sku_catalog 存在）；编辑只接受 displayName/priceCents/capacity/status/remark，
 * 归属与 skuId 不可改。金额单位为分（整数），字段名带 Cents。
 * 编辑时 priceCents=null 表示清除库内覆盖价并回落 sku_catalog 目录原价。
 */
public record ProductLibraryItemSaveRequest(
        String ownerType,
        String merchantId,
        String skuId,
        String displayName,
        Integer priceCents,
        Integer capacity,
        String status,
        String remark
) {}

package com.aicabinet.common.dto;

/**
 * 运营后台备货单明细行（sku 名称/条码/主图来自商品目录快照，目录缺失回落 skuId）。
 */
public record OpsPrepOrderItemDto(
        Long itemId,
        String skuId,
        String skuName,
        String barcode,
        String imageUrl,
        int currentQty,
        Integer lastRestockQty,
        int capacity,
        int suggestQty,
        int confirmQty,
        boolean checked,
        int packQty,
        String unit
) {}

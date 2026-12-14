package com.aicabinet.common.dto;

/**
 * 备货单明细行（CB-104）：生成时快照 + 商户确认值。
 *
 * <p>字段对齐竞品「备货单详情」：商品图 / 条形码 / 当前库存 / 上次配货后库存 / 商品容量 / 建议值 / 确认值 / 是否已核对。
 */
public record MerchantPrepOrderItemDto(
        Long itemId,
        String skuId,
        String skuName,
        String imageUrl,
        String barcode,
        String spec,
        String unit,
        int packQty,
        int currentQty,
        Integer lastRestockQty,
        int capacity,
        int suggestQty,
        int confirmQty,
        boolean checked
) {}

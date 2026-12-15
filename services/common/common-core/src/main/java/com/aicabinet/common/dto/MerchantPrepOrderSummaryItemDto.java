package com.aicabinet.common.dto;

import java.util.List;

/**
 * 备货汇总行（CB-104）：同一 SKU 跨单合并后的拣货量。
 *
 * <p>{@code orderCount} 为该商品涉及的单数，{@code deviceNames} 为涉及的柜机（去重、按名称排序）；
 * 单位/箱规取明细快照（缺失时回退商品目录），图片与条形码取目录。
 */
public record MerchantPrepOrderSummaryItemDto(
        String skuId,
        String skuName,
        String imageUrl,
        String barcode,
        String spec,
        String unit,
        int packQty,
        int suggestQty,
        int confirmQty,
        int orderCount,
        List<String> deviceNames
) {}

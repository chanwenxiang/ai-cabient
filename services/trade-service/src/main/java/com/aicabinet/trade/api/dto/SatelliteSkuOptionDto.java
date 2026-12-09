package com.aicabinet.trade.api.dto;

/**
 * 补货员采购入库可选商品（件数下单；单价取目录采购价）。
 *
 * <p>2026-12-09：补 imageUrl 与 basePriceCents——采购明细此前只有名称+编码，
 * 既无图也无价格对比（真机反馈「太简陋」「该显示成本价和基准售价」）。
 * 成本价 unitCostCents 用于算采购金额，基准售价 basePriceCents 供补货员判断毛利。
 */
public record SatelliteSkuOptionDto(
        String skuId,
        String skuName,
        int unitCostCents,
        int basePriceCents,
        String imageUrl) {}

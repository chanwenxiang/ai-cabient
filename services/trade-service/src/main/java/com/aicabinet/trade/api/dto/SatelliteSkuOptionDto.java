package com.aicabinet.trade.api.dto;

/**
 * 补货员采购入库可选商品（按件下单）。
 *
 * <p>2026-12-09：
 * <ul>
 *   <li>补 imageUrl 与 basePriceCents——采购明细此前只有名称+编码，既无图也无价格对比；</li>
 *   <li>补 unit / packQty——采购按**件**下单（供应商按箱报价），库存按**支**记账：
 *       前端步进器增减的是件数，提交时换算 qty = 件 × packQty（CB-061 口径）。</li>
 * </ul>
 */
public record SatelliteSkuOptionDto(
        String skuId,
        String skuName,
        int unitCostCents,
        int basePriceCents,
        String imageUrl,
        /** 计量单位（件/支/袋…），取 sku_catalog.unit。 */
        String unit,
        /** 每件支数（CB-061）；1=散装。 */
        int packQty) {}

package com.aicabinet.trade.api.dto;

/**
 * 补货员采购入库可选商品（件数下单；单价取目录采购价）。
 *
 * <p>2026-12-09：补 imageUrl——采购明细此前只有名称+编码，缺商品图辨识度低
 * （真机反馈「太简陋」）。图缺省时前端兜底占位。
 */
public record SatelliteSkuOptionDto(String skuId, String skuName, int unitCostCents, String imageUrl) {}

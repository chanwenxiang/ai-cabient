package com.aicabinet.common.dto;

public record ReplenishmentSuggestDto(
        String deviceId,
        String skuId,
        int currentQty,
        int capacity,
        int lowThreshold,
        int suggestQty,
        int inTransitQty,
        int soldQty7d,
        int soldQty14d,
        int ropPoint,
        String suggestReason,
        /** 商品计价单位（sku_catalog.unit，如 罐/瓶/件）；无档案时为 null。 */
        String unit
) {
    public ReplenishmentSuggestDto(String deviceId, String skuId, int currentQty, int capacity,
                                   int lowThreshold, int suggestQty) {
        this(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty, 0, 0, 0, 0, "PAR", null);
    }

    public ReplenishmentSuggestDto(String deviceId, String skuId, int currentQty, int capacity,
                                   int lowThreshold, int suggestQty, int inTransitQty, int soldQty7d,
                                   int soldQty14d, int ropPoint, String suggestReason) {
        this(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty, inTransitQty, soldQty7d,
                soldQty14d, ropPoint, suggestReason, null);
    }

    /** 读面补单位：只替换 unit，其余字段原样保留。 */
    public ReplenishmentSuggestDto withUnit(String newUnit) {
        return new ReplenishmentSuggestDto(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty,
                inTransitQty, soldQty7d, soldQty14d, ropPoint, suggestReason, newUnit);
    }
}

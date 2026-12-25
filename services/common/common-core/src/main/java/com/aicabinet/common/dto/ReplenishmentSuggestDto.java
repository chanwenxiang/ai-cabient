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
        String unit,
        /** 账面可卖天数（账面/日均销量，第六轮路C）；无动销为 null。 */
        Double coverageDays,
        /** 紧急度档（0售空 1临界 2逾期 3高优先级 4常规）；null=未算。 */
        Integer urgencyRank,
        String urgencyLabel
) {
    public ReplenishmentSuggestDto(String deviceId, String skuId, int currentQty, int capacity,
                                   int lowThreshold, int suggestQty) {
        this(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty, 0, 0, 0, 0, "PAR", null,
                null, null, null);
    }

    public ReplenishmentSuggestDto(String deviceId, String skuId, int currentQty, int capacity,
                                   int lowThreshold, int suggestQty, int inTransitQty, int soldQty7d,
                                   int soldQty14d, int ropPoint, String suggestReason) {
        this(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty, inTransitQty, soldQty7d,
                soldQty14d, ropPoint, suggestReason, null, null, null, null);
    }

    public ReplenishmentSuggestDto(String deviceId, String skuId, int currentQty, int capacity,
                                   int lowThreshold, int suggestQty, int inTransitQty, int soldQty7d,
                                   int soldQty14d, int ropPoint, String suggestReason, String unit) {
        this(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty, inTransitQty, soldQty7d,
                soldQty14d, ropPoint, suggestReason, unit, null, null, null);
    }

    /** 读面补单位：只替换 unit，其余字段原样保留。 */
    public ReplenishmentSuggestDto withUnit(String newUnit) {
        return new ReplenishmentSuggestDto(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty,
                inTransitQty, soldQty7d, soldQty14d, ropPoint, suggestReason, newUnit,
                coverageDays, urgencyRank, urgencyLabel);
    }

    /** 补紧急度/覆盖天数（建议量已定版后回填展示字段）。 */
    public ReplenishmentSuggestDto withUrgency(Double newCoverageDays, Integer newRank, String newLabel) {
        return new ReplenishmentSuggestDto(deviceId, skuId, currentQty, capacity, lowThreshold, suggestQty,
                inTransitQty, soldQty7d, soldQty14d, ropPoint, suggestReason, unit,
                newCoverageDays, newRank, newLabel);
    }
}

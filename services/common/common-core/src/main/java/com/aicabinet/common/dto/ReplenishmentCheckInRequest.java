package com.aicabinet.common.dto;

public record ReplenishmentCheckInRequest(
        Double latitude,
        Double longitude,
        /** 客户端定位精度（米），缺失/旧客户端可为 null（不阻断历史流程）。 */
        Double accuracyMeters
) {
    public ReplenishmentCheckInRequest(Double latitude, Double longitude) {
        this(latitude, longitude, null);
    }
}

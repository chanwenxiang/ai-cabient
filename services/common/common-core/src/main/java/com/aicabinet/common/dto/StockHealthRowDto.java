package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

public record StockHealthRowDto(
        String dimension,
        String deviceId,
        String deviceName,
        String merchantId,
        String merchantName,
        String routeCode,
        String lifecycleStatus,
        String skuId,
        String skuName,
        int quantity,
        int capacity,
        Integer lowThreshold,
        double stockoutRatePct,
        Integer daysOutOfStock,
        LocalDate expiryDate,
        Instant updatedAt,
        String lotId,
        String batchNo
) {
    /** 兼容旧构造点：merchantName 未下发时为 null，前端回退显示 merchantId。 */
    public StockHealthRowDto(
            String dimension,
            String deviceId,
            String deviceName,
            String merchantId,
            String routeCode,
            String lifecycleStatus,
            String skuId,
            String skuName,
            int quantity,
            int capacity,
            Integer lowThreshold,
            double stockoutRatePct,
            Integer daysOutOfStock,
            LocalDate expiryDate,
            Instant updatedAt,
            String lotId,
            String batchNo) {
        this(dimension, deviceId, deviceName, merchantId, null, routeCode, lifecycleStatus,
                skuId, skuName, quantity, capacity, lowThreshold, stockoutRatePct,
                daysOutOfStock, expiryDate, updatedAt, lotId, batchNo);
    }
}

package com.aicabinet.common.dto;

import java.time.Instant;

public record PointsRedeemItemDto(
        Long itemId,
        String title,
        String subtitle,
        String coverEmoji,
        int pointsCost,
        Long couponDefId,
        String couponName,
        int stockTotal,
        int redeemedCount,
        int availableStock,
        int sortOrder,
        String status,
        Instant createdAt,
        Integer denominationCents,
        Integer minSpendCents,
        Integer validityDays,
        String deviceScope,
        /** V607 每人限兑次数：NULL = 默认 3 次、0 = 不限；运营台增改时 NULL 表示不修改（新建默认 3）。 */
        Integer perUserLimit
) {
    public PointsRedeemItemDto(
            Long itemId, String title, String subtitle, String coverEmoji, int pointsCost,
            Long couponDefId, String couponName, int stockTotal, int redeemedCount,
            int availableStock, int sortOrder, String status, Instant createdAt,
            Integer denominationCents, Integer minSpendCents, Integer validityDays,
            String deviceScope) {
        this(itemId, title, subtitle, coverEmoji, pointsCost, couponDefId, couponName,
                stockTotal, redeemedCount, availableStock, sortOrder, status, createdAt,
                denominationCents, minSpendCents, validityDays, deviceScope, null);
    }

    public PointsRedeemItemDto(
            Long itemId,
            String title,
            String subtitle,
            String coverEmoji,
            int pointsCost,
            Long couponDefId,
            String couponName,
            int stockTotal,
            int redeemedCount,
            int availableStock,
            int sortOrder,
            String status,
            Instant createdAt
    ) {
        this(itemId, title, subtitle, coverEmoji, pointsCost, couponDefId, couponName,
                stockTotal, redeemedCount, availableStock, sortOrder, status, createdAt,
                null, null, null, null);
    }
}

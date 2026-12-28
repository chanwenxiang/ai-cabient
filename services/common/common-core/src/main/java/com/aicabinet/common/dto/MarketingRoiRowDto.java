package com.aicabinet.common.dto;

public record MarketingRoiRowDto(
        Long activityId,
        String activityName,
        String activityType,
        String status,
        long budgetCents,
        long usedCents,
        long claimedCount,
        long usedCount,
        long orderCount,
        long orderRevenueCents,
        long discountCents,
        /** 发券（领取）为 0 时为 null（未统计），禁止假 0.0%。 */
        Double redeemRate
) {}

package com.aicabinet.common.dto;

/**
 * 平台券成本报表行（N-002）：按「活动 × 券定义」聚合。金额单位：分。
 */
public record PlatformCouponCostRowDto(
        Long activityId,
        String activityName,
        Long couponDefId,
        String couponName,
        long orderCount,
        long originalCostCents,
        long currentCostCents,
        long refundedCostCents
) {}

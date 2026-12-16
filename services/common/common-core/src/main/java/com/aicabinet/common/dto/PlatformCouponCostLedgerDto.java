package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 平台券成本台账明细行（N-002）。金额单位：分。
 */
public record PlatformCouponCostLedgerDto(
        Long id,
        String orderId,
        Long couponId,
        Long couponDefId,
        String couponName,
        Long activityId,
        String activityName,
        String deviceId,
        String deviceName,
        String merchantId,
        String coopMode,
        String costType,
        int originalCostCents,
        int currentCostCents,
        int refundedCostCents,
        Instant occurredAt
) {}

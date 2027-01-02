package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 风险货柜行（CB-110）：flags 取值 OFFLINE（离线）/ ABNORMAL（停售锁或禁售）/
 * NEAR_EXPIRY（有临期批次）/ SLOW（有滞销 SKU）；riskLevel=HIGH/MEDIUM。
 */
public record RiskCabinetRowDto(
        String deviceId,
        String deviceName,
        String merchantId,
        String merchantName,
        String onlineStatus,
        String lifecycleStatus,
        boolean salesLocked,
        boolean saleForbidden,
        List<String> flags,
        int slowSkuCount,
        int nearExpirySkuCount,
        String riskLevel,
        Instant lastHeartbeatAt
) {}

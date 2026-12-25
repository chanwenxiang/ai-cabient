package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 商户 P0 事件告警（离线 / 停售）活跃行（V626）。status: PENDING=待送达补报中，
 * SENT=已推送待确认，ACKED=商户已确认（停短信兜底）。确认走
 * POST /api/v2/merchant/incident-alerts/{deviceId}/{alertType}/ack。
 */
public record MerchantIncidentAlertDto(
        Long id,
        String deviceId,
        String alertType,
        String status,
        String title,
        String detail,
        Instant firstSeenAt,
        Instant merchantSentAt,
        Instant ackedAt,
        Long ackedByUserId,
        int smsCount
) {}

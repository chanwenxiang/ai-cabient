package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 备货单列表行（CB-104，V567）。状态：DRAFT=待锁定 / LOCKED=已锁定 / CANCELLED=已撤销。
 *
 * <p>{@code suggestUnits} 为建议合计、{@code confirmUnits} 为商户确认合计，
 * 列表「汇总」直接用这两个数，不再回查明细。
 */
public record MerchantPrepOrderDto(
        Long prepOrderId,
        String deviceId,
        String deviceName,
        String status,
        Instant generatedAt,
        Instant lockedAt,
        Instant cancelledAt,
        Long taskId,
        Long outboundId,
        int itemCount,
        int suggestUnits,
        int confirmUnits
) {}

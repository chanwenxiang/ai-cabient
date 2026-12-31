package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/** 运营后台备货单详情（头 + 明细）。 */
public record OpsPrepOrderDetailDto(
        Long prepOrderId,
        String deviceId,
        String deviceName,
        String deviceAddress,
        String merchantId,
        String merchantName,
        String status,
        Instant generatedAt,
        Instant lockedAt,
        Instant cancelledAt,
        Instant completedAt,
        Long taskId,
        Long outboundId,
        int itemCount,
        int suggestUnits,
        int confirmUnits,
        String remark,
        List<OpsPrepOrderItemDto> items
) {}

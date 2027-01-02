package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 运营后台备货单列表行（CB-104 后台管理页）。
 *
 * <p>状态：DRAFT=待确认（待锁定）/ LOCKED=已生成（已锁定）/ COMPLETED=已备货完成 / CANCELLED=已撤销。
 */
public record OpsPrepOrderDto(
        Long prepOrderId,
        String deviceId,
        String deviceName,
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
        String remark
) {}

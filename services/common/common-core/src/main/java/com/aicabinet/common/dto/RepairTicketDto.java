package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 维修工单 DTO。{@code unlockResult}/{@code deviceUnlocked} 只在「完成并解锁」
 * 流转响应里有值（其余场景为 null）：完成不等于已解锁——同设备还有未完工单或
 * 设备不存在时会跳过解锁，前端必须按结果提示，不得无条件报「已完成并解锁」。
 * unlockResult 取值：UNLOCKED / ALREADY_UNLOCKED / SKIPPED_OTHER_OPEN_TICKETS /
 * SKIPPED_DEVICE_NOT_FOUND / NOT_REQUESTED。
 */
public record RepairTicketDto(
        Long ticketId,
        String deviceId,
        String deviceName,
        String merchantId,
        String merchantName,
        String title,
        String faultType,
        String status,
        String assignee,
        String priority,
        String remark,
        Long createdBy,
        Instant createdAt,
        Instant updatedAt,
        Instant closedAt,
        String unlockResult,
        Boolean deviceUnlocked
) {
    /** 兼容旧构造（无解锁结果）。 */
    public RepairTicketDto(
            Long ticketId,
            String deviceId,
            String deviceName,
            String merchantId,
            String merchantName,
            String title,
            String faultType,
            String status,
            String assignee,
            String priority,
            String remark,
            Long createdBy,
            Instant createdAt,
            Instant updatedAt,
            Instant closedAt
    ) {
        this(ticketId, deviceId, deviceName, merchantId, merchantName, title, faultType, status,
                assignee, priority, remark, createdBy, createdAt, updatedAt, closedAt, null, null);
    }

    /** 兼容旧构造（无设备名/商户冗余）。 */
    public RepairTicketDto(
            Long ticketId,
            String deviceId,
            String title,
            String faultType,
            String status,
            String assignee,
            String priority,
            String remark,
            Long createdBy,
            Instant createdAt,
            Instant updatedAt,
            Instant closedAt
    ) {
        this(ticketId, deviceId, null, null, null, title, faultType, status, assignee, priority,
                remark, createdBy, createdAt, updatedAt, closedAt, null, null);
    }
}

package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

public record ReplenishmentTaskDto(
        Long taskId,
        Long routeId,
        String deviceId,
        Long assigneeUserId,
        String status,
        String notes,
        Instant completedAt,
        Instant checkInAt,
        Double checkInLat,
        Double checkInLng,
        /** Distance from check-in GPS to device coordinates, meters; null if either side missing. */
        Double checkInDistanceM,
        Long outboundId,
        Instant createdAt,
        String deviceName,
        /** 线路名称（联 replenishment_route） */
        String routeName,
        /** 线路计划日 / 业务截止日（联 replenishment_route.planned_date） */
        LocalDate plannedDate,
        /** 现场凭证张数（列表聚合，避免 N+1） */
        Integer evidenceCount,
        /** 明细行摘要（列表聚合） */
        String lineSummary,
        /**
         * 柜机是否已录入点位坐标。null=未知（未联查）。
         * false 时签到**必被拒**（{@code REPLENISHMENT_CHECK_IN_DEVICE_LOCATION_MISSING}，400），
         * 客户端据此**前置禁用签到**并提示「联系运营补录坐标」，而不是等到柜前吃 400。
         */
        Boolean deviceHasCoords,
        /** 补货清单确认时刻（R-04/R-12：服务端持久化，前端据此恢复「清单已确认」步骤）。 */
        Instant linesConfirmedAt,
        /** 优先级（V604）：HIGH=售空触发，NORMAL=低库存/常规；null=旧数据。 */
        String priority,
        /** 补货截止（V604）；null=未设。 */
        Instant dueAt,
        /** 紧急度档（第六轮路C，ReplenishmentUrgency）：0售空 1临界 2逾期 3高优先级 4常规 9已结束；null=未算。 */
        Integer urgencyRank,
        /** 紧急度中文标签（售空/临界库存/已逾期/常规…）。 */
        String urgencyLabel,
        /** 是否已逾期（dueAt 已过且未终态）。 */
        Boolean overdue,
        /** 柜机线路编码（device_info.route_code）；空=未归线，出车单按此分组。 */
        String routeCode
) {
    public ReplenishmentTaskDto(
            Long taskId, Long routeId, String deviceId, Long assigneeUserId, String status,
            String notes, Instant completedAt, Instant checkInAt, Double checkInLat, Double checkInLng,
            Double checkInDistanceM, Long outboundId, Instant createdAt) {
        this(taskId, routeId, deviceId, assigneeUserId, status, notes, completedAt, checkInAt,
                checkInLat, checkInLng, checkInDistanceM, outboundId, createdAt,
                null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public ReplenishmentTaskDto(
            Long taskId, Long routeId, String deviceId, Long assigneeUserId, String status,
            String notes, Instant completedAt, Instant checkInAt, Double checkInLat, Double checkInLng,
            Double checkInDistanceM, Long outboundId, Instant createdAt, String deviceName,
            String routeName, LocalDate plannedDate, Integer evidenceCount, String lineSummary,
            Boolean deviceHasCoords) {
        this(taskId, routeId, deviceId, assigneeUserId, status, notes, completedAt, checkInAt,
                checkInLat, checkInLng, checkInDistanceM, outboundId, createdAt,
                deviceName, routeName, plannedDate, evidenceCount, lineSummary, deviceHasCoords, null,
                null, null, null, null, null, null);
    }

    public ReplenishmentTaskDto(
            Long taskId, Long routeId, String deviceId, Long assigneeUserId, String status,
            String notes, Instant completedAt, Instant checkInAt, Double checkInLat, Double checkInLng,
            Double checkInDistanceM, Long outboundId, Instant createdAt, String deviceName) {
        this(taskId, routeId, deviceId, assigneeUserId, status, notes, completedAt, checkInAt,
                checkInLat, checkInLng, checkInDistanceM, outboundId, createdAt,
                deviceName, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public ReplenishmentTaskDto(
            Long taskId, Long routeId, String deviceId, Long assigneeUserId, String status,
            String notes, Instant completedAt, Instant checkInAt, Double checkInLat, Double checkInLng,
            Double checkInDistanceM, Long outboundId, Instant createdAt, String deviceName,
            String routeName, LocalDate plannedDate) {
        this(taskId, routeId, deviceId, assigneeUserId, status, notes, completedAt, checkInAt,
                checkInLat, checkInLng, checkInDistanceM, outboundId, createdAt,
                deviceName, routeName, plannedDate, null, null, null, null,
                null, null, null, null, null, null);
    }

    /** 第六轮路C 前的完整构造（20 参）：紧急度字段置空，兼容存量调用点。 */
    public ReplenishmentTaskDto(
            Long taskId, Long routeId, String deviceId, Long assigneeUserId, String status,
            String notes, Instant completedAt, Instant checkInAt, Double checkInLat, Double checkInLng,
            Double checkInDistanceM, Long outboundId, Instant createdAt, String deviceName,
            String routeName, LocalDate plannedDate, Integer evidenceCount, String lineSummary,
            Boolean deviceHasCoords, Instant linesConfirmedAt) {
        this(taskId, routeId, deviceId, assigneeUserId, status, notes, completedAt, checkInAt,
                checkInLat, checkInLng, checkInDistanceM, outboundId, createdAt,
                deviceName, routeName, plannedDate, evidenceCount, lineSummary, deviceHasCoords,
                linesConfirmedAt, null, null, null, null, null, null);
    }
}

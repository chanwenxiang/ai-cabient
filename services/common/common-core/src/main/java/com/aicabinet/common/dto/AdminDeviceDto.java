package com.aicabinet.common.dto;

import java.time.Instant;

public record AdminDeviceDto(
        String deviceId,
        String deviceName,
        String deviceType,
        /** 投放场景（CB-049）：OFFICE/CAMPUS/...；空=未分类 */
        String sceneType,
        String onlineStatus,
        String merchantId,
        String merchantName,
        String activeSessionId,
        String activeSessionState,
        Instant updatedAt,
        /** 最近上线时间（在线起点；离线=空）。CB-049 扩展展示字段 */
        Instant lastOnlineAt,
        /** 最近离线时间（CB-049 扩展展示字段） */
        Instant lastOfflineAt,
        boolean replenishmentInProgress,
        /** 设备覆盖值：AUTO_REFUND | DISPUTE_ONLY | null=继承 */
        String refundPolicy,
        /** 生效策略（已解析全局默认） */
        String effectiveRefundPolicy,
        /** 锁机停售（运营态） */
        boolean salesLocked,
        String lifecycleStatus,
        String imei,
        String assetOwner,
        String coopMode,
        Long depositCents,
        Long dataFeeCents,
        String opsTags,
        String routeCode,
        Instant deployedAt,
        String lifecycleRemark,
        Double latitude,
        Double longitude,
        String address,
        /** 库表自增数字 ID（展示用，业务主键仍为 deviceId） */
        Long id,
        Integer currentTempC,
        Integer targetTempC,
        String firmwareVersion,
        /** 锁机停售原因（运营态文案） */
        String salesLockReason,
        /** 将邑信号强度 0-4（V363；非将邑柜=null）。CB-050 商户端详情展示 */
        Integer signalStrength,
        /** 所属分仓编号；空表示未归线 */
        String homeWarehouseId,
        /** 将邑厂商 SN（jiangyi_device.device_sn；非将邑柜=null）。厂商协议无 IMEI，列表/详情用它识别柜机 */
        String jiangyiSn,
        /** 预授权档位 STANDARD/HIGH */
        String preauthTier,
        /** 柜级告警联系人（device_info.alert_contact_name）；null=未设置（回退商户级） */
        String alertContactName,
        /** 柜级告警联系电话（device_info.alert_contact_phone）；null=未设置（回退商户级） */
        String alertContactPhone,
        /** 所属分仓名称（纯 ID 回填；未归线或查不到为 null） */
        String homeWarehouseName,
        /** 柜内温度上报时间（currentTempC 的新鲜度；从未上报为 null） */
        Instant tempReportedAt
) {
    /** 旧 38 参构造（告警联系人加入前）：存量调用点保持兼容。 */
    public AdminDeviceDto(
            String deviceId, String deviceName, String deviceType, String sceneType,
            String onlineStatus, String merchantId, String merchantName,
            String activeSessionId, String activeSessionState, Instant updatedAt,
            Instant lastOnlineAt, Instant lastOfflineAt, boolean replenishmentInProgress,
            String refundPolicy, String effectiveRefundPolicy, boolean salesLocked,
            String lifecycleStatus, String imei, String assetOwner, String coopMode,
            Long depositCents, Long dataFeeCents, String opsTags, String routeCode,
            Instant deployedAt, String lifecycleRemark, Double latitude, Double longitude,
            String address, Long id, Integer currentTempC, Integer targetTempC,
            String firmwareVersion, String salesLockReason, Integer signalStrength,
            String homeWarehouseId, String jiangyiSn, String preauthTier
    ) {
        this(deviceId, deviceName, deviceType, sceneType, onlineStatus, merchantId, merchantName,
                activeSessionId, activeSessionState, updatedAt, lastOnlineAt, lastOfflineAt,
                replenishmentInProgress, refundPolicy, effectiveRefundPolicy, salesLocked,
                lifecycleStatus, imei, assetOwner, coopMode, depositCents, dataFeeCents,
                opsTags, routeCode, deployedAt, lifecycleRemark, latitude, longitude, address,
                id, currentTempC, targetTempC, firmwareVersion, salesLockReason, signalStrength,
                homeWarehouseId, jiangyiSn, preauthTier, null, null, null, null);
    }

    public AdminDeviceDto(
            String deviceId,
            String deviceName,
            String deviceType,
            String onlineStatus,
            String merchantId,
            String merchantName,
            String activeSessionId,
            String activeSessionState,
            Instant updatedAt,
            boolean replenishmentInProgress
    ) {
        this(deviceId, deviceName, deviceType, null, onlineStatus, merchantId, merchantName,
                activeSessionId, activeSessionState, updatedAt, null, null, replenishmentInProgress,
                null, null, false,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    public AdminDeviceDto(
            String deviceId,
            String deviceName,
            String deviceType,
            String onlineStatus,
            String merchantId,
            String merchantName,
            String activeSessionId,
            String activeSessionState,
            Instant updatedAt,
            boolean replenishmentInProgress,
            String refundPolicy,
            String effectiveRefundPolicy
    ) {
        this(deviceId, deviceName, deviceType, null, onlineStatus, merchantId, merchantName,
                activeSessionId, activeSessionState, updatedAt, null, null, replenishmentInProgress,
                refundPolicy, effectiveRefundPolicy, false,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    public AdminDeviceDto(
            String deviceId,
            String deviceName,
            String deviceType,
            String sceneType,
            String onlineStatus,
            String merchantId,
            String merchantName,
            String activeSessionId,
            String activeSessionState,
            Instant updatedAt,
            boolean replenishmentInProgress,
            String refundPolicy,
            String effectiveRefundPolicy,
            boolean salesLocked
    ) {
        this(deviceId, deviceName, deviceType, sceneType, onlineStatus, merchantId, merchantName,
                activeSessionId, activeSessionState, updatedAt, null, null, replenishmentInProgress,
                refundPolicy, effectiveRefundPolicy, salesLocked,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }
}

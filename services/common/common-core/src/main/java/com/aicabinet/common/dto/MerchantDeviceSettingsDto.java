package com.aicabinet.common.dto;

public record MerchantDeviceSettingsDto(
        String deviceId,
        String deviceName,
        String deviceType,
        String onlineStatus,
        String address,
        String alertContactName,
        String alertContactPhone,
        Integer targetTempC,
        Integer currentTempC,
        java.time.Instant tempReportedAt,
        boolean tempOutOfRange,
        String opsRemark,
        Boolean tempCommandSent,
        String tempCommandMessage,
        boolean salesLocked,
        String routeCode,
        String lifecycleStatus,
        String salesLockReason,
        Double latitude,
        Double longitude,
        String firmwareVersion,
        /**
         * MA-515：当前锁态是否由商户端自己发起（= 商户可自行「恢复售卖」）。
         * 平台禁售 / 欠租 / 欠费 / 欠款 / 运维手动锁为 false，前端据此置灰；
         * 判据单源在 {@code DeviceSalesLockService.isMerchantOwnedLockReason}，后端仍会 409 兜底。
         */
        boolean salesLockOwnedByMerchant
) {

    public MerchantDeviceSettingsDto(
            String deviceId,
            String deviceName,
            String deviceType,
            String onlineStatus,
            String address,
            String alertContactName,
            String alertContactPhone,
            Integer targetTempC,
            Integer currentTempC,
            java.time.Instant tempReportedAt,
            boolean tempOutOfRange,
            String opsRemark,
            Boolean tempCommandSent,
            String tempCommandMessage,
            boolean salesLocked
    ) {
        this(deviceId, deviceName, deviceType, onlineStatus, address, alertContactName, alertContactPhone,
                targetTempC, currentTempC, tempReportedAt, tempOutOfRange, opsRemark,
                tempCommandSent, tempCommandMessage, salesLocked, null, null, null, null, null, null, false);
    }

    public MerchantDeviceSettingsDto(
            String deviceId,
            String deviceName,
            String deviceType,
            String onlineStatus,
            String address,
            String alertContactName,
            String alertContactPhone,
            Integer targetTempC,
            Integer currentTempC,
            java.time.Instant tempReportedAt,
            boolean tempOutOfRange,
            String opsRemark,
            Boolean tempCommandSent,
            String tempCommandMessage,
            boolean salesLocked,
            String routeCode,
            String lifecycleStatus
    ) {
        this(deviceId, deviceName, deviceType, onlineStatus, address, alertContactName, alertContactPhone,
                targetTempC, currentTempC, tempReportedAt, tempOutOfRange, opsRemark,
                tempCommandSent, tempCommandMessage, salesLocked, routeCode, lifecycleStatus, null,
                null, null, null, false);
    }

    public MerchantDeviceSettingsDto(
            String deviceId,
            String deviceName,
            String deviceType,
            String onlineStatus,
            String address,
            String alertContactName,
            String alertContactPhone,
            Integer targetTempC,
            Integer currentTempC,
            java.time.Instant tempReportedAt,
            boolean tempOutOfRange,
            String opsRemark,
            Boolean tempCommandSent,
            String tempCommandMessage,
            boolean salesLocked,
            String routeCode,
            String lifecycleStatus,
            String salesLockReason
    ) {
        this(deviceId, deviceName, deviceType, onlineStatus, address, alertContactName, alertContactPhone,
                targetTempC, currentTempC, tempReportedAt, tempOutOfRange, opsRemark,
                tempCommandSent, tempCommandMessage, salesLocked, routeCode, lifecycleStatus, salesLockReason,
                null, null, null, false);
    }
}

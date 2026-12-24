package com.aicabinet.common.dto;

public record UpsertDeviceRequest(
        /** 已废弃：编号由系统自动分配 12 位纯数字，传入将被拒绝。 */
        String deviceId,
        String deviceName,
        String deviceType,
        String merchantId,
        /**
         * 点位纬度。柜机「绑定商户即部署」时必须录入（无坐标 = 补货签到无法做地理围栏）；
         * 仅入库（INBOUND）阶段可先为空，后续通过编辑设备补录。
         */
        Double latitude,
        /** 点位经度，规则同 {@link #latitude}。 */
        Double longitude,
        /** 点位地址（可选，便于运营核对，不参与围栏计算）。 */
        String address,
        /** 所属分仓；空则未归线 */
        String homeWarehouseId,
        /** 投放场景（device_scene_type 字典值）；新建必填，空则由服务层拒绝 */
        String sceneType,
        /** 预授权档位 STANDARD/HIGH；新建表单必选，空=STANDARD（存量调用兼容），未知值服务层拒绝 */
        String preauthTier
) {
    public UpsertDeviceRequest(
            String deviceId,
            String deviceName,
            String deviceType,
            String merchantId,
            Double latitude,
            Double longitude,
            String address,
            String homeWarehouseId) {
        this(deviceId, deviceName, deviceType, merchantId, latitude, longitude, address,
                homeWarehouseId, null, null);
    }

    public UpsertDeviceRequest(
            String deviceId,
            String deviceName,
            String deviceType,
            String merchantId,
            Double latitude,
            Double longitude,
            String address) {
        this(deviceId, deviceName, deviceType, merchantId, latitude, longitude, address, null, null, null);
    }
}

package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * @param managerUserId    分仓**主责人**（= {@code managers} 第一位，派生列）。月结「主责人姓名」、
 *                         外部渠道「人员→仓」等单一问责口径读它；权限判据一律看 {@code managers}。
 * @param managers         负责人全集（多人），按绑定先后排序；空列表 = 该仓暂未指定负责人
 * @param operationMode    V658 经营模式：DIRECT=直营 / NON_DIRECT=非自营；null=未配置
 * @param merchantId       V658 非自营仓归属商户（盘亏承担商户）；直营/未配置为 null
 * @param lineLeaderUserId V658 直营仓线长 user_id（盘亏承担人）；非自营/未配置为 null
 */
public record WarehouseDto(
        String warehouseId,
        String warehouseName,
        String address,
        String status,
        Instant createdAt,
        Long managerUserId,
        List<WarehouseManagerDto> managers,
        String operationMode,
        String merchantId,
        Long lineLeaderUserId
) {
    /** 兼容既有构造方（未带 V658 经营模式字段）。 */
    public WarehouseDto(String warehouseId, String warehouseName, String address, String status,
                        Instant createdAt, Long managerUserId, List<WarehouseManagerDto> managers) {
        this(warehouseId, warehouseName, address, status, createdAt, managerUserId, managers,
                null, null, null);
    }
}

package com.aicabinet.common.dto;

import jakarta.validation.constraints.Min;

import java.time.LocalDate;

public record ReplenishmentTaskLineDto(
        Long lineId,
        String lineType,
        String skuId,
        String skuName,
        String batchNo,
        LocalDate productionDate,
        LocalDate expiryDate,
        @Min(0) int quantity,
        String slotId,
        boolean applied,
        /** 下架责任方（MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED）；仅 PULL_OFF 行必填。 */
        String responsibleParty,
        /** 下架库存去向：RETURN_WAREHOUSE 退仓 / WRITE_OFF 报损；仅 PULL_OFF 行必填。 */
        String disposition,
        /** 下架退仓目标仓；disposition=RETURN_WAREHOUSE 时必填。 */
        String returnWarehouseId
) {
    /** 旧构造器兼容既有调用方（RESTOCK 行与存量测试）。 */
    public ReplenishmentTaskLineDto(Long lineId, String lineType, String skuId, String skuName,
                                    String batchNo, LocalDate productionDate, LocalDate expiryDate,
                                    int quantity, String slotId, boolean applied) {
        this(lineId, lineType, skuId, skuName, batchNo, productionDate, expiryDate,
                quantity, slotId, applied, null, null, null);
    }
}

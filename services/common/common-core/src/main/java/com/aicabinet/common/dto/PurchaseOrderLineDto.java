package com.aicabinet.common.dto;

import java.time.LocalDate;

public record PurchaseOrderLineDto(
        Long lineId,
        String skuId,
        String batchNo,
        LocalDate productionDate,
        LocalDate expiryDate,
        int orderedQty,
        int receivedQty,
        int unitCostCents,
        int returnedQty,
        /** 件装数快照（CB-061）：下单时的每件支数，用于收货时件→支换算。 */
        int packQty,
        /** 商品名称（服务端按 skuId 批量回填；SKU 已删除/查不到时为 null，调用方回落 skuId 展示）。 */
        String skuName,
        /** 商品主图（同上，查不到为 null）。 */
        String imageUrl,
        /** 计量单位（sku_catalog.unit；查不到为 null）。 */
        String unit
) {
    /** 兼容旧构造点：无商品展示字段时为空（入参侧构造、旧调用方零改动）。 */
    public PurchaseOrderLineDto(Long lineId, String skuId, String batchNo,
                                LocalDate productionDate, LocalDate expiryDate,
                                int orderedQty, int receivedQty, int unitCostCents,
                                int returnedQty, int packQty) {
        this(lineId, skuId, batchNo, productionDate, expiryDate,
                orderedQty, receivedQty, unitCostCents, returnedQty, packQty,
                null, null, null);
    }
}

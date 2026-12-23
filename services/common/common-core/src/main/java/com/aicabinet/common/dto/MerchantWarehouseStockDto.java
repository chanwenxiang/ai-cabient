package com.aicabinet.common.dto;

/**
 * 临时补货「分仓可领库存」预检行（审查 C-01）：按柜机所属分仓 × 商品给出可分配数量。
 * <p>
 * 口径与出库 FEFO 分配一致（{@code WarehouseService#allocateFefoLots}）：
 * 未过期批次数量之和 − 已分配给 DRAFT/PICKED 出库单的数量；已过期批次会被 FEFO 跳过，不计入。
 */
public record MerchantWarehouseStockDto(
        String warehouseId,
        String skuId,
        /** 当前可领数量（支/最小单位）；0 表示分仓无可用库存，提交会被拒绝 */
        int availableQty
) {}

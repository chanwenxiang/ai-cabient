package com.aicabinet.common.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * 采购退货来源（一条收货分配）。
 * receivedQty/returnedQty/availableQty 与货位 availableQty 均为最小单位（支/罐）；
 * 退货提交 quantity 是「件」，前端须用 packQty（采购行快照件装数）换算展示与上限，
 * 此前无 packQty 导致可退支数被当件数上限、货位可用支数与退货件数直接比较。
 */
public record PurchaseReturnSourceDto(
        Long allocationId,
        Long purchaseLineId,
        Long purchaseOrderId,
        String warehouseId,
        String skuId,
        String batchNo,
        int receivedQty,
        int returnedQty,
        int availableQty,
        List<BinOption> bins,
        int packQty,
        LocalDate expiryDate
) {
    /** 兼容旧构造点：packQty 未知按 1、到期日未知为 null。 */
    public PurchaseReturnSourceDto(Long allocationId, Long purchaseLineId, Long purchaseOrderId,
                                   String warehouseId, String skuId, String batchNo,
                                   int receivedQty, int returnedQty, int availableQty,
                                   List<BinOption> bins) {
        this(allocationId, purchaseLineId, purchaseOrderId, warehouseId, skuId, batchNo,
                receivedQty, returnedQty, availableQty, bins, 1, null);
    }

    public record BinOption(Long binId, String binCode, int availableQty) {}
}

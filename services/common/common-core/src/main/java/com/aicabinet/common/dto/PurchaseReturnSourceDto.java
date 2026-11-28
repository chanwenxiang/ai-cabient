package com.aicabinet.common.dto;

import java.util.List;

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
        List<BinOption> bins
) {
    public record BinOption(Long binId, String binCode, int availableQty) {}
}

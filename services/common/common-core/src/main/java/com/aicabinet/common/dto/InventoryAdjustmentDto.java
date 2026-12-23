package com.aicabinet.common.dto;

import java.time.Instant;

/** 库存盘盈调整单行（V589）：盘盈待审批/已审批/已驳回的完整留痕。 */
public record InventoryAdjustmentDto(
        Long adjustmentId,
        String docNo,
        String deviceId,
        String skuId,
        int quantityBefore,
        int countedQuantity,
        int delta,
        String source,
        String status,
        String reason,
        String evidenceUrl,
        Integer costCents,
        String batchNo,
        Long submitterId,
        Long approverId,
        String approvalRemark,
        Instant createdAt,
        Instant finishedAt
) {
}

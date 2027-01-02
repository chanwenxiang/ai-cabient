package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

/** 库存调整单行（V589 盘盈 / V600 盘亏）：待审批/已审批/已驳回的完整留痕。delta 负=盘亏。 */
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
        Instant finishedAt,
        /** V600 盘亏责任方（MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED），盘盈为 null。 */
        String responsibleParty,
        /** V617 C9 盘盈实际生产日期；null=未录入（审批后 BLOCKED 待核）。 */
        LocalDate productionDate,
        /** V617 C9 盘盈实际到期日期；null=未录入，禁止伪造新鲜效期。 */
        LocalDate expiryDate,
        /** V617 C9 效期核实放行时刻。 */
        Instant expiryVerifiedAt,
        /** V637 仓库侧报损单的仓库ID（与 deviceId 恰好一边非空；设备侧为 null）。 */
        String warehouseId,
        /** V637 仓库侧报损单货位ID（可空）。 */
        Long binId,
        /** V690 盘盈待核效期标记：true=已批盘盈入 BLOCKED 待核实实际效期（仅此类可走 verify-expiry 放行）。 */
        boolean expiryPendingVerify
) {
    /** 兼容 V637 前构造（无 warehouseId/binId，设备侧单）。 */
    public InventoryAdjustmentDto(Long adjustmentId, String docNo, String deviceId, String skuId,
                                  int quantityBefore, int countedQuantity, int delta, String source,
                                  String status, String reason, String evidenceUrl, Integer costCents,
                                  String batchNo, Long submitterId, Long approverId,
                                  String approvalRemark, Instant createdAt, Instant finishedAt,
                                  String responsibleParty, LocalDate productionDate,
                                  LocalDate expiryDate, Instant expiryVerifiedAt) {
        this(adjustmentId, docNo, deviceId, skuId, quantityBefore, countedQuantity, delta, source,
                status, reason, evidenceUrl, costCents, batchNo, submitterId, approverId,
                approvalRemark, createdAt, finishedAt, responsibleParty, productionDate,
                expiryDate, expiryVerifiedAt, null, null, false);
    }

    /** 兼容旧构造（盘盈路径/存量调用方）。 */
    public InventoryAdjustmentDto(Long adjustmentId, String docNo, String deviceId, String skuId,
                                  int quantityBefore, int countedQuantity, int delta, String source,
                                  String status, String reason, String evidenceUrl, Integer costCents,
                                  String batchNo, Long submitterId, Long approverId,
                                  String approvalRemark, Instant createdAt, Instant finishedAt) {
        this(adjustmentId, docNo, deviceId, skuId, quantityBefore, countedQuantity, delta, source,
                status, reason, evidenceUrl, costCents, batchNo, submitterId, approverId,
                approvalRemark, createdAt, finishedAt, null, null, null, null, null, null, false);
    }

    public InventoryAdjustmentDto(Long adjustmentId, String docNo, String deviceId, String skuId,
                                  int quantityBefore, int countedQuantity, int delta, String source,
                                  String status, String reason, String evidenceUrl, Integer costCents,
                                  String batchNo, Long submitterId, Long approverId,
                                  String approvalRemark, Instant createdAt, Instant finishedAt,
                                  String responsibleParty) {
        this(adjustmentId, docNo, deviceId, skuId, quantityBefore, countedQuantity, delta, source,
                status, reason, evidenceUrl, costCents, batchNo, submitterId, approverId,
                approvalRemark, createdAt, finishedAt, responsibleParty, null, null, null,
                null, null, false);
    }
}

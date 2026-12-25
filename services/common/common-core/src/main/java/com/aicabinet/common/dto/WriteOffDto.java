package com.aicabinet.common.dto;

import java.time.Instant;

public record WriteOffDto(
        Long writeOffId,
        String deviceId,
        /** V313：仓库侧报损时为仓库 ID，设备侧为 null（恰好一边非空）。 */
        String warehouseId,
        Long binId,
        String skuId,
        String batchNo,
        int quantity,
        String reason,
        /** V311：原因分类（受控枚举）。null = 未归类（不等于 {@code OTHER}）。 */
        String reasonCategory,
        /** V311：责任方。null = 尚未认定（与 {@code NONE}「认定无责任方」不同）。 */
        String responsibleParty,
        /** V311：理赔单号。 */
        String claimNo,
        /** V311：索赔金额，单位分。null = 未主张。与 {@code costCents} 不同义。 */
        Long claimAmountCents,
        Integer costCents,
        Long operatorId,
        Instant createdAt,
        /** V600 非空=超阈值盘亏已提交审批（库存未动、writeOffId 为 null），审批通过后才落账。 */
        String pendingApprovalDocNo
) {
    /** 兼容旧构造（已落账报损）。 */
    public WriteOffDto(Long writeOffId, String deviceId, String warehouseId, Long binId,
                       String skuId, String batchNo, int quantity, String reason,
                       String reasonCategory, String responsibleParty, String claimNo,
                       Long claimAmountCents, Integer costCents, Long operatorId,
                       Instant createdAt) {
        this(writeOffId, deviceId, warehouseId, binId, skuId, batchNo, quantity, reason,
                reasonCategory, responsibleParty, claimNo, claimAmountCents, costCents,
                operatorId, createdAt, null);
    }
}
package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 仓库手工入库审批明细（批次B 审批盲批闭合）：审批前只读查看提交快照，
 * 与盘盈明细同口径——前端拉不到明细则取消审批，不许只看标题盲批。
 * MANUAL_INBOUND 明细在 {@code lines}；BIN_INBOUND 明细在 skuId/batchNo/quantity 等字段。
 * 入库单本身无凭证字段，来源以 refNo/notes 为准。
 */
@Schema(description = "仓库手工入库审批明细")
public record WarehouseInboundApprovalDetailDto(
        String docNo,
        @Schema(description = "MANUAL_INBOUND=其他入库 / BIN_INBOUND=入库到货位")
        String kind,
        String warehouseId,
        @Schema(description = "货位编码（仅 BIN_INBOUND）")
        String binCode,
        String status,
        String summary,
        @Schema(description = "参考单号/来源（仅 MANUAL_INBOUND）")
        String refNo,
        @Schema(description = "备注（仅 MANUAL_INBOUND）")
        String notes,
        @Schema(description = "其他入库明细行（仅 MANUAL_INBOUND）")
        List<WarehouseInboundLineDto> lines,
        @Schema(description = "SKU（仅 BIN_INBOUND）")
        String skuId,
        @Schema(description = "批次（仅 BIN_INBOUND）")
        String batchNo,
        LocalDate productionDate,
        LocalDate expiryDate,
        @Schema(description = "数量（仅 BIN_INBOUND）")
        Integer quantity,
        Long submitterId,
        Instant createdAt
) {
}

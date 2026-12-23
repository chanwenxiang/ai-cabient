package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * 仓库手工入库审批单（2026-12-23）：其他入库 / 入库到货位提交后只生成待审批单，
 * 审批通过后才真正增加仓库/货位库存。
 */
@Schema(description = "仓库手工入库审批单")
public record WarehouseInboundApprovalDto(
        @Schema(description = "审批单号，也是 approval_instance.biz_id（biz_type=WAREHOUSE_INBOUND）")
        String docNo,
        @Schema(description = "入库类型：MANUAL_INBOUND=其他入库 / BIN_INBOUND=入库到货位")
        String kind,
        @Schema(description = "仓库号")
        String warehouseId,
        @Schema(description = "货位编码（仅 BIN_INBOUND）")
        String binCode,
        @Schema(description = "PENDING / APPROVED / REJECTED")
        String status,
        @Schema(description = "入库内容摘要")
        String summary,
        @Schema(description = "提交人")
        Long submitterId,
        @Schema(description = "审批人")
        Long approverId,
        @Schema(description = "审批备注")
        String approvalRemark,
        @Schema(description = "提交时间")
        Instant createdAt,
        @Schema(description = "结束时间")
        Instant finishedAt
) {
}

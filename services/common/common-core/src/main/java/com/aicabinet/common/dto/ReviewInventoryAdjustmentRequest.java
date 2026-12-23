package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "库存盘盈调整单审批请求")
public record ReviewInventoryAdjustmentRequest(
        @Schema(description = "true=通过，false=驳回")
        Boolean approve,
        @Schema(description = "审批备注")
        String remark
) {
}

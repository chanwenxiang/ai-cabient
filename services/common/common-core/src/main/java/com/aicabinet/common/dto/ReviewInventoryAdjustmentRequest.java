package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "库存盘盈调整单审批请求")
public record ReviewInventoryAdjustmentRequest(
        @Schema(description = "true=通过，false=驳回")
        Boolean approve,
        @Schema(description = "审批备注")
        String remark,
        @Schema(description = "超管提交人自审二次确认（盘盈/入库审批共用；缺省 false 保持禁自审）")
        Boolean selfReviewConfirmed,
        @Schema(description = "单人模式自审理由（selfReviewConfirmed=true 时必填，记审计）")
        String selfReviewReason
) {
    /** 兼容旧构造点：未确认自审。 */
    public ReviewInventoryAdjustmentRequest(Boolean approve, String remark) {
        this(approve, remark, null, null);
    }

    /** 兼容旧构造点：已确认自审、理由取 remark。 */
    public ReviewInventoryAdjustmentRequest(Boolean approve, String remark,
                                            Boolean selfReviewConfirmed) {
        this(approve, remark, selfReviewConfirmed, null);
    }

    /** 自审时独立理由优先作为审批备注下传（引擎以 remark 兼作自审理由留痕）。 */
    public String effectiveRemark() {
        if (Boolean.TRUE.equals(selfReviewConfirmed)
                && selfReviewReason != null && !selfReviewReason.isBlank()) {
            return selfReviewReason.trim();
        }
        return remark;
    }
}

package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 仓库手工入库审批单（V590）：其他入库 / 入库到货位先落单并发起审批，
 * 审批通过后才真正增加仓库/货位库存，驳回或未通过前库存不变。
 */
@TableName("warehouse_inbound_adjustment")
@Getter
@Setter
public class WarehouseInboundAdjustment {

    @TableId(value = "adjustment_id", type = IdType.AUTO)
    private Long adjustmentId;

    /** 审批单号，也是 approval_instance.biz_id（biz_type=WAREHOUSE_INBOUND）。 */
    private String docNo;

    /** MANUAL_INBOUND / BIN_INBOUND */
    private String kind;

    private String warehouseId;

    private String binCode;

    /** 手工入库的幂等请求号（仅 MANUAL_INBOUND）。 */
    private String requestId;

    /** 提交时的入库明细 JSON。 */
    private String payload;

    /** 明细 JSON 的 SHA-256，用于货位入库同仓同内容 PENDING 唯一约束。 */
    private String payloadHash;

    /** 入库内容摘要。 */
    private String summary;

    /** V637 入库总成本快照（分，Σ 单位成本×数量；成本未知为 null，不参与小额免审）。 */
    private Long totalCostCents;

    /** PENDING / APPROVED / REJECTED */
    private String status;

    private Long submitterId;

    private Long approverId;

    private String approvalRemark;

    private Instant createdAt;

    private Instant finishedAt;
}

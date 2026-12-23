package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 库存盘盈调整单（V589）：盘点盘盈 / 后台正向调库先落单，审批通过后才生成盘盈凭据批次并入可售库存。
 * <p>混合模式（2026-12-23）：盘亏/减库存仍即时走 FEFO 报损，不进本表（delta 恒大于 0）。</p>
 */
@TableName("inventory_adjustment")
@Getter
@Setter
public class InventoryAdjustment {

    @TableId(value = "adjustment_id", type = IdType.AUTO)
    private Long adjustmentId;

    /** 调整单号，也是 approval_instance.biz_id（biz_type=INVENTORY_ADJUSTMENT）。 */
    private String docNo;

    private String deviceId;

    private String skuId;

    private int quantityBefore;

    private int countedQuantity;

    private int delta;

    /** MERCHANT_STOCKTAKE / OPS_STOCKTAKE / ADMIN_INVENTORY */
    private String source;

    /** PENDING / APPROVED / REJECTED */
    private String status;

    private String reason;

    private String evidenceUrl;

    /** 提交时快照的商品单位成本（分）。 */
    private Integer costCents;

    /** 审批通过后生成的盘盈凭据批次号。 */
    private String batchNo;

    private Long submitterId;

    private Long approverId;

    private String approvalRemark;

    private Instant createdAt;

    private Instant finishedAt;
}

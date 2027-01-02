package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 库存调整单（V589 盘盈 / V600 盘亏分级审批 / V637 仓库报损同表）：盘盈先落单审批后入可售
 * （小额免审例外见 InventoryAdjustmentService）；盘亏按原因分级阈值（放宽档 ¥500/¥2000、
 * 严档 ¥200/¥500）超限先落单审批后才报损落账，阈值内即时落账并写 inventory_write_off。
 * delta 正=盘盈、负=盘亏（恒非 0）；deviceId/warehouseId 恰好一边非空。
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

    /** V637 仓库侧报损待审批单的仓库 ID（与 deviceId 恰好一边非空）。 */
    private String warehouseId;

    /** V637 仓库侧报损货位 ID（可空）。 */
    private Long binId;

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

    /** 提交时快照的商品单位成本（分）；null=未知。 */
    private Integer costCents;

    /** V644 本行总成本（整数分，批次实际成本精确分摊）；null=未知。审批/台账以此为准。 */
    private Long totalCostCents;

    /** 盘盈审批通过后生成的凭据批次号；盘亏为指定报损批次号（可空=FEFO）。 */
    private String batchNo;

    /** V600 盘亏责任方（MERCHANT/SUPPLIER/LOGISTICS/NONE/UNDETERMINED），盘亏必填，盘盈为空。 */
    private String responsibleParty;

    /** V600 盘亏原因分类（WriteOffReasonCategory），落账时写入 inventory_write_off。 */
    private String reasonCategory;

    /** V600 盘亏报损原因码（EXPIRED/DAMAGED/THEFT/OTHER），落账时写入 inventory_write_off.reason。 */
    private String writeOffReason;

    /** V600 理赔单号，落账时写入 inventory_write_off。 */
    private String claimNo;

    /** V600 索赔金额（分），落账时写入 inventory_write_off。 */
    private Long claimAmountCents;

    /** V617 C9 盘盈实物实际生产日期（盘点录入；null=未录入，审批后入 BLOCKED 待核）。 */
    private LocalDate productionDate;

    /** V617 C9 盘盈实物实际到期日期；null=未录入。禁止用 today+shelfLife 伪造新鲜效期。 */
    private LocalDate expiryDate;

    /** V617 C9 效期核实放行时刻（BLOCKED 盘盈批次核实实际效期后置位）。 */
    private Instant expiryVerifiedAt;

    /** V690 盘盈待核效期标记：true=已批盘盈批次入 BLOCKED 待核实实际效期；放行后置 false。 */
    private Boolean expiryPendingVerify;

    /** V671 商户报损幂等键（客户端生成，同提交人同键回放原单防双击双单）；null=旧客户端。 */
    private String idempotencyKey;

    /** V672 报损载荷指纹 SHA-256 hex（同键异载荷 409）；V671 存量带键行为 null，回放回落字段比对。 */
    private String payloadFingerprint;

    private Long submitterId;

    private Long approverId;

    private String approvalRemark;

    private Instant createdAt;

    private Instant finishedAt;
}

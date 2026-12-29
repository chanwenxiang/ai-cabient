package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@TableName("approval_instance")
@Getter
@Setter
public class ApprovalInstance {
    @TableId(type = IdType.AUTO)
    private Long instanceId;
    private Long defId;
    private String bizType;
    private String bizId;
    private String title;
    private String status = "PENDING";
    private Long submitterId;
    private Integer currentNodeSeq = 1;
    private String remark;
    /** 本单金额绝对值（整数分）；调用方未登记时为 null（分级走最严、提现类禁止单人自批）。 */
    private Long amountCents;
    /** 调账类带符号金额（整数分，负数=扣减）；仅 MERCHANT_WALLET_ADJUST /
     *  SETTLEMENT_BILL_ADJUSTMENT 登记，展示方向以此为准，不再解析标题。
     *  存量实例为 null，展示时才回退标题解析兜底。 */
    private Long signedAmountCents;
    /** 分级判定金额（分）：提现/退款/柜机下架为当日同提交人同类型累计+本单（防拆单/拆行），其余=本单金额。 */
    private Long effectiveAmountCents;
    /** 报表标记：曾发生单人模式自批（SELF_APPROVED_SINGLE_MODE）。 */
    private Boolean selfApprovedSingleMode = false;
    /** 发起时审批定义全量快照 JSON（定义字段+全部节点，外部82条 8-3，V659）：
     *  在途推进/驳回/补发只读快照，定义热改只影响新单；存量实例为 null 时
     *  回退现行定义兼容（且有无快照在途单时改定义仍拦截）。重提/重开为
     *  新一轮，按当时现行定义重新快照覆盖。 */
    private String definitionSnapshotJson;
    private Instant createdAt = Instant.now();
    private Instant finishedAt;
}

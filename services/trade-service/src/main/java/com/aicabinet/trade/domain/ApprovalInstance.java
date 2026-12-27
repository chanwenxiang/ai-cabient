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
    /** 本单金额（整数分）；调用方未登记时为 null（分级走最严、提现类禁止单人自批）。 */
    private Long amountCents;
    /** 分级判定金额（分）：提现/退款/柜机下架为当日同提交人同类型累计+本单（防拆单/拆行），其余=本单金额。 */
    private Long effectiveAmountCents;
    /** 报表标记：曾发生单人模式自批（SELF_APPROVED_SINGLE_MODE）。 */
    private Boolean selfApprovedSingleMode = false;
    private Instant createdAt = Instant.now();
    private Instant finishedAt;
}

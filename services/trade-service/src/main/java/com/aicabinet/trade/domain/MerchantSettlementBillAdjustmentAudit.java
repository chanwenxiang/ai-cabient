package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/** MA-487：调整单追加式审计，不提供更新/删除入口。 */
@TableName("merchant_settlement_bill_adjustment_audit")
@Getter
@Setter
public class MerchantSettlementBillAdjustmentAudit {
    @TableId(type = IdType.AUTO)
    private Long auditId;
    private Long adjustmentId;
    private String action;
    private Long operatorId;
    private String detail;
    private Instant createdAt;
}

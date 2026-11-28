package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

/** MA-487：原 CONFIRMED 月结单的不可变调整单；审批只改变状态与复核留痕。 */
@TableName("merchant_settlement_bill_adjustment")
@Getter
@Setter
public class MerchantSettlementBillAdjustment {
    @TableId(type = IdType.AUTO)
    private Long adjustmentId;
    private String billNo;
    private String merchantId;
    private LocalDate periodMonth;
    private String adjustmentNo;
    private String idempotencyKey;
    private String sourceType;
    private String sourceId;
    private long grossDeltaCents;
    private long platformDeltaCents;
    private long merchantDeltaCents;
    private String reason;
    private String status = "PENDING";
    private Long requestedBy;
    private String requestRemark;
    private Long reviewedBy;
    private String reviewRemark;
    private Instant reviewedAt;
    private Instant createdAt;
}

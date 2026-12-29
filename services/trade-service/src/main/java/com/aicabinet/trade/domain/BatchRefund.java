package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/** 批量退款批次（V611）。status: PENDING_APPROVAL/APPROVED/EXECUTING/COMPLETED/PARTIAL_FAILED/FAILED。 */
@TableName("batch_refund")
@Getter
@Setter
public class BatchRefund {
    @TableId(type = IdType.INPUT)
    private String batchId;
    private String clientBatchId;
    private String deviceId;
    private Instant windowFrom;
    private Instant windowTo;
    private String reason;
    private Boolean restoreInventory;
    private String responsibilityParty;
    /** V661 退款原因代码（RefundReasonCode 名，null=存量批次未传）；逐单透传单笔运营退款。 */
    private String reasonCode;
    private String status;
    private int totalOrders;
    private long totalAmountCents;
    private long refundedCents;
    private int successCount;
    private int failureCount;
    private Long operatorId;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant executedAt;
}

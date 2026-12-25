package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/** 批量退款逐单明细（V611）。status: PENDING/SUCCESS/FAILED；同批同单唯一。 */
@TableName("batch_refund_item")
@Getter
@Setter
public class BatchRefundItem {
    @TableId(type = IdType.AUTO)
    private Long itemId;
    private String batchId;
    private String orderId;
    private long amountCents;
    private long refundedCents;
    private String status;
    private String errorMessage;
    private Instant createdAt;
    private Instant updatedAt;
}

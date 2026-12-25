package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@TableName("invoice_request")
@Getter
@Setter
public class InvoiceRequest {
    @TableId(type = IdType.AUTO)
    private Long invoiceId;
    private String orderId;
    private Long userId;
    private String title;
    /** PERSONAL/ENTERPRISE（V604）；企业抬头强制税号。 */
    private String titleType;
    private String taxNo;
    private String email;
    private int amountCents;
    /** PENDING 已受理待开具 / ISSUED 开具已受理交付中 / DELIVERED 已交付 / REJECTED / RED_FLUSH_PENDING 待红冲。 */
    private String status = "PENDING";
    private String rejectReason;
    private Instant issuedAt;
    /** 承诺交付时限（受理后 5 个工作日，V604）。 */
    private Instant promisedDeliverAt;
    private Instant deliveredAt;
    private Instant redFlushPendingAt;
    /** V618（C11）：红冲完成时间；status=RED_FLUSHED 为终态，之后可按剩余金额重新申请开票。 */
    private Instant redFlushedAt;
    private Integer redFlushRefundCents;
    /** 受理时订单累计退款快照（分）；此后退款超过快照才待红冲。 */
    private int refundedCentsSnapshot;
    private Instant createdAt = Instant.now();
    private Instant updatedAt = Instant.now();
}

package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 发票申请视图（V604 受理语义）：status 为机器状态，statusLabel 为对用户文案——
 * ISSUED 只表示「开具已受理、交付处理中」，票面真正交付后才置 DELIVERED，
 * 避免用户看到「已开具」却拿不到票。promisedDeliverAt 为承诺交付时限。
 */
public record InvoiceRequestDto(
        Long invoiceId,
        String orderId,
        Long userId,
        String title,
        String taxNo,
        String email,
        int amountCents,
        String status,
        String rejectReason,
        Instant createdAt,
        Instant issuedAt,
        String titleType,
        Instant promisedDeliverAt,
        int promiseWorkingDays,
        Instant deliveredAt,
        String statusLabel,
        Integer redFlushRefundCents
) {
    /** 存量调用兼容构造（新字段为空，statusLabel 回落 status 原值）。 */
    public InvoiceRequestDto(Long invoiceId, String orderId, Long userId, String title,
                             String taxNo, String email, int amountCents, String status,
                             String rejectReason, Instant createdAt, Instant issuedAt) {
        this(invoiceId, orderId, userId, title, taxNo, email, amountCents, status,
                rejectReason, createdAt, issuedAt, null, null, 0, null, status, null);
    }
}

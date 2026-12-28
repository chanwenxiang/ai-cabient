package com.aicabinet.common.dto;

import java.time.Instant;

public record RechargeOrderDto(
        String orderId,
        Long userId,
        int amountCents,
        String channel,
        String status,
        String wxPrepayId,
        String wxTransactionId,
        String alipayTradeNo,
        Instant createdAt,
        Instant paidAt,
        Instant refundedAt,
        /** 已原路退回金额（分）；运营退款确认面据此算剩余可退上限，不再拿面额冒充本次退款额。 */
        int refundedCents
) {
    /** 存量调用兼容构造（未下发已退额时为 0，新代码应走全参构造传真实 refundedCents）。 */
    public RechargeOrderDto(String orderId, Long userId, int amountCents, String channel,
                            String status, String wxPrepayId, String wxTransactionId,
                            String alipayTradeNo, Instant createdAt, Instant paidAt,
                            Instant refundedAt) {
        this(orderId, userId, amountCents, channel, status, wxPrepayId, wxTransactionId,
                alipayTradeNo, createdAt, paidAt, refundedAt, 0);
    }
}

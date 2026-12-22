package com.aicabinet.common.dto;

public record MerchantDailySettlementDto(
        String date,
        long orderCount,
        long grossCents,
        long platformCents,
        long merchantCents,
        long settledCents,
        long pendingCents,
        long failedCount,
        /** M-2：已冲正（VOIDED/REVERSED）的商户份额金额；已结+待分+已冲正+失败金额 = 商户所得。 */
        long voidedCents,
        /** M-2：分账失败（WECHAT_FAILED/FAILED）的商户份额金额。 */
        long failedCents
) {}

package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 提现申请请求体（ops 侧 withdraw 与商户端 wallet/line-wallet withdraw 共用）。
 * amountCents 必须 > 0；merchantId 仅商户端多绑定场景使用（可空）；
 * payoutAccountId 指定收款账户 ID（可空，空则走默认收款账户）。
 */
public record WithdrawApplyRequest(
        @NotNull
        @Positive
        Long amountCents,
        @Size(max = 64) String requestNo,
        @Size(max = 32) String merchantId,
        Long payoutAccountId
) {
    public WithdrawApplyRequest(Long amountCents, String requestNo, String merchantId) {
        this(amountCents, requestNo, merchantId, null);
    }
}

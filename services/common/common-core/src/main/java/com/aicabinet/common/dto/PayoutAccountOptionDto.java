package com.aicabinet.common.dto;

/** 商户/线长钱包页可选收款账户摘要（只含脱敏掩码，不含明文账号）。 */
public record PayoutAccountOptionDto(
        Long accountId,
        String channel,
        String accountNoMask,
        boolean isDefault
) {}

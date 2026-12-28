package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 长度上限与 merchant_payment_onboarding 列宽对齐（V192），超长在入口 400 而非落库 500。 */
public record UpsertMerchantOnboardingRequest(
        @NotBlank @Size(max = 64) String merchantId,
        @NotBlank @Size(max = 16) String channel,
        @Size(max = 16) String status,
        @Size(max = 128) String externalMchId,
        @Size(max = 256) String externalRef,
        @Size(max = 512) String note
) {}

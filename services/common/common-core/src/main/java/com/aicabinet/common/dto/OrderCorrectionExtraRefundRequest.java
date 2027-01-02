package com.aicabinet.common.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 商户订单额外退款请求（④）。
 *
 * <p>{@code confirm} 必须为 true（服务端二次确认，fail-closed）；
 * {@code clientRequestNo} 为幂等键（防连点/超时重试），同键异参 409。
 */
public record OrderCorrectionExtraRefundRequest(
        @NotNull @Min(1) Long amountCents,
        @NotBlank @Size(min = 4, max = 200) String reason,
        @Size(max = 32) String reasonCode,
        @NotBlank @Size(min = 8, max = 128) String clientRequestNo,
        @NotNull Boolean confirm
) {}

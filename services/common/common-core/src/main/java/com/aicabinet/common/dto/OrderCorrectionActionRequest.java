package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 商户订单纠错动作请求（关单 / 催缴 / 拉黑，④）。
 * {@code confirm} 必须为 true；{@code clientRequestNo} 幂等键。
 */
public record OrderCorrectionActionRequest(
        @NotBlank @Size(min = 4, max = 200) String reason,
        @NotBlank @Size(min = 8, max = 128) String clientRequestNo,
        @NotNull Boolean confirm,
        /** 关单时是否同时拉黑用户（可选） */
        Boolean blacklist,
        /** 拉黑天数（可选，默认 30，上限 365） */
        Integer blacklistDays
) {}

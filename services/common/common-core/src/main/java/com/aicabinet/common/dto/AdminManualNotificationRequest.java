package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 运营后台手动发送站内信。长度与后台表单 maxlength 对齐（标题 80 / 正文 500），
 * 直调接口此前可落超长标题正文。
 */
public record AdminManualNotificationRequest(
        @NotBlank String audience,
        @Positive Long userId,
        @Size(max = 64) String merchantId,
        @NotBlank @Size(max = 80) String title,
        @NotBlank @Size(max = 500) String body,
        @Size(max = 32) String bizType,
        @Size(max = 64) String bizId
) {}

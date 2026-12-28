package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 运营后台修正未读手动站内信的标题/正文（长度与后台表单 maxlength 对齐）。
 */
public record AdminUpdateNotificationRequest(
        @NotBlank @Size(max = 80) String title,
        @NotBlank @Size(max = 500) String body
) {}

package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public record AddBlacklistRequest(
        @NotNull @Positive(message = "用户 ID 不合法") Long userId,
        @NotBlank @Size(max = 200, message = "黑名单原因不能超过 200 个字符") String reason,
        Instant expiresAt
) {}

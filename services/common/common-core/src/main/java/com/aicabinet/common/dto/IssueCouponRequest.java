package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record IssueCouponRequest(
    @NotNull(message = "couponDefId 必填") @Positive Long couponDefId,
    @NotNull(message = "userId 必填") @Positive Long userId
) {}

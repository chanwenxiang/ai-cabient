package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public record PaySupplierRequest(
        @NotNull Long amountCents,
        String notes,
        @NotBlank @Size(max = 64) String idempotencyKey,
        @NotNull Long payeeId,
        @NotNull Long payeeAccountId,
        @NotBlank @Size(max = 128) String voucherNo,
        @NotNull Instant paidAt
) {}

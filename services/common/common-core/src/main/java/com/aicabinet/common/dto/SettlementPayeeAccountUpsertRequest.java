package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SettlementPayeeAccountUpsertRequest(
        @NotNull Long payeeId,
        @NotBlank @Size(max = 16) String channel,
        @NotBlank @Size(max = 16) String accountType,
        @NotBlank @Size(max = 128) String accountName,
        @NotBlank @Size(max = 128) String accountNo,
        @Size(max = 128) String bankName,
        @Size(max = 64) String bankProvince,
        @Size(max = 64) String bankCity,
        @Size(max = 128) String bankBranch,
        @Size(max = 32) String bankCode,
        Boolean asDefault
) {}

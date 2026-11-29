package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SettlementPayeeUpsertRequest(
        @NotBlank @Size(max = 16) String payeeType,
        @NotBlank @Size(max = 16) String category,
        @NotBlank @Size(max = 128) String payeeName,
        @Size(max = 32) String supplierId,
        Long siteContractId,
        @Size(max = 64) String deviceId,
        @Size(max = 64) String contactName,
        @Size(max = 32) String contactPhone,
        String status,
        @Size(max = 500) String remark
) {}

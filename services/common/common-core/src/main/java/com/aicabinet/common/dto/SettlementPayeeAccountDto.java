package com.aicabinet.common.dto;

import java.time.Instant;

public record SettlementPayeeAccountDto(
        Long accountId,
        Long payeeId,
        String channel,
        String accountType,
        String accountName,
        String accountNoMask,
        String bankName,
        String bankProvince,
        String bankCity,
        String bankBranch,
        String bankCode,
        Boolean isDefault,
        String status,
        Instant createdAt,
        Instant updatedAt
) {}

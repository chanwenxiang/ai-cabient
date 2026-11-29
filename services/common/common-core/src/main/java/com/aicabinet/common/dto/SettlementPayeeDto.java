package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

public record SettlementPayeeDto(
        Long payeeId,
        String payeeType,
        String category,
        String payeeName,
        String supplierId,
        Long siteContractId,
        String deviceId,
        String contactName,
        String contactPhone,
        String status,
        String remark,
        Instant createdAt,
        Instant updatedAt,
        List<SettlementPayeeAccountDto> accounts
) {}

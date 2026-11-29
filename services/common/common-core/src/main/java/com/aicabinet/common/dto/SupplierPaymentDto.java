package com.aicabinet.common.dto;

import java.time.Instant;

public record SupplierPaymentDto(
        Long paymentId,
        String supplierId,
        Long payableId,
        long amountCents,
        Long operatorId,
        String notes,
        Long payeeId,
        Long payeeAccountId,
        String payeeNameSnapshot,
        String accountNameSnapshot,
        String accountNoMaskSnapshot,
        String channelSnapshot,
        String voucherNo,
        Instant paidAt,
        Instant createdAt
) {}

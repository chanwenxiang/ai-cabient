package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 线下财务转账后的付款登记；不发起任何渠道打款。 */
public record OfflineSettlementRequest(
        @NotNull Long payeeId,
        @NotNull Long payeeAccountId,
        @NotBlank @Size(max = 128) String voucherNo,
        @NotNull java.time.Instant paidAt,
        @Size(max = 500) String remark
) {}

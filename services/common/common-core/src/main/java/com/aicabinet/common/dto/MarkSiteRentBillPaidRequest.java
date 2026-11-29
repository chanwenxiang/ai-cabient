package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/** 场地租金线下付款登记；不触发自动打款。 */
public record MarkSiteRentBillPaidRequest(
        @NotNull Long payeeId,
        @NotNull Long payeeAccountId,
        @NotBlank @Size(max = 128) String voucherNo,
        @NotNull Instant paidAt,
        @Size(max = 500) String remark
) {}
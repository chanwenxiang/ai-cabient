package com.aicabinet.common.dto;

import jakarta.validation.constraints.Size;

public record SubmitProfitSharingRequest(
        @Size(max = 128) String wxTransactionId
) {}

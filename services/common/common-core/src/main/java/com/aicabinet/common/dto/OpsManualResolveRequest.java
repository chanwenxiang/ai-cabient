package com.aicabinet.common.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public record OpsManualResolveRequest(
        @NotBlank @Size(max = 16) String resolutionType,
        @Valid List<ResolveDisputeRequest.ManualLineItem> items,
        @NotBlank @Size(max = 128) String idempotencyKey,
        @NotBlank @Size(max = 500) String reason,
        /** C 方案录像核验闸：会话有录像时必须 true */
        Boolean videoReviewed,
        /** C 方案录像核验闸：会话无录像时必须 true（与 videoReviewed 互斥） */
        Boolean noVideoAck
) {
    public OpsManualResolveRequest {
        if (items == null) items = List.of();
    }
}

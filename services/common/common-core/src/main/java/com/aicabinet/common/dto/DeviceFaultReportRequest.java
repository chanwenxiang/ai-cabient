package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DeviceFaultReportRequest(
        @NotBlank @Size(max = 32) String issueType,
        @Size(max = 512) String description,
        @Size(max = 32) String contactPhone,
        // V672 客户端幂等键（同用户同键同载荷回放原单、异载荷 409）；
        // 超长 400 由 service 层 IdempotencyKeys 判定（与 V668 同口径）。
        String idempotencyKey
) {
    public DeviceFaultReportRequest(String issueType, String description) {
        this(issueType, description, null, null);
    }

    public DeviceFaultReportRequest(String issueType, String description, String contactPhone) {
        this(issueType, description, contactPhone, null);
    }
}

package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DeviceFaultReportRequest(
        @NotBlank @Size(max = 32) String issueType,
        @Size(max = 512) String description,
        @Size(max = 32) String contactPhone
) {
    public DeviceFaultReportRequest(String issueType, String description) {
        this(issueType, description, null);
    }
}

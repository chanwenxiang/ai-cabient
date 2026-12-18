package com.aicabinet.common.dto;

import java.util.List;

public record UpsertApprovalDefinitionRequest(
        String defName,
        Boolean enabled,
        Boolean noSelfApproval,
        String remark,
        List<ApprovalNodeDto> nodes
) {}

package com.aicabinet.common.dto;

import jakarta.validation.constraints.Size;

import java.util.List;

/** 更新审批流定义：字段为 null 表示不改（remark 传空串表示清空）；长度与库列一致。 */
public record UpsertApprovalDefinitionRequest(
        @Size(max = 64) String defName,
        Boolean enabled,
        Boolean noSelfApproval,
        @Size(max = 256) String remark,
        List<ApprovalNodeDto> nodes
) {}

package com.aicabinet.common.dto;

import java.util.List;

/** pendingInstanceCount：在途（PENDING）实例数，改定义/停用前前端据此警告影响面。 */
public record ApprovalDefinitionDto(
        Long defId,
        String bizType,
        String defName,
        boolean enabled,
        boolean noSelfApproval,
        String remark,
        List<ApprovalNodeDto> nodes,
        long pendingInstanceCount
) {
    /** 兼容旧构造点。 */
    public ApprovalDefinitionDto(Long defId, String bizType, String defName, boolean enabled,
                                 boolean noSelfApproval, String remark, List<ApprovalNodeDto> nodes) {
        this(defId, bizType, defName, enabled, noSelfApproval, remark, nodes, 0L);
    }
}

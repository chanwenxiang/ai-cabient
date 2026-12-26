package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 审批待办。assigneeNames 为当前节点全部 PENDING 处理人姓名（超管看全部待办时
 * 知道待谁处理）；assignedToMe/selfSubmitted 供前端区分「我的待办 / 他人待办 /
 * 我提交的单（单人模式自审需二次确认+理由）」；amountCents 为本单金额（分，
 * 未登记为 null）；selfApprovedSingleMode 为报表标记（曾单人自批）。
 */
public record ApprovalTaskDto(
        Long taskId,
        Long instanceId,
        String bizType,
        String bizId,
        String title,
        String nodeName,
        Integer nodeSeq,
        String status,
        String actionPath,
        Instant createdAt,
        Instant readAt,
        List<String> assigneeNames,
        Long submitterId,
        /** 审批提交人姓名（纯 ID 回填；查不到回落「用户{id}」） */
        String submitterName,
        boolean assignedToMe,
        boolean selfSubmitted,
        Long amountCents,
        boolean selfApprovedSingleMode
) {
    /** 兼容旧构造点：无归属信息时姓名为空、标记为 false。 */
    public ApprovalTaskDto(Long taskId, Long instanceId, String bizType, String bizId,
                           String title, String nodeName, Integer nodeSeq, String status,
                           String actionPath, Instant createdAt, Instant readAt) {
        this(taskId, instanceId, bizType, bizId, title, nodeName, nodeSeq, status,
                actionPath, createdAt, readAt, List.of(), null, null, false, false, null, false);
    }

    /** 兼容上一版构造点（无金额/单人标记）。 */
    public ApprovalTaskDto(Long taskId, Long instanceId, String bizType, String bizId,
                           String title, String nodeName, Integer nodeSeq, String status,
                           String actionPath, Instant createdAt, Instant readAt,
                           List<String> assigneeNames, Long submitterId,
                           boolean assignedToMe, boolean selfSubmitted) {
        this(taskId, instanceId, bizType, bizId, title, nodeName, nodeSeq, status,
                actionPath, createdAt, readAt, assigneeNames, submitterId, null,
                assignedToMe, selfSubmitted, null, false);
    }
}

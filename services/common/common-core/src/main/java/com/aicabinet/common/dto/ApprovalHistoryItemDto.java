package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 顶栏收件箱「审批历史」条目：本人已处理节点 + 整单流程当前进度。
 * amountCents 为本单金额（分，未登记为 null）；selfApprovedSingleMode 为
 * 报表标记（该单曾单人自批，进度文案亦带「单人自批」）。
 */
public record ApprovalHistoryItemDto(
        Long taskId,
        Long instanceId,
        String bizType,
        String bizId,
        String title,
        /** 本人处理的节点名称。 */
        String myNodeName,
        /** 本人任务状态：APPROVED / REJECTED。 */
        String myStatus,
        /** 整单状态：PENDING / APPROVED / REJECTED。 */
        String instanceStatus,
        /** 流程仍在进行时的当前节点名；已结束则为 null。 */
        String currentNodeName,
        /** 一行进度文案，如「已通过「运营审核」· 当前：财务审核」。 */
        String progressText,
        String actionPath,
        Instant actedAt,
        Long amountCents,
        boolean selfApprovedSingleMode
) {
    /** 兼容旧构造点（无金额/单人标记）。 */
    public ApprovalHistoryItemDto(Long taskId, Long instanceId, String bizType, String bizId,
                                  String title, String myNodeName, String myStatus,
                                  String instanceStatus, String currentNodeName,
                                  String progressText, String actionPath, Instant actedAt) {
        this(taskId, instanceId, bizType, bizId, title, myNodeName, myStatus, instanceStatus,
                currentNodeName, progressText, actionPath, actedAt, null, false);
    }
}

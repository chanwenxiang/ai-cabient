package com.aicabinet.common.dto;

/**
 * 审批节点。min/maxAmountCents 为金额分级门槛（整数分，null=该侧不限）：
 * 此前 DTO 不带门槛，管理台看不见也传不回，删节点重建即静默丢分级。
 * assigneeHitCount/assigneeNames 为只读命中预览（保存入参忽略）：当前指派实际命中的
 * 有效运营审批人数与姓名（姓名至多回前若干人），空命中保存会被后端拦截。
 */
public record ApprovalNodeDto(
        Long nodeId,
        Integer seq,
        String nodeName,
        String assigneeType,
        String assigneeValue,
        String passRule,
        Long minAmountCents,
        Long maxAmountCents,
        Integer assigneeHitCount,
        java.util.List<String> assigneeNames
) {
    /** 兼容旧构造点：不带门槛与命中预览。 */
    public ApprovalNodeDto(Long nodeId, Integer seq, String nodeName, String assigneeType,
                           String assigneeValue, String passRule) {
        this(nodeId, seq, nodeName, assigneeType, assigneeValue, passRule, null, null, null, null);
    }

    /** 带金额门槛的构造（保存入参用）。 */
    public ApprovalNodeDto(Long nodeId, Integer seq, String nodeName, String assigneeType,
                           String assigneeValue, String passRule,
                           Long minAmountCents, Long maxAmountCents) {
        this(nodeId, seq, nodeName, assigneeType, assigneeValue, passRule,
                minAmountCents, maxAmountCents, null, null);
    }
}

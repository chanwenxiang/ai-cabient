package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

public record PurchaseOrderDto(
        Long purchaseOrderId,
        String supplierId,
        /** 供应商名称（2026-12-07 用户要求：列表/详情展示名称，不暴露编号）。 */
        String supplierName,
        String warehouseId,
        /** 仓库名称（同上，避免前端查不到映射就退化成编号）。 */
        String warehouseName,
        String status,
        String refNo,
        Long operatorId,
        String notes,
        Instant createdAt,
        Instant receivedAt,
        List<PurchaseOrderLineDto> lines,
        /** 待审批时当前节点名称（如「财务审批」） */
        String approvalCurrentNodeName,
        /** 当前登录用户是否为该节点待办处理人 */
        Boolean approvalPendingForMe,
        /** 当前节点待办指派人姓名列表（超管/提交人可见归属；禁自审口径不变，仍不可自批） */
        List<String> approvalPendingAssigneeNames,
        /** 当前登录用户是否为该单审批提交人（超管自审二次确认判定；无待审批实例时为 null） */
        Boolean approvalSelfSubmitted,
        /** 审批实例提交人 id（无待审批实例时为 null） */
        Long approvalSubmitterId,
        /** 审批驳回原因（实例 REJECTED 时回填，提交人可见；其余状态为 null） */
        String approvalRejectReason
) {
    /** 兼容旧构造点：无自审视图时自审字段为空。 */
    public PurchaseOrderDto(Long purchaseOrderId, String supplierId, String supplierName,
                            String warehouseId, String warehouseName, String status, String refNo,
                            Long operatorId, String notes, Instant createdAt, Instant receivedAt,
                            List<PurchaseOrderLineDto> lines, String approvalCurrentNodeName,
                            Boolean approvalPendingForMe,
                            List<String> approvalPendingAssigneeNames) {
        this(purchaseOrderId, supplierId, supplierName, warehouseId, warehouseName, status, refNo,
                operatorId, notes, createdAt, receivedAt, lines, approvalCurrentNodeName,
                approvalPendingForMe, approvalPendingAssigneeNames, null, null, null);
    }

    /** 兼容旧构造点：无审批视图时指派人为空。 */
    public PurchaseOrderDto(Long purchaseOrderId, String supplierId, String supplierName,
                            String warehouseId, String warehouseName, String status, String refNo,
                            Long operatorId, String notes, Instant createdAt, Instant receivedAt,
                            List<PurchaseOrderLineDto> lines, String approvalCurrentNodeName,
                            Boolean approvalPendingForMe) {
        this(purchaseOrderId, supplierId, supplierName, warehouseId, warehouseName, status, refNo,
                operatorId, notes, createdAt, receivedAt, lines, approvalCurrentNodeName,
                approvalPendingForMe, List.of(), null, null, null);
    }
}

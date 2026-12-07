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
        Boolean approvalPendingForMe
) {}

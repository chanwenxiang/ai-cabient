package com.aicabinet.trade.api.dto;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 商户端「月结调整记录」行（2026-12-09）。
 *
 * <p>月结调整单会改变商户结算金额，但商户端此前对调整单零可见——金额对不上
 * 时无从核对。本 DTO 只暴露商户能理解的字段：调整单号、账期、来源、对商户
 * 金额的影响、原因与审批状态（不暴露 requestedBy/reviewedBy 等运营账号）。
 */
public record MerchantSettlementAdjustmentItemDto(
        String adjustmentNo,
        String billNo,
        LocalDate periodMonth,
        /** 来源类型（MANUAL / REFUND / SUPPLEMENT） */
        String sourceType,
        /** 对商户金额的影响（分，正=补款 负=扣款） */
        long merchantDeltaCents,
        String reason,
        /** PENDING / APPROVED / REJECTED / CANCELLED */
        String status,
        Instant createdAt,
        Instant reviewedAt,
        String reviewRemark) {}

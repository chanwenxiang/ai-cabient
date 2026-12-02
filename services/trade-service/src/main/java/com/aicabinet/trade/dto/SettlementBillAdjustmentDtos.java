package com.aicabinet.trade.dto;

import com.aicabinet.trade.domain.MerchantSettlementBillAdjustmentAudit;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** MA-487：月结调整单 API 契约，金额单位均为分。 */
public final class SettlementBillAdjustmentDtos {
    private SettlementBillAdjustmentDtos() {}

    @Schema(name = "SettlementBillAdjustmentCreateRequest")
    public record CreateRequest(
            @NotBlank @Size(max = 64) String billNo,
            @NotBlank @Size(max = 160) String idempotencyKey,
            @NotBlank @Size(max = 32) String sourceType,
            @NotBlank @Size(max = 160) String sourceId,
            @NotNull Long grossDeltaCents,
            @NotNull Long platformDeltaCents,
            @NotNull Long merchantDeltaCents,
            @NotBlank @Size(max = 500) String reason,
            @Size(max = 500) String remark) {}

    @Schema(name = "SettlementBillAdjustmentReviewRequest")
    public record ReviewRequest(@NotNull Boolean approve,
                                @Size(max = 500) String remark) {}

    @Schema(name = "SettlementBillAdjustmentItem")
    public record Item(
            Long adjustmentId, String adjustmentNo, String billNo, String merchantId,
            LocalDate periodMonth, String idempotencyKey, String sourceType, String sourceId,
            long grossDeltaCents, long platformDeltaCents, long merchantDeltaCents,
            String reason, String status, Long requestedBy, String requestRemark,
            Long reviewedBy, String reviewRemark, Instant reviewedAt, Instant createdAt,
            List<AuditItem> audits) {}

    @Schema(name = "SettlementBillAdjustmentAuditItem")
    public record AuditItem(Long auditId, String action, Long operatorId, String detail, Instant createdAt) {}

    @Schema(name = "SettlementBillAdjustmentSummary")
    public record Summary(
            String billNo, String merchantId, LocalDate periodMonth, String billStatus,
            long originalGrossCents, long originalPlatformCents, long originalMerchantCents,
            long approvedGrossDeltaCents, long approvedPlatformDeltaCents, long approvedMerchantDeltaCents,
            long netGrossCents, long netPlatformCents, long netMerchantCents,
            long pendingCount, List<Item> adjustments) {}

    /** 调整单查询下拉的 CONFIRMED 月结单候选（账期倒序，服务端限条数）。 */
    @Schema(name = "SettlementBillAdjustmentCandidate")
    public record Candidate(
            String billNo, String merchantId, LocalDate periodMonth, String status,
            long grossCents, Instant confirmedAt) {}

    public static Item toItem(com.aicabinet.trade.domain.MerchantSettlementBillAdjustment a,
                       List<AuditItem> audits) {
        return new Item(a.getAdjustmentId(), a.getAdjustmentNo(), a.getBillNo(), a.getMerchantId(),
                a.getPeriodMonth(), a.getIdempotencyKey(), a.getSourceType(), a.getSourceId(),
                a.getGrossDeltaCents(), a.getPlatformDeltaCents(), a.getMerchantDeltaCents(),
                a.getReason(), a.getStatus(), a.getRequestedBy(), a.getRequestRemark(),
                a.getReviewedBy(), a.getReviewRemark(), a.getReviewedAt(), a.getCreatedAt(), audits);
    }

    public static AuditItem toAudit(MerchantSettlementBillAdjustmentAudit a) {
        return new AuditItem(a.getAuditId(), a.getAction(), a.getOperatorId(), a.getDetail(), a.getCreatedAt());
    }
}

package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 争议工单 SLA 报表（第二轮审查 #10）：首响/结案时长统计 + 超时未结补偿资格标记。
 *
 * <p>口径：dispute_ticket 无首响/认领时间字段，首响以首条 OPERATOR/MERCHANT
 * dispute_message 时间近似（无回复工单不计入首响均值，计入 noFirstResponseCount）；
 * 结案时长 = COALESCE(resolved_at, closed_at) - created_at。
 * overdueOpen 为当前仍 OPEN 且年龄超过赔付标准 disputeOverdueHours 的工单，
 * compensationEligible=true 表示按标准应发补偿券（金额见 compensationCouponCents）。
 */
public record DisputeSlaReportDto(
        int windowDays,
        long totalTickets,
        long openTickets,
        long resolvedTickets,
        long noFirstResponseCount,
        Double avgFirstResponseMinutes,
        Double avgResolutionMinutes,
        Double resolvedWithinOverdueThresholdRate,
        int overdueThresholdHours,
        int compensationCouponCents,
        List<OverdueTicket> overdueOpen,
        /** 第14轮：窗口样本被 MAX_ROWS 截断时为 true——此前截断只写在 javadoc，
         *  接口读数与全量无从区分，运营会把截断样本当全量 SLA。 */
        boolean truncated,
        /** 超时未结清单被上限截断时为 true（清单外还有更晚创建的超时单）。 */
        boolean overdueTruncated) {

    public record OverdueTicket(
            String ticketId,
            String status,
            Instant createdAt,
            double ageHours,
            boolean compensationEligible,
            int compensationCouponCents) {
    }
}

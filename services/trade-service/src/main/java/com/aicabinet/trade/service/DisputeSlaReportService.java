package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CompensationPolicyDto;
import com.aicabinet.common.dto.DisputeSlaReportDto;
import com.aicabinet.trade.mapper.DisputeSlaReportMapper;
import com.aicabinet.trade.support.DisputeTicketTransitions;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 争议工单 SLA 报表（第二轮审查 #10）：窗口内首响/结案时长统计，
 * 以及超赔付标准阈值（默认 72h）未结工单的补偿资格标记。
 * 只读独立 service/mapper，不改 DisputeService。
 *
 * <p>口径：首响 = 首条 OPERATOR/MERCHANT 消息时间（工单无首响/认领字段，近似并明示）；
 * 结案 = COALESCE(resolved_at, closed_at)；窗口样本上限 {@link #MAX_ROWS} 行，
 * 超限时统计为截断样本（按创建时间正序取最早行），运营应缩小窗口复核。
 */
@Service
public class DisputeSlaReportService {

    static final int MAX_ROWS = 5000;
    static final int MAX_OVERDUE_ROWS = 200;

    private final DisputeSlaReportMapper reportRepository;
    private final CompensationPolicyService compensationPolicyService;
    private final MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired
    public DisputeSlaReportService(DisputeSlaReportMapper reportRepository,
                                   CompensationPolicyService compensationPolicyService,
                                   MerchantScopeService merchantScopeService) {
        this.reportRepository = reportRepository;
        this.compensationPolicyService = compensationPolicyService;
        this.merchantScopeService = merchantScopeService;
    }

    /** 测试构造：无范围服务时按全平台（生产走三参构造）。 */
    DisputeSlaReportService(DisputeSlaReportMapper reportRepository,
                            CompensationPolicyService compensationPolicyService) {
        this(reportRepository, compensationPolicyService, null);
    }

    @Transactional(readOnly = true)
    public DisputeSlaReportDto report(int windowDays) {
        return report(null, windowDays);
    }

    /**
     * 第15轮：带操作人范围——此前报表恒全平台，域受限账号能看到别家工单 SLA 与
     * 超时工单号清单。范围下推 SQL（LIMIT 在过滤之后），探行截断语义不变。
     */
    @Transactional(readOnly = true)
    public DisputeSlaReportDto report(Long operatorId, int windowDays) {
        int days = Math.max(1, Math.min(windowDays, 180));
        Instant now = Instant.now();
        CompensationPolicyDto policy = compensationPolicyService.snapshot();
        java.util.Set<String> scopedDevices = operatorId == null || merchantScopeService == null
                ? null : merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return summarize(days, List.of(), List.of(), now, policy);
        }
        // 多取 1 行探截断（summarize 内切片并置 truncated），恰好等于上限时不误报。
        List<Map<String, Object>> rows = scopedDevices == null
                ? reportRepository.findTicketsSince(now.minus(Duration.ofDays(days)), MAX_ROWS + 1)
                : reportRepository.findTicketsSinceByDeviceIds(
                        now.minus(Duration.ofDays(days)), scopedDevices, MAX_ROWS + 1);
        Instant cutoff = now.minus(Duration.ofHours(policy.disputeOverdueHours()));
        List<Map<String, Object>> overdueRows = scopedDevices == null
                ? reportRepository.findOpenOlderThan(cutoff, MAX_OVERDUE_ROWS + 1)
                : reportRepository.findOpenOlderThanByDeviceIds(
                        cutoff, scopedDevices, MAX_OVERDUE_ROWS + 1);
        return summarize(days, rows, overdueRows, now, policy);
    }

    static DisputeSlaReportDto summarize(int windowDays,
                                         List<Map<String, Object>> rows,
                                         List<Map<String, Object>> overdueRows,
                                         Instant now,
                                         CompensationPolicyDto policy) {
        boolean truncated = rows.size() > MAX_ROWS;
        boolean overdueTruncated = overdueRows.size() > MAX_OVERDUE_ROWS;
        if (truncated) {
            rows = rows.subList(0, MAX_ROWS);
        }
        if (overdueTruncated) {
            overdueRows = overdueRows.subList(0, MAX_OVERDUE_ROWS);
        }
        long open = 0;
        long resolved = 0;
        long noFirstResponse = 0;
        long firstResponseCount = 0;
        double firstResponseMinutesSum = 0;
        long resolutionCount = 0;
        double resolutionMinutesSum = 0;
        long resolvedWithinThreshold = 0;
        double thresholdMinutes = policy.disputeOverdueHours() * 60.0;

        for (Map<String, Object> row : rows) {
            String status = DisputeTicketTransitions.normalize(asString(row.get("status")));
            Instant createdAt = asInstant(row.get("created_at"));
            if (DisputeTicketTransitions.OPEN.equals(status)) {
                open++;
            }
            Instant firstResponseAt = asInstant(row.get("first_response_at"));
            if (createdAt != null && firstResponseAt != null && !firstResponseAt.isBefore(createdAt)) {
                firstResponseCount++;
                // 秒级精度：toMinutes() 向下截断，59 秒首响记 0 分钟系统性低估均值。
                firstResponseMinutesSum += Duration.between(createdAt, firstResponseAt).toSeconds() / 60.0;
            } else if (DisputeTicketTransitions.OPEN.equals(status)) {
                noFirstResponse++;
            }
            Instant resolvedAt = asInstant(row.get("resolved_at"));
            if (resolvedAt == null) {
                resolvedAt = asInstant(row.get("closed_at"));
            }
            boolean isResolved = DisputeTicketTransitions.RESOLVED.equals(status)
                    || DisputeTicketTransitions.CLOSED.equals(status);
            if (isResolved) {
                resolved++;
                if (createdAt != null && resolvedAt != null && !resolvedAt.isBefore(createdAt)) {
                    double minutes = Duration.between(createdAt, resolvedAt).toSeconds() / 60.0;
                    resolutionCount++;
                    resolutionMinutesSum += minutes;
                    if (minutes <= thresholdMinutes) {
                        resolvedWithinThreshold++;
                    }
                }
            }
        }

        List<DisputeSlaReportDto.OverdueTicket> overdue = overdueRows.stream()
                .map(row -> {
                    Instant createdAt = asInstant(row.get("created_at"));
                    double ageHours = createdAt == null ? 0
                            : Math.round(Duration.between(createdAt, now).toMinutes() / 6.0) / 10.0;
                    return new DisputeSlaReportDto.OverdueTicket(
                            asString(row.get("ticket_id")),
                            asString(row.get("status")),
                            createdAt,
                            ageHours,
                            true,
                            policy.disputeOverdueCouponCents());
                })
                .toList();

        return new DisputeSlaReportDto(
                windowDays,
                rows.size(),
                open,
                resolved,
                noFirstResponse,
                firstResponseCount == 0 ? null
                        : round1(firstResponseMinutesSum / firstResponseCount),
                resolutionCount == 0 ? null
                        : round1(resolutionMinutesSum / resolutionCount),
                resolutionCount == 0 ? null
                        : Math.round(resolvedWithinThreshold * 1000.0 / resolutionCount) / 1000.0,
                policy.disputeOverdueHours(),
                policy.disputeOverdueCouponCents(),
                overdue,
                truncated,
                overdueTruncated);
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static Instant asInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        return Instant.parse(String.valueOf(value));
    }
}

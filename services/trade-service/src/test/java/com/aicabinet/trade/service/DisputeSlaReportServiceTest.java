package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CompensationPolicyDto;
import com.aicabinet.common.dto.DisputeSlaReportDto;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第二轮审查 #10：SLA 报表聚合（首响近似、结案时长、超 72h 补偿资格）。 */
class DisputeSlaReportServiceTest {

    private static final CompensationPolicyDto POLICY =
            new CompensationPolicyDto(true, 500, 3, 100_000, 72, 500, 2000, 20_000);

    private static Map<String, Object> row(String id, String status, Instant created,
                                           Instant firstResponse, Instant resolved) {
        Map<String, Object> row = new HashMap<>();
        row.put("ticket_id", id);
        row.put("status", status);
        row.put("created_at", created);
        row.put("first_response_at", firstResponse);
        row.put("resolved_at", resolved);
        row.put("closed_at", null);
        return row;
    }

    @Test
    void summarize_firstResponseAndResolutionAverages() {
        Instant now = Instant.parse("2026-12-24T00:00:00Z");
        Instant base = now.minus(Duration.ofDays(10));
        List<Map<String, Object>> rows = List.of(
                // 首响 60 分钟，24h 结案（阈值内）
                row("T1", "RESOLVED", base, base.plus(Duration.ofMinutes(60)), base.plus(Duration.ofHours(24))),
                // 首响 120 分钟，96h 结案（超阈值）
                row("T2", "CLOSED", base, base.plus(Duration.ofMinutes(120)), base.plus(Duration.ofHours(96))),
                // OPEN 无首响
                row("T3", "OPEN", base, null, null));
        List<Map<String, Object>> overdue = List.of(
                row("T3", "OPEN", now.minus(Duration.ofHours(100)), null, null));

        DisputeSlaReportDto report = DisputeSlaReportService.summarize(30, rows, overdue, now, POLICY);

        assertEquals(3, report.totalTickets());
        assertEquals(1, report.openTickets());
        assertEquals(2, report.resolvedTickets());
        assertEquals(1, report.noFirstResponseCount());
        assertEquals(90.0, report.avgFirstResponseMinutes());
        assertEquals(3600.0, report.avgResolutionMinutes());
        assertEquals(0.5, report.resolvedWithinOverdueThresholdRate());
        assertEquals(1, report.overdueOpen().size());
        assertTrue(report.overdueOpen().get(0).compensationEligible());
        assertEquals(500, report.overdueOpen().get(0).compensationCouponCents());
        assertEquals(100.0, report.overdueOpen().get(0).ageHours());
    }

    @Test
    void summarize_emptyWindow_nullAverages() {
        DisputeSlaReportDto report = DisputeSlaReportService.summarize(
                30, List.of(), List.of(), Instant.now(), POLICY);
        assertEquals(0, report.totalTickets());
        assertNull(report.avgFirstResponseMinutes());
        assertNull(report.avgResolutionMinutes());
        assertNull(report.resolvedWithinOverdueThresholdRate());
    }
}

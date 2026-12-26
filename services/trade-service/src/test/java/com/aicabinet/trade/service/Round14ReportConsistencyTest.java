package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CompensationPolicyDto;
import com.aicabinet.common.dto.DisputeSlaReportDto;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** 第14轮：数据一致性/报表口径/时区边界/分页排序回归。 */
class Round14ReportConsistencyTest {

    private static final CompensationPolicyDto POLICY =
            new CompensationPolicyDto(true, 500, 3, 100_000, 72, 500, 2000, 20_000);

    @Test
    void pageRequest_clampsNegativePageAndZeroSize() {
        assertEquals(0, OpsSessionOrderQueryService.pageRequest(-3, 0).getPageNumber());
        assertEquals(1, OpsSessionOrderQueryService.pageRequest(-3, 0).getPageSize());
        assertEquals(100, OpsSessionOrderQueryService.pageRequest(2, 10_000).getPageSize());
    }

    @Test
    void funnel_rejectsFutureEndAndOversizedWindow() {
        FunnelReportService service = new FunnelReportService(mock(JdbcTemplate.class));
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        assertThrows(ResponseStatusException.class,
                () -> service.funnel(today.minusDays(1), today.plusDays(1), "day"));
        assertThrows(ResponseStatusException.class,
                () -> service.funnel(today.minusDays(400), today, "day"));
    }

    @Test
    void disputeSla_truncationIsExplicitNotSilent() {
        Instant now = Instant.parse("2026-12-26T00:00:00Z");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < DisputeSlaReportService.MAX_ROWS + 1; i++) {
            Map<String, Object> row = new HashMap<>();
            row.put("ticket_id", "T" + i);
            row.put("status", "OPEN");
            row.put("created_at", now.minusSeconds(3600));
            rows.add(row);
        }
        DisputeSlaReportDto report = DisputeSlaReportService.summarize(30, rows, List.of(), now, POLICY);
        assertTrue(report.truncated());
        assertFalse(report.overdueTruncated());
        assertEquals(DisputeSlaReportService.MAX_ROWS, report.totalTickets());
    }
}

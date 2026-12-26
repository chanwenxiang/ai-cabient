package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CompensationPolicyDto;
import com.aicabinet.common.dto.DisputeSlaReportDto;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第15轮：范围计数补齐 / 导出探行 / 趋势 LIMIT 标识的回归。 */
class Round15ScopeTruncationTest {

    private static final CompensationPolicyDto POLICY =
            new CompensationPolicyDto(true, 500, 3, 100_000, 72, 500, 2000, 20_000);

    @Test
    void csvCap_keepsProbeRowForAspect() {
        List<Integer> rows = IntStream.range(0, OpsCsvExportService.EXPORT_MAX_ROWS + 50)
                .boxed().toList();
        assertEquals(OpsCsvExportService.EXPORT_QUERY_LIMIT,
                OpsCsvExportService.cap(rows).size());
        List<Integer> exact = IntStream.range(0, OpsCsvExportService.EXPORT_MAX_ROWS)
                .boxed().toList();
        assertEquals(OpsCsvExportService.EXPORT_MAX_ROWS,
                OpsCsvExportService.cap(exact).size());
    }

    @Test
    void disputeSla_exactlyAtLimit_notTruncated() {
        Instant now = Instant.parse("2026-12-26T00:00:00Z");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < DisputeSlaReportService.MAX_ROWS; i++) {
            Map<String, Object> row = new HashMap<>();
            row.put("ticket_id", "T" + i);
            row.put("status", "OPEN");
            row.put("created_at", now.minusSeconds(3600));
            rows.add(row);
        }
        DisputeSlaReportDto report =
                DisputeSlaReportService.summarize(30, rows, List.of(), now, POLICY);
        assertFalse(report.truncated());
        assertEquals(DisputeSlaReportService.MAX_ROWS, report.totalTickets());
    }

    @Test
    void opsTrendLimit_isExplicitConstant() {
        assertTrue(OpsAnalyticsQueryService.OPS_TREND_SAMPLE_LIMIT > 0);
    }
}

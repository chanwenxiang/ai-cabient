package com.aicabinet.trade.auth;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第15轮：导出截断真实性——探行判定与引号内换行记录计数。 */
class Round15ExportTruncationTest {

    private static byte[] csv(int rows) {
        StringBuilder sb = new StringBuilder("id,name\n");
        for (int i = 0; i < rows; i++) {
            sb.append(i).append(",n").append(i).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void capCsv_exactlyAtLimit_notTruncated() {
        ExportGuardAspect.CsvCap capped =
                ExportGuardAspect.capCsv(csv(ExportGuardAspect.MAX_EXPORT_ROWS));
        assertFalse(capped.truncated());
        assertEquals(ExportGuardAspect.MAX_EXPORT_ROWS, capped.rows());
    }

    @Test
    void capCsv_probeRowPresent_truncatedAndCutToLimit() {
        ExportGuardAspect.CsvCap capped =
                ExportGuardAspect.capCsv(csv(ExportGuardAspect.MAX_EXPORT_ROWS + 1));
        assertTrue(capped.truncated());
        assertEquals(ExportGuardAspect.MAX_EXPORT_ROWS, capped.rows());
        String text = new String(capped.body(), StandardCharsets.UTF_8);
        assertTrue(text.endsWith("4999,n4999\n"));
    }

    @Test
    void capCsv_quotedNewline_countsAsOneRecord() {
        StringBuilder sb = new StringBuilder("id,detail\n");
        sb.append("1,\"line1\nline2\nline3\"\n");
        sb.append("2,plain\n");
        ExportGuardAspect.CsvCap capped = ExportGuardAspect.capCsv(
                sb.toString().getBytes(StandardCharsets.UTF_8));
        assertFalse(capped.truncated());
        assertEquals(2, capped.rows());
    }

    @Test
    void capCsv_quotedNewlineAtCutBoundary_notSplitInsideField() {
        StringBuilder sb = new StringBuilder("id,detail\n");
        for (int i = 0; i < ExportGuardAspect.MAX_EXPORT_ROWS; i++) {
            sb.append(i).append(",\"a\nb\"\n");
        }
        sb.append("9999,probe\n");
        ExportGuardAspect.CsvCap capped = ExportGuardAspect.capCsv(
                sb.toString().getBytes(StandardCharsets.UTF_8));
        assertTrue(capped.truncated());
        assertEquals(ExportGuardAspect.MAX_EXPORT_ROWS, capped.rows());
        String text = new String(capped.body(), StandardCharsets.UTF_8);
        assertTrue(text.endsWith("4999,\"a\nb\"\n"));
    }
}

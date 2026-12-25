package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.OpsReportExportService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 补货明细 / 销售汇总导出端点：双码 AND 注解、CSV 附件头、参数透传。 */
class OpsReportExportControllerTest {

    @Test
    @DisplayName("两端点均声明导出码+列表码 AND（与 export-perm-pairing 登记一致）")
    void endpoints_declareExportAndListPermissions() throws Exception {
        RequiresPermissions replenishment = OpsReportExportController.class
                .getMethod("exportReplenishmentRecords", HttpServletRequest.class,
                        String.class, String.class, String.class, String.class)
                .getAnnotation(RequiresPermissions.class);
        assertEquals(List.of("ops:replenishment:export", "ops:replenishment:list"),
                List.of(replenishment.value()));
        assertEquals(RequiresPermissions.Logical.AND, replenishment.logical());

        RequiresPermissions sales = OpsReportExportController.class
                .getMethod("exportSalesSummary", HttpServletRequest.class,
                        String.class, String.class, String.class, String.class)
                .getAnnotation(RequiresPermissions.class);
        assertEquals(List.of("ops:report:export", "ops:sales-report:list"),
                List.of(sales.value()));
        assertEquals(RequiresPermissions.Logical.AND, sales.logical());
    }

    @Test
    @DisplayName("补货明细端点透传筛选并返回 CSV 附件")
    void exportReplenishmentRecords_delegatesAndSetsAttachment() {
        OpsReportExportService service = mock(OpsReportExportService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        byte[] body = "\uFEFF商户ID\n".getBytes(StandardCharsets.UTF_8);
        when(service.exportReplenishmentRecordsCsv(7L, "2026-12-01", "2026-12-25", "CAB-1", "M-1"))
                .thenReturn(body);

        ResponseEntity<byte[]> response = new OpsReportExportController(service)
                .exportReplenishmentRecords(request, "2026-12-01", "2026-12-25", "CAB-1", "M-1");

        assertArrayEquals(body, response.getBody());
        assertEquals("text/csv;charset=UTF-8",
                String.valueOf(response.getHeaders().getContentType()));
        assertTrue(String.valueOf(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("replenishment-records.csv"));
        verify(service).exportReplenishmentRecordsCsv(7L, "2026-12-01", "2026-12-25", "CAB-1", "M-1");
    }

    @Test
    @DisplayName("销售汇总端点透传筛选并返回 CSV 附件")
    void exportSalesSummary_delegatesAndSetsAttachment() {
        OpsReportExportService service = mock(OpsReportExportService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
        byte[] body = "\uFEFF货柜编号\n".getBytes(StandardCharsets.UTF_8);
        when(service.exportSalesSummaryCsv(7L, null, null, null, null)).thenReturn(body);

        ResponseEntity<byte[]> response = new OpsReportExportController(service)
                .exportSalesSummary(request, null, null, null, null);

        assertArrayEquals(body, response.getBody());
        assertTrue(String.valueOf(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("sales-summary.csv"));
        verify(service).exportSalesSummaryCsv(7L, null, null, null, null);
    }
}

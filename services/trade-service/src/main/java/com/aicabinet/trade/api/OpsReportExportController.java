package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.OpsReportExportService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * 补货记录明细 / 销售汇总 CSV 导出（字段口径见 {@link OpsReportExportService}）。
 *
 * <p>双码 AND（导出码 + 列表码，service 层再各查一次）；方法名含 export，
 * 限流 / 行数封顶 / 审计留痕由 {@code ExportGuardAspect} 统一纳管。
 * 日期参数为 Asia/Shanghai 业务日 {@code yyyy-MM-dd}（含端点），缺省最近 30 天。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsReportExportController {

    private final OpsReportExportService reportExportService;

    public OpsReportExportController(OpsReportExportService reportExportService) {
        this.reportExportService = reportExportService;
    }

    @RequiresPermissions(value = {"ops:replenishment:export", "ops:replenishment:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/replenishment-records/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportReplenishmentRecords(
            HttpServletRequest request,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) String merchantId) {
        byte[] csv = reportExportService.exportReplenishmentRecordsCsv(
                operatorId(request), fromDate, toDate, deviceId, merchantId);
        return csvResponse(csv, "replenishment-records.csv");
    }

    @RequiresPermissions(value = {"ops:report:export", "ops:sales-report:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/sales-summary/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportSalesSummary(
            HttpServletRequest request,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) String merchantId) {
        byte[] csv = reportExportService.exportSalesSummaryCsv(
                operatorId(request), fromDate, toDate, deviceId, merchantId);
        return csvResponse(csv, "sales-summary.csv");
    }

    private static ResponseEntity<byte[]> csvResponse(byte[] csv, String filename) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

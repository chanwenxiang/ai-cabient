package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.BatchRefundRequest;
import com.aicabinet.common.dto.BatchRefundResultDto;
import com.aicabinet.common.dto.DriftMonitorReportDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.BatchRefundService;
import com.aicabinet.trade.service.DriftMonitorService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 漂移监控只读报表 + 批量退款通道（V611）。
 * 报表权限复用争议工单 ops:dispute（与争议 SLA 报表同级）；批量退款复用
 * 单笔运营退款 ops:order:refund（服务层再次校验权限与设备范围）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class AdminDriftMonitorController {

    private final DriftMonitorService driftMonitorService;
    private final BatchRefundService batchRefundService;

    public AdminDriftMonitorController(DriftMonitorService driftMonitorService,
                                       BatchRefundService batchRefundService) {
        this.driftMonitorService = driftMonitorService;
        this.batchRefundService = batchRefundService;
    }

    @RequiresPermissions("ops:dispute")
    @GetMapping("/drift-monitor-report")
    public ApiResponse<DriftMonitorReportDto> driftReport(
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(required = false) String deviceId) {
        return ApiResponse.ok(driftMonitorService.report(days, deviceId));
    }

    @RequiresPermissions("ops:order:refund")
    @PostMapping("/batch-refunds/preview")
    public ApiResponse<BatchRefundResultDto> previewBatchRefund(
            HttpServletRequest request, @Valid @RequestBody BatchRefundRequest body) {
        return ApiResponse.ok(batchRefundService.preview(operatorId(request), body));
    }

    @RequiresPermissions("ops:order:refund")
    @PostMapping("/batch-refunds")
    public ApiResponse<BatchRefundResultDto> createBatchRefund(
            HttpServletRequest request, @Valid @RequestBody BatchRefundRequest body) {
        return ApiResponse.ok(batchRefundService.create(operatorId(request), body));
    }

    @RequiresPermissions("ops:order:refund")
    @PostMapping("/batch-refunds/{batchId}/execute")
    public ApiResponse<BatchRefundResultDto> executeBatchRefund(
            HttpServletRequest request, @PathVariable String batchId) {
        return ApiResponse.ok(batchRefundService.execute(operatorId(request), batchId));
    }

    @RequiresPermissions("ops:order:refund")
    @GetMapping("/batch-refunds/{batchId}")
    public ApiResponse<BatchRefundResultDto> getBatchRefund(
            HttpServletRequest request, @PathVariable String batchId) {
        return ApiResponse.ok(batchRefundService.get(operatorId(request), batchId));
    }

    private Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.BatchRefundRequest;
import com.aicabinet.common.dto.BatchRefundResultDto;
import com.aicabinet.common.dto.DriftMonitorReportDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.BatchRefundService;
import com.aicabinet.trade.service.DriftMonitorService;
import com.aicabinet.trade.service.MerchantScopeService;
import com.aicabinet.trade.support.ApiMessages;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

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
    private final MerchantScopeService merchantScopeService;
    private final AdminAuditService auditService;

    public AdminDriftMonitorController(DriftMonitorService driftMonitorService,
                                       BatchRefundService batchRefundService,
                                       MerchantScopeService merchantScopeService,
                                       AdminAuditService auditService) {
        this.driftMonitorService = driftMonitorService;
        this.batchRefundService = batchRefundService;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
    }

    @RequiresPermissions("ops:dispute")
    @GetMapping("/drift-monitor-report")
    public ApiResponse<DriftMonitorReportDto> driftReport(
            HttpServletRequest request,
            @RequestParam(defaultValue = "7") int days,
            @RequestParam(required = false) String deviceId) {
        // R4：查询串 deviceId 拦截器看不见，控制器显式过数据范围闸。
        // 🔴 requireDeviceFilter 对空参是放行语义（列表类端点靠 pushdown 收窄），
        //    而本报表 report(days, null) 是**全量**口径、无集合下推——空参若直接
        //    放行，非全局运营不带 deviceId 即可看全部柜机（scope 漏洞）。故空参
        //    只许全局（显式 admin）账号，非全局必须指名一台范围内柜机，否则 403。
        Long operatorId = operatorId(request);
        if (deviceId == null || deviceId.isBlank()) {
            if (!merchantScopeService.isGlobalScope(operatorId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
            }
        } else {
            merchantScopeService.requireDeviceFilter(operatorId, deviceId);
        }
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
        Long operatorId = operatorId(request);
        BatchRefundResultDto result = batchRefundService.create(operatorId, body);
        // MA-082：批量退款建批属动钱写动作，控制器层留批次级审计（逐单退款审计在 DisputeService 链内）
        auditService.appendLog(operatorId, "BATCH_REFUND_CREATE", "BATCH_REFUND",
                result.batchId(), "deviceId=" + result.deviceId() + ",orders=" + result.totalOrders()
                        + ",totalCents=" + result.totalAmountCents() + ",status=" + result.status()
                        + ",responsibility=" + result.responsibilityParty()
                        + ",reasonCode=" + result.reasonCode()
                        + ",restoreInventory=" + result.restoreInventory());
        return ApiResponse.ok(result);
    }

    @RequiresPermissions("ops:order:refund")
    @PostMapping("/batch-refunds/{batchId}/execute")
    public ApiResponse<BatchRefundResultDto> executeBatchRefund(
            HttpServletRequest request, @PathVariable String batchId) {
        Long operatorId = operatorId(request);
        BatchRefundResultDto result = batchRefundService.execute(operatorId, batchId);
        auditService.appendLog(operatorId, "BATCH_REFUND_EXECUTE", "BATCH_REFUND", batchId,
                "success=" + result.successCount() + ",failure=" + result.failureCount()
                        + ",refundedCents=" + result.refundedCents() + ",status=" + result.status()
                        + ",responsibility=" + result.responsibilityParty()
                        + ",reasonCode=" + result.reasonCode()
                        + ",restoreInventory=" + result.restoreInventory());
        return ApiResponse.ok(result);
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

package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.CompensationPolicyDto;
import com.aicabinet.common.dto.DisputeSlaReportDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import jakarta.servlet.http.HttpServletRequest;
import com.aicabinet.trade.service.CompensationPolicyService;
import com.aicabinet.trade.service.DisputeSlaReportService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 争议 SLA 报表 + 客服赔付标准表只读接口（第二轮审查 #10）。
 * 权限复用争议工单既有 ops:dispute（与 DisputeController 列表同级），不新增权限点。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class AdminDisputeSlaReportController {

    private final DisputeSlaReportService disputeSlaReportService;
    private final CompensationPolicyService compensationPolicyService;

    public AdminDisputeSlaReportController(DisputeSlaReportService disputeSlaReportService,
                                           CompensationPolicyService compensationPolicyService) {
        this.disputeSlaReportService = disputeSlaReportService;
        this.compensationPolicyService = compensationPolicyService;
    }

    @RequiresPermissions("ops:dispute")
    @GetMapping("/dispute-sla-report")
    public ApiResponse<DisputeSlaReportDto> disputeSlaReport(
            HttpServletRequest request,
            @RequestParam(defaultValue = "30") int days) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(disputeSlaReportService.report(operatorId, days));
    }

    @RequiresPermissions(value = {"ops:dispute", "ops:finance:view"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/compensation-policy")
    public ApiResponse<CompensationPolicyDto> compensationPolicy() {
        return ApiResponse.ok(compensationPolicyService.snapshot());
    }
}

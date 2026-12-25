package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.dto.SettlementBillAdjustmentDtos;
import com.aicabinet.trade.service.MerchantSettlementBillAdjustmentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** MA-487：CONFIRMED 月结调整单查询、申请与审批。 */
@RestController
@RequestMapping("/api/v2/ops/admin/settlement-bills/{billNo}/adjustments")
public class SettlementBillAdjustmentController {
    private final MerchantSettlementBillAdjustmentService service;

    public SettlementBillAdjustmentController(MerchantSettlementBillAdjustmentService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermissions("ops:merchant-withdraw:list")
    public ApiResponse<SettlementBillAdjustmentDtos.Summary> summary(HttpServletRequest request,
                                                                     @PathVariable String billNo) {
        return ApiResponse.ok(service.summary(operator(request), billNo));
    }

    @PostMapping
    @RequiresPermissions("ops:merchant-withdraw:review")
    public ApiResponse<SettlementBillAdjustmentDtos.Item> create(HttpServletRequest request,
            @PathVariable String billNo,
            @Valid @RequestBody SettlementBillAdjustmentDtos.CreateRequest body) {
        if (!billNo.equals(body.billNo())) {
            return ApiResponse.ok(service.create(operator(request), new SettlementBillAdjustmentDtos.CreateRequest(
                    billNo, body.idempotencyKey(), body.sourceType(), body.sourceId(),
                    body.grossDeltaCents(), body.platformDeltaCents(), body.merchantDeltaCents(),
                    body.reason(), body.remark())));
        }
        return ApiResponse.ok(service.create(operator(request), body));
    }

    @PostMapping("/{adjustmentId}/review")
    @RequiresPermissions("ops:merchant-withdraw:review")
    public ApiResponse<SettlementBillAdjustmentDtos.Item> review(HttpServletRequest request,
            @PathVariable String billNo, @PathVariable Long adjustmentId,
            @Valid @RequestBody SettlementBillAdjustmentDtos.ReviewRequest body) {
        return ApiResponse.ok(service.review(operator(request), adjustmentId, billNo,
                Boolean.TRUE.equals(body.approve()), body.remark()));
    }

    /** 取消待审批人工调整单；body {reason} 必填，理由进审计。 */
    @PostMapping("/{adjustmentId}/cancel")
    @RequiresPermissions("ops:merchant-withdraw:review")
    public ApiResponse<SettlementBillAdjustmentDtos.Item> cancel(HttpServletRequest request,
            @PathVariable String billNo, @PathVariable Long adjustmentId,
            @RequestBody(required = false) java.util.Map<String, Object> body) {
        String reason = body != null && body.get("reason") != null
                ? String.valueOf(body.get("reason")).trim() : null;
        if (reason == null || reason.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "取消理由不能为空");
        }
        return ApiResponse.ok(service.cancel(operator(request), adjustmentId, billNo, reason));
    }

    private Long operator(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.LineWithdrawRequestDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.RemarkOnlyRequest;
import com.aicabinet.common.dto.WithdrawReviewRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.LineWithdrawService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v2/ops/admin/line-withdraws")
public class LineWithdrawController {

    private final LineWithdrawService lineWithdrawService;

    public LineWithdrawController(LineWithdrawService lineWithdrawService) {
        this.lineWithdrawService = lineWithdrawService;
    }

    @RequiresPermissions(value = {"ops:line-manager:list", "ops:line-withdraw:review", "ops:finance:view"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/payout-mode")
    public ApiResponse<Map<String, Object>> payoutMode(HttpServletRequest request) {
        return ApiResponse.ok(lineWithdrawService.payoutMode(operator(request)));
    }

    @RequiresPermissions(value = {"ops:line-manager:list", "ops:line-withdraw:review", "ops:finance:view"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping
    public ApiResponse<PageResult<LineWithdrawRequestDto>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long managerId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(lineWithdrawService.list(operator(request), status, managerId, keyword, page, size)); 
    }

    @RequiresPermissions("ops:line-withdraw:review")
    @PostMapping("/{requestId}/review")
    public ApiResponse<LineWithdrawRequestDto> review(
            HttpServletRequest request, @PathVariable long requestId,
            @Valid @RequestBody WithdrawReviewRequest body) {
        return ApiResponse.ok(lineWithdrawService.review(
                operator(request), requestId, body.approve(), body.remark()));
    }

    @RequiresPermissions("ops:line-withdraw:review")
    @PostMapping("/{requestId}/payout")
    public ApiResponse<LineWithdrawRequestDto> payout(HttpServletRequest request, @PathVariable long requestId) {
        return ApiResponse.ok(lineWithdrawService.payout(operator(request), requestId));
    }

    @RequiresPermissions("ops:line-withdraw:review")
    @PostMapping("/{requestId}/cancel")
    public ApiResponse<LineWithdrawRequestDto> cancel(
            HttpServletRequest request, @PathVariable long requestId,
            @RequestBody(required = false) @Valid RemarkOnlyRequest body) {
        return ApiResponse.ok(lineWithdrawService.cancelFailed(operator(request), requestId, body == null ? null : body.remark()));
    }

    private Long operator(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

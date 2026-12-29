package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.MerchantPaymentOnboardingDto;
import com.aicabinet.common.dto.UpsertMerchantOnboardingRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.MerchantOnboardingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/v2/ops/admin/merchant-onboarding")
public class MerchantOnboardingController {

    private final MerchantOnboardingService onboardingService;

    public MerchantOnboardingController(MerchantOnboardingService onboardingService) {
        this.onboardingService = onboardingService;
    }

    /**
     * 带 page/size 时返回 {items,total} 服务端分页（工作台计数与进件页同口径）；
     * 不带分页参数时兼容旧数组响应。onboardingId 为深链精确过滤，仍受数据范围约束。
     */
    @RequiresPermissions("ops:merchant:onboard:list")
    @GetMapping
    public ApiResponse<Object> list(
            HttpServletRequest request,
            @RequestParam(required = false) String merchantId,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long onboardingId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        if (page == null && size == null && (keyword == null || keyword.isBlank())) {
            return ApiResponse.ok(
                    onboardingService.list(operatorId(request), merchantId, channel, status, onboardingId));
        }
        return ApiResponse.ok(onboardingService.listPage(operatorId(request), merchantId, channel, status,
                onboardingId, keyword, page == null ? 0 : page, size == null ? 20 : size)); 
    }

    @RequiresPermissions("ops:merchant:onboard:list")
    @GetMapping("/live-hints")
    public ApiResponse<Map<String, Object>> liveHints() {
        return ApiResponse.ok(onboardingService.liveHints());
    }

    @RequiresPermissions("ops:merchant:onboard:edit")
    @PostMapping
    public ApiResponse<MerchantPaymentOnboardingDto> create(
            HttpServletRequest request,
            @Valid @RequestBody UpsertMerchantOnboardingRequest body) {
        return ApiResponse.ok(onboardingService.upsert(operatorId(request), null, body));
    }

    @RequiresPermissions("ops:merchant:onboard:edit")
    @PutMapping("/{onboardingId}")
    public ApiResponse<MerchantPaymentOnboardingDto> update(
            HttpServletRequest request,
            @PathVariable Long onboardingId,
            @Valid @RequestBody UpsertMerchantOnboardingRequest body) {
        return ApiResponse.ok(onboardingService.upsert(operatorId(request), onboardingId, body));
    }

    @RequiresPermissions(value = {"ops:merchant:onboard:list", "ops:merchant:onboard:edit"},
            logical = RequiresPermissions.Logical.OR)
    @PostMapping("/{onboardingId}/review")
    public ApiResponse<MerchantPaymentOnboardingDto> review(
            HttpServletRequest request,
            @PathVariable Long onboardingId,
            @RequestBody Map<String, Object> body) {
        // approve 必须显式布尔：旧解析把缺失/写错一律当 false，等于误驳回。
        Object approveValue = body == null ? null : body.get("approve");
        if (!(approveValue instanceof Boolean approve)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "approve 须为布尔值 true/false");
        }
        String remark = stringField(body, "remark");
        Object selfConfirmedValue = body.get("selfReviewConfirmed");
        if (selfConfirmedValue != null && !(selfConfirmedValue instanceof Boolean)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "selfReviewConfirmed 须为布尔值");
        }
        boolean selfReviewConfirmed = Boolean.TRUE.equals(selfConfirmedValue);
        String selfReviewReason = stringField(body, "selfReviewReason");
        return ApiResponse.ok(onboardingService.review(operatorId(request), onboardingId, approve, remark,
                selfReviewConfirmed, selfReviewReason));
    }

    private static String stringField(Map<String, Object> body, String field) {
        Object value = body == null ? null : body.get(field);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 须为字符串");
        }
        if (text.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 最多 500 字");
        }
        return text;
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.CouponService;
import com.aicabinet.trade.service.MarketingLineScopeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v2/coupons")
public class CouponController {

    private final CouponService couponService;
    private final MarketingLineScopeService lineScopeService;

    public CouponController(CouponService couponService, MarketingLineScopeService lineScopeService) {
        this.couponService = couponService;
        this.lineScopeService = lineScopeService;
    }

    @GetMapping
    public ApiResponse<List<CouponDto>> listMyCoupons(
            HttpServletRequest request,
            @RequestParam(required = false) String status) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(couponService.listUserCoupons(userId, status));
    }

    @GetMapping("/count")
    public ApiResponse<Long> countAvailable(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(couponService.countAvailable(userId));
    }

    @PostMapping("/use")
    public ApiResponse<CouponDto> useCoupon(
            HttpServletRequest request,
            @RequestParam Long couponId,
            @RequestParam String orderId,
            @RequestParam(required = false) String deviceId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(couponService.useCoupon(userId, couponId, orderId, deviceId));
    }

    @RequiresPermissions("ops:coupon:list")
    @GetMapping("/definitions")
    public ApiResponse<PageResult<CouponDefinitionDto>> listDefinitions(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(couponService.listDefinitionsPage(q, status, page, size));
    }

    /** 券范围线长下拉（精简字段；不要求 ops:line-manager:list / 财务权限）。 */
    @RequiresPermissions("ops:coupon:list")
    @GetMapping("/definitions/line-managers")
    public ApiResponse<List<LineManagerOptionDto>> lineManagerOptions(
            @RequestParam(name = "keyword", required = false) String keyword) {
        return ApiResponse.ok(lineScopeService.listOptions(keyword));
    }

    @RequiresPermissions(value = {"ops:coupon:create", "ops:coupon:import"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/definitions")
    public ApiResponse<CouponDefinitionDto> createDefinition(
            HttpServletRequest request,
            @Valid @RequestBody CreateCouponRequest body) {
        return ApiResponse.ok(couponService.createDefinition(operatorId(request), body));
    }

    @RequiresPermissions("ops:coupon:edit")
    @PutMapping("/definitions/{id}")
    public ApiResponse<CouponDefinitionDto> updateDefinition(
            HttpServletRequest request,
            @PathVariable("id") Long id,
            @Valid @RequestBody UpdateCouponRequest body) {
        return ApiResponse.ok(couponService.updateDefinition(operatorId(request), id, body));
    }

    @RequiresPermissions("ops:coupon:edit")
    @PutMapping("/definitions/{id}/status")
    public ApiResponse<CouponDefinitionDto> setDefinitionStatus(
            HttpServletRequest request,
            @PathVariable("id") Long id,
            @RequestParam("status") String status) {
        return ApiResponse.ok(couponService.setDefinitionStatus(operatorId(request), id, status));
    }

    @RequiresPermissions(value = {"ops:coupon:create", "ops:coupon:issue"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/issue")
    public ApiResponse<CouponDto> issue(
            HttpServletRequest request,
            @Valid @RequestBody IssueCouponRequest body) {
        return ApiResponse.ok(couponService.issueToUser(operatorId(request), body.userId(), body.couponDefId()));
    }

    @RequiresPermissions(value = {"ops:coupon:create", "ops:coupon:issue"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/batch-issue")
    public ApiResponse<List<CouponDto>> batchIssue(
            HttpServletRequest request,
            @Valid @RequestBody BatchIssueCouponRequest body) {
        return ApiResponse.ok(couponService.batchIssue(operatorId(request), body.couponDefId(), body.userIds()));
    }
    @RequiresPermissions(value = {"ops:coupon:create", "ops:coupon:issue"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/user-coupons/{couponId}/revoke")
    public ApiResponse<CouponDto> revokeIssuedCoupon(
            HttpServletRequest request,
            @PathVariable Long couponId,
            @org.springframework.web.bind.annotation.RequestBody(required = false)
            java.util.Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        return ApiResponse.ok(couponService.revokeIssuedCoupon(operatorId(request), couponId, reason));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

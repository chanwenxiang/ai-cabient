package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.MerchantGovernanceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V608 商户治理运营入口（最小）：资质审核 + 退出四步清算。
 * 写操作权限 {@code ops:merchant:governance:edit}（V610 已 seed 并授持 ops:merchant:list 的非只读角色）。
 * 团队停用步另需操作人具备既有 {@code ops:rbac:assign:disable}（停用入口自身校验）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin/merchant-governance")
public class MerchantGovernanceController {

    private final MerchantGovernanceService governanceService;

    public MerchantGovernanceController(MerchantGovernanceService governanceService) {
        this.governanceService = governanceService;
    }

    @RequiresPermissions(value = {"ops:merchant:list", "ops:merchant:onboard:list",
            "ops:merchant:governance:edit"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/{merchantId}")
    public ApiResponse<MerchantGovernanceService.GovernanceView> get(
            HttpServletRequest request, @PathVariable String merchantId) {
        return ApiResponse.ok(governanceService.get(operatorId(request), merchantId));
    }

    /** body: {"approve": true} 或 {"approve": false, "rejectReason": "..."} */
    @RequiresPermissions("ops:merchant:governance:edit")
    @PostMapping("/{merchantId}/qualification/review")
    public ApiResponse<MerchantGovernanceService.GovernanceView> reviewQualification(
            HttpServletRequest request, @PathVariable String merchantId,
            @RequestBody(required = false) Map<String, Object> body) {
        // approve 缺省/非法此前当驳回：漏传字段就把商户资质驳掉。必须显式 true/false。
        Object approveRaw = body == null ? null : body.get("approve");
        boolean approve;
        if (Boolean.TRUE.equals(approveRaw) || "true".equalsIgnoreCase(String.valueOf(approveRaw))) {
            approve = true;
        } else if (Boolean.FALSE.equals(approveRaw)
                || "false".equalsIgnoreCase(String.valueOf(approveRaw))) {
            approve = false;
        } else {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "approve 必填且须为 true（通过）或 false（驳回）");
        }
        Object reason = body == null ? null
                : (body.get("rejectReason") != null ? body.get("rejectReason") : body.get("reason"));
        return ApiResponse.ok(governanceService.reviewQualification(
                operatorId(request), merchantId, approve,
                reason == null ? null : String.valueOf(reason)));
    }

    @RequiresPermissions("ops:merchant:governance:edit")
    @PostMapping("/{merchantId}/exit/freeze")
    public ApiResponse<MerchantGovernanceService.GovernanceView> freeze(
            HttpServletRequest request, @PathVariable String merchantId) {
        return ApiResponse.ok(governanceService.freezeForExit(operatorId(request), merchantId));
    }

    @RequiresPermissions("ops:merchant:governance:edit")
    @PostMapping("/{merchantId}/exit/observe")
    public ApiResponse<MerchantGovernanceService.GovernanceView> observe(
            HttpServletRequest request, @PathVariable String merchantId) {
        return ApiResponse.ok(governanceService.beginObservation(operatorId(request), merchantId));
    }

    @RequiresPermissions("ops:merchant:governance:edit")
    @PostMapping("/{merchantId}/exit/settle")
    public ApiResponse<MerchantGovernanceService.GovernanceView> settle(
            HttpServletRequest request, @PathVariable String merchantId) {
        return ApiResponse.ok(governanceService.settleExit(operatorId(request), merchantId));
    }

    @RequiresPermissions("ops:merchant:governance:edit")
    @PostMapping("/{merchantId}/exit/disable-team")
    public ApiResponse<MerchantGovernanceService.GovernanceView> disableTeam(
            HttpServletRequest request, @PathVariable String merchantId) {
        return ApiResponse.ok(governanceService.disableTeamForExit(operatorId(request), merchantId));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.service.MerchantSettlementBillService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户端月度结算单确认 / 异议（2026-12-30 拍板）。
 *
 * <p>口径：仅商户管理员（merchant/merchant_admin）可确认或提出异议，
 * 财务/店长/店员/客服只读；确认与运营端共用同一状态机（金额二次确认 + CAS +
 * 账期结束守卫 + 审计）；异议进运营异常/争议处置队列带结算单引用，
 * 不自动改账、不改结算单状态，差异由运营核对后走月结调整单。
 * 权限码复用 {@code merchant:settlements:view}（不新增权限种子），
 * 管理员角色与商户 scope 在 service 层复核。</p>
 */
@Tag(name = "商户月度结算单确认/异议")
@RestController
@RequestMapping("/api/v2/merchant/settlements/monthly-bills")
public class MerchantSettlementBillController {

    private final MerchantSettlementBillService settlementBillService;

    public MerchantSettlementBillController(MerchantSettlementBillService settlementBillService) {
        this.settlementBillService = settlementBillService;
    }

    /** 确认请求：回传页面看到的商户分成合计（分），与库里不一致返回 409 让人重看。 */
    public record ConfirmRequest(@NotNull(message = "缺少二次确认金额") Long expectedMerchantCents) {
    }

    /** 异议请求：理由必填，最长 500 字。 */
    public record ObjectionRequest(
            @NotBlank(message = "异议理由不能为空") @Size(max = 500, message = "异议理由不能超过 500 字")
            String reason) {
    }

    @Operation(summary = "商户管理员确认月结单（PENDING→CONFIRMED，金额二次确认，幂等）")
    @RequiresPermissions("merchant:settlements:view")
    @PostMapping("/{billNo}/confirm")
    public ApiResponse<MerchantSettlementBill> confirm(HttpServletRequest request,
                                                       @PathVariable String billNo,
                                                       @Valid @RequestBody ConfirmRequest body) {
        return ApiResponse.ok(settlementBillService.confirmByMerchantAdmin(
                userId(request), billNo, body.expectedMerchantCents()));
    }

    @Operation(summary = "商户管理员提出结算异议（进争议队列，不自动改账，幂等）")
    @RequiresPermissions("merchant:settlements:view")
    @PostMapping("/{billNo}/objection")
    public ApiResponse<MerchantSettlementBillService.ObjectionResult> objection(
            HttpServletRequest request, @PathVariable String billNo,
            @Valid @RequestBody ObjectionRequest body) {
        return ApiResponse.ok(settlementBillService.objectByMerchantAdmin(
                userId(request), billNo, body.reason()));
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

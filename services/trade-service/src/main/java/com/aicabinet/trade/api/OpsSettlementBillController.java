package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.dto.SettlementBillAdjustmentDtos;
import com.aicabinet.trade.service.MerchantSettlementBillAdjustmentService;
import com.aicabinet.trade.service.MerchantSettlementBillService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * ops 端商户月结单查询 / 确认。
 *
 * <p>调整单页原为手输月结单号，易错；本端点提供 CONFIRMED 月结单候选供下拉选择
 * （账期倒序限 20 条，billNo/merchantId 模糊，scope 与 summary 查询同口径）。</p>
 *
 * <p>审计 §10#63：确认（PENDING → CONFIRMED）此前全仓无写入点，导致调整单链路不可达；
 * 补 {@code POST /{billNo}/confirm}（金额二次确认 + 状态 CAS + 审计，见
 * {@link MerchantSettlementBillService#confirm}）。</p>
 */
@Tag(name = "Ops 商户月结单")
@RestController
@RequestMapping("/api/v2/ops/admin/merchant-settlement-bills")
public class OpsSettlementBillController {
    private final MerchantSettlementBillAdjustmentService adjustmentService;
    private final MerchantSettlementBillService settlementBillService;

    public OpsSettlementBillController(MerchantSettlementBillAdjustmentService adjustmentService,
                                       MerchantSettlementBillService settlementBillService) {
        this.adjustmentService = adjustmentService;
        this.settlementBillService = settlementBillService;
    }

    @Operation(summary = "CONFIRMED 月结单候选（调整单查询下拉）")
    @GetMapping
    @RequiresPermissions("ops:merchant-withdraw:list")
    public ApiResponse<List<SettlementBillAdjustmentDtos.Candidate>> candidates(
            HttpServletRequest request, @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(adjustmentService.candidates(operatorId(request), keyword));
    }

    @Operation(summary = "确认月结单（PENDING→CONFIRMED，金额二次确认）")
    @PostMapping("/{billNo}/confirm")
    @RequiresPermissions("ops:merchant-withdraw:review")
    public ApiResponse<com.aicabinet.trade.domain.MerchantSettlementBill> confirm(
            HttpServletRequest request,
            @PathVariable String billNo,
            @RequestParam Long expectedMerchantCents) {
        return ApiResponse.ok(settlementBillService.confirm(
                operatorId(request), billNo, expectedMerchantCents));
    }

    @Operation(summary = "作废月结单（仅待确认，理由必填）")
    @PostMapping("/{billNo}/void")
    @RequiresPermissions("ops:merchant-withdraw:review")
    public ApiResponse<com.aicabinet.trade.domain.MerchantSettlementBill> voidBill(
            HttpServletRequest request,
            @PathVariable String billNo,
            @org.springframework.web.bind.annotation.RequestBody(required = false)
            java.util.Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        return ApiResponse.ok(settlementBillService.voidBill(operatorId(request), billNo, reason));
    }

    private Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

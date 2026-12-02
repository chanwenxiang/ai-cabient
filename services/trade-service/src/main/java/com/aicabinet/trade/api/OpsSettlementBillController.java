package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.dto.SettlementBillAdjustmentDtos;
import com.aicabinet.trade.service.MerchantSettlementBillAdjustmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * ops 端商户月结单查询。
 *
 * <p>调整单页原为手输月结单号，易错；本端点提供 CONFIRMED 月结单候选供下拉选择
 * （账期倒序限 20 条，billNo/merchantId 模糊，scope 与 summary 查询同口径）。</p>
 */
@Tag(name = "Ops 商户月结单")
@RestController
@RequestMapping("/api/v2/ops/admin/merchant-settlement-bills")
public class OpsSettlementBillController {
    private final MerchantSettlementBillAdjustmentService adjustmentService;

    public OpsSettlementBillController(MerchantSettlementBillAdjustmentService adjustmentService) {
        this.adjustmentService = adjustmentService;
    }

    @Operation(summary = "CONFIRMED 月结单候选（调整单查询下拉）")
    @GetMapping
    @RequiresPermissions("ops:merchant-withdraw:list")
    public ApiResponse<List<SettlementBillAdjustmentDtos.Candidate>> candidates(
            HttpServletRequest request, @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(adjustmentService.candidates(operatorId(request), keyword));
    }

    private Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

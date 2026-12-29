package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.InventoryLossRateRowDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import jakarta.servlet.http.HttpServletRequest;
import com.aicabinet.trade.service.InventoryLossRateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 货损率只读报表（按柜/人/月）。权限与待索赔台账同码 {@code ops:replenishment:edit}，
 * 避免「能看台账页但报表 403」的配对错位。只读，不改账。
 */
@Tag(name = "Ops 货损率报表")
@RestController
@RequestMapping("/api/v2/ops/admin")
public class InventoryLossRateController {

    private final InventoryLossRateService lossRateService;

    public InventoryLossRateController(InventoryLossRateService lossRateService) {
        this.lossRateService = lossRateService;
    }

    @Operation(summary = "货损率报表（报损成本/销售出库成本，按柜或按报损操作人，月维度）")
    @RequiresPermissions("ops:replenishment:edit")
    @GetMapping("/inventory/write-off/loss-rate")
    public ApiResponse<List<InventoryLossRateRowDto>> lossRate(
            HttpServletRequest request,
            @RequestParam(required = false) String month,
            @RequestParam(required = false) String groupBy) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(lossRateService.monthlyLossRate(operatorId, month, groupBy));
    }
}

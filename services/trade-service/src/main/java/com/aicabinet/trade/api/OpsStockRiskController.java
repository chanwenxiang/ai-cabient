package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.DashboardRankingsDto;
import com.aicabinet.common.dto.RiskCabinetPageDto;
import com.aicabinet.common.dto.SlowMoverConfigDto;
import com.aicabinet.common.dto.SlowMoverConfigUpdateRequest;
import com.aicabinet.common.dto.SlowMoverPageDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.CompetitiveGapService;
import com.aicabinet.trade.service.OpsStockRiskService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运营后台滞销/风险货柜视图 + 首页排行榜（CB-110）。
 * 排行榜与销售报表同口径（复用 {@link CompetitiveGapService} 同一分组 SQL）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsStockRiskController {

    private final OpsStockRiskService stockRiskService;
    private final CompetitiveGapService competitiveGapService;

    public OpsStockRiskController(OpsStockRiskService stockRiskService,
                                  CompetitiveGapService competitiveGapService) {
        this.stockRiskService = stockRiskService;
        this.competitiveGapService = competitiveGapService;
    }

    @RequiresPermissions("ops:stock-health:list")
    @GetMapping("/reports/slow-mover-config")
    public ApiResponse<SlowMoverConfigDto> slowMoverConfig() {
        return ApiResponse.ok(stockRiskService.slowMoverConfig());
    }

    @RequiresPermissions("ops:config:edit")
    @PutMapping("/reports/slow-mover-config")
    public ApiResponse<SlowMoverConfigDto> updateSlowMoverConfig(
            HttpServletRequest request, @RequestBody SlowMoverConfigUpdateRequest body) {
        return ApiResponse.ok(stockRiskService.updateSlowMoverConfig(operatorId(request), body));
    }

    @RequiresPermissions("ops:stock-health:list")
    @GetMapping("/reports/slow-movers")
    public ApiResponse<SlowMoverPageDto> slowMovers(
            HttpServletRequest request,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(stockRiskService.slowMovers(
                operatorId(request), keyword, deviceId, merchantId, page, size));
    }

    @RequiresPermissions("ops:stock-health:list")
    @GetMapping("/reports/cabinet-risk")
    public ApiResponse<RiskCabinetPageDto> riskCabinets(
            HttpServletRequest request,
            @RequestParam(name = "flag", required = false) String flag,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(stockRiskService.riskCabinets(
                operatorId(request), flag, keyword, merchantId, deviceId, page, size));
    }

    @RequiresPermissions(value = {"ops:dashboard:view", "ops:sales-report:list",
            "ops:analytics:view", "ops:finance:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/dashboard/rankings")
    public ApiResponse<DashboardRankingsDto> dashboardRankings(
            HttpServletRequest request,
            @RequestParam(name = "days", defaultValue = "7") int days,
            @RequestParam(name = "limit", defaultValue = "5") int limit) {
        return ApiResponse.ok(competitiveGapService.dashboardRankings(operatorId(request), days, limit));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

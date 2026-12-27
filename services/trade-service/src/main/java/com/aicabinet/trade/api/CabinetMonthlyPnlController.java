package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.CabinetMonthlyPnlDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.CabinetMonthlyPnlService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 单柜月度 P&amp;L 只读报表（admin，2026-12-24）。复用财务查看权限 ops:finance:view，
 * 数据范围走 MerchantScopeService（受限账号只看范围内柜机）。month=YYYY-MM，
 * 缺省为最近完整月（Asia/Shanghai）；口径与缺项见 CabinetMonthlyPnlDto。
 */
@RestController
@RequestMapping("/api/v2/ops/admin/finance/cabinet-monthly-pnl")
public class CabinetMonthlyPnlController {

    private final CabinetMonthlyPnlService pnlService;

    public CabinetMonthlyPnlController(CabinetMonthlyPnlService pnlService) {
        this.pnlService = pnlService;
    }

    /**
     * 列表：P&amp;L 升序（最差在前），size 上限 200。
     *
     * <p>⚠️ 分页基数例外：{@code page} <b>从 1 开始（1-based）</b>，与全仓主流
     * 0-based 不同；{@code page<=0} 按第 1 页。勿按主流口径传 0 期望第一页
     * 之外的语义，也勿改语义（存量契约）。例外清单见 PageResult 类注释。
     */
    @RequiresPermissions("ops:finance:view")
    @GetMapping
    public ApiResponse<PageResult<CabinetMonthlyPnlDto>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String month,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(pnlService.list(operatorId(request), month, page, size));
    }

    @RequiresPermissions("ops:finance:view")
    @GetMapping("/{deviceId}")
    public ApiResponse<CabinetMonthlyPnlDto> single(
            HttpServletRequest request,
            @PathVariable String deviceId,
            @RequestParam(required = false) String month) {
        return ApiResponse.ok(pnlService.single(operatorId(request), deviceId, month));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

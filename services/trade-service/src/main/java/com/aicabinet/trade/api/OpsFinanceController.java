package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.OpsFinanceAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * 对账 / 财务看板 / SLA（从 {@link OpsCommercialController} 按域抽出；URL 不变）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsFinanceController {

    private final OpsFinanceAdminService financeAdminService;

    private final AdminAuditService auditService;

    public OpsFinanceController(OpsFinanceAdminService financeAdminService, AdminAuditService auditService) {
        this.financeAdminService = financeAdminService;
        this.auditService = auditService;
    }

    // --- 对账 ---
    @RequiresPermissions("ops:reconciliation:list")
    @GetMapping("/reconciliation")
    public ApiResponse<List<PaymentReconciliationDto>> reconciliation(
            HttpServletRequest request,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String channel) {
        return ApiResponse.ok(financeAdminService.listReconciliation(operatorId(request), from, to, channel));
    }

    @RequiresPermissions("ops:reconciliation:run")
    @PostMapping("/reconciliation/run")
    public ApiResponse<PaymentReconciliationDto> runReconciliation(
            HttpServletRequest request,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "WECHAT") String channel) {
        Long operatorId = operatorId(request);
        PaymentReconciliationDto recon = financeAdminService.runReconciliation(operatorId, date, channel);
        auditService.appendLog(operatorId, "RECON_RUN_MANUAL", "PAYMENT_RECONCILIATION",
                recon == null ? null : String.valueOf(recon.reconId()),
                "日期=" + date + " 渠道=" + channel + " 状态=" + (recon == null ? "无返回" : recon.status()));
        return ApiResponse.ok(recon);
    }

    public record ReconRunAllItem(String channel, boolean ok, String message,
                                  PaymentReconciliationDto result) {}

    /**
     * 一键跑全部渠道（B14）：固定真实渠道 WECHAT/ALIPAY（MOCK 是聚合口径不单跑），
     * 逐渠道走单条 run（权限/日锁/重跑原地更新幂等与单条一致），一渠道失败不连坐，
     * 逐渠道回结果。日期由前端默认昨天传入，服务端不猜日期。
     */
    @RequiresPermissions("ops:reconciliation:run")
    @PostMapping("/reconciliation/run-all")
    public ApiResponse<List<ReconRunAllItem>> runAllReconciliation(
            HttpServletRequest request,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        Long operatorId = operatorId(request);
        List<ReconRunAllItem> results = new java.util.ArrayList<>();
        for (String channel : List.of("WECHAT", "ALIPAY")) {
            try {
                PaymentReconciliationDto recon =
                        financeAdminService.runReconciliation(operatorId, date, channel);
                auditService.appendLog(operatorId, "RECON_RUN_MANUAL", "PAYMENT_RECONCILIATION",
                        recon == null ? null : String.valueOf(recon.reconId()),
                        "日期=" + date + " 渠道=" + channel + " 状态="
                                + (recon == null ? "无返回" : recon.status()) + "（一键全部）");
                results.add(new ReconRunAllItem(channel, true, "已执行", recon));
            } catch (org.springframework.web.server.ResponseStatusException e) {
                results.add(new ReconRunAllItem(channel, false,
                        e.getReason() == null ? "执行失败" : e.getReason(), null));
            }
        }
        return ApiResponse.ok(results);
    }

    @RequiresPermissions("ops:reconciliation:list")
    @GetMapping("/reconciliation/{reconId}")
    public ApiResponse<PaymentReconciliationDetailDto> reconciliationDetail(
            HttpServletRequest request,
            @PathVariable Long reconId) {
        return ApiResponse.ok(financeAdminService.getReconciliationDetail(operatorId(request), reconId));
    }

    @RequiresPermissions("ops:finance:view")
    @GetMapping("/finance/stats")
    public ApiResponse<FinanceStatsDto> financeStats(HttpServletRequest request) {
        return ApiResponse.ok(financeAdminService.financeStats(operatorId(request)));
    }

    @RequiresPermissions("ops:finance:view")
    @GetMapping("/finance/report")
    public ApiResponse<FinanceReportDto> financeReport(
            HttpServletRequest request,
            @RequestParam(defaultValue = "7") int days) {
        return ApiResponse.ok(financeAdminService.financeReport(operatorId(request), days));
    }

    // --- SLA ---
    @RequiresPermissions("ops:sla")
    @GetMapping("/sla")
    public ApiResponse<SlaMetricsDto> sla(HttpServletRequest request) {
        return ApiResponse.ok(financeAdminService.sla(operatorId(request)));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

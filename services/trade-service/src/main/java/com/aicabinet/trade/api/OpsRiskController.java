package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.OpsRiskAdminService;
import com.aicabinet.trade.service.OpsCsvExportService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;

/**
 * 风控事件与黑名单（从 {@link OpsCommercialController} 按域抽出；URL 不变）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsRiskController {

    private final OpsRiskAdminService riskAdminService;
    private final OpsCsvExportService csvExportService;

    private final AdminAuditService auditService;

    public OpsRiskController(OpsRiskAdminService riskAdminService, OpsCsvExportService csvExportService,
                             AdminAuditService auditService) {
        this.riskAdminService = riskAdminService;
        this.csvExportService = csvExportService;
        this.auditService = auditService;
    }

    // --- 风控 ---
    @RequiresPermissions("ops:risk:list")
    @GetMapping("/risk/events")
    public ApiResponse<PageResult<RiskEventDto>> riskEvents(
            HttpServletRequest request,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(riskAdminService.listRiskEvents(operatorId(request), keyword, page, size));
    }

    @RequiresPermissions("ops:risk:dispose")
    @PostMapping("/risk/events/{eventId}/dispose")
    public ApiResponse<RiskEventDto> disposeRiskEvent(
            HttpServletRequest request,
            @PathVariable Long eventId,
            @Valid @RequestBody DisposeRiskEventRequest body) {
        return ApiResponse.ok(riskAdminService.disposeRiskEvent(
                operatorId(request), eventId, body.note()));
    }

    @RequiresPermissions("ops:config:list")
    @GetMapping("/risk/runtime-config")
    public ApiResponse<com.aicabinet.common.dto.RiskRuntimeConfigDto> riskRuntimeConfig(
            HttpServletRequest request) {
        return ApiResponse.ok(riskAdminService.riskRuntimeConfig());
    }

    @RequiresPermissions("ops:config:edit")
    @PutMapping("/risk/runtime-config")
    public ApiResponse<com.aicabinet.common.dto.RiskRuntimeConfigDto> updateRiskRuntimeConfig(
            HttpServletRequest request,
            @Valid @RequestBody RiskRuntimeConfigRequest body) {
        return ApiResponse.ok(riskAdminService.updateRiskRuntimeConfig(
                operatorId(request), body.maxDisputesPer7Days()));
    }

    /** 运行阈值只接受正整数；默认值仍由启动配置决定。 */
    public record RiskRuntimeConfigRequest(
            @jakarta.validation.constraints.NotNull
            @jakarta.validation.constraints.Min(value = 1, message = "纠纷阈值必须大于 0")
            Integer maxDisputesPer7Days
    ) {}

    // 2026-12-12 第二轮审查：导出是列表的超集，注解与服务层同口径要求「导出码 + 列表码」双码
    //（否则单授导出码的角色放得进切面、过不了服务层 = 幽灵权限，check:permission-matrix 判红）。
    @RequiresPermissions(value = {"ops:risk:export", "ops:risk:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/risk/events/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportRiskEvents(HttpServletRequest request) {
        byte[] csv = csvExportService.exportRiskEventsCsv(operatorId(request));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"risk-events.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @RequiresPermissions("ops:risk:blacklist")
    @GetMapping("/risk/blacklist")
    public ApiResponse<PageResult<UserBlacklistDto>> blacklist(
            HttpServletRequest request,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(riskAdminService.listBlacklist(operatorId(request), keyword, page, size));
    }

    @RequiresPermissions(value = {"ops:risk:export", "ops:risk:blacklist"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/risk/blacklist/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportBlacklist(HttpServletRequest request) {
        byte[] csv = csvExportService.exportBlacklistCsv(operatorId(request));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"risk-blacklist.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @RequiresPermissions("ops:risk:blacklist")
    @PostMapping("/risk/blacklist")
    public ApiResponse<Void> addBlacklist(
            HttpServletRequest request,
            @Valid @RequestBody AddBlacklistRequest body) {
        Long operatorId = operatorId(request);
        riskAdminService.addBlacklist(operatorId, body.userId(), body.reason(), body.expiresAt());
        auditService.appendLog(operatorId, "RISK_BLACKLIST_ADD", "RISK_BLACKLIST",
                String.valueOf(body.userId()), "原因=" + body.reason() + " 到期=" + body.expiresAt());
        return ApiResponse.ok(null);
    }

    @RequiresPermissions("ops:risk:blacklist")
    @DeleteMapping("/risk/blacklist/{userId}")
    public ApiResponse<Void> removeBlacklist(HttpServletRequest request, @PathVariable Long userId) {
        Long operatorId = operatorId(request);
        riskAdminService.removeBlacklist(operatorId, userId);
        auditService.appendLog(operatorId, "RISK_BLACKLIST_REMOVE", "RISK_BLACKLIST",
                String.valueOf(userId), "移除黑名单");
        return ApiResponse.ok(null);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

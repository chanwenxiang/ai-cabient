package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.FeatureFlagCatalogDto;
import com.aicabinet.common.dto.FileAttachmentDto;
import com.aicabinet.common.dto.SystemConfigDto;
import com.aicabinet.common.dto.SystemConfigHistoryDto;
import com.aicabinet.common.dto.UpsertSystemConfigRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.FeatureFlagCatalogService;
import com.aicabinet.trade.service.FileAttachmentService;
import com.aicabinet.trade.service.OpsAlertDispatcher;
import com.aicabinet.trade.service.SystemConfigAuditService;
import com.aicabinet.trade.service.SystemConfigChangeReviewService;
import com.aicabinet.trade.service.SystemConfigService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/v2/ops/admin/system-configs")
public class SystemConfigController {

    private final SystemConfigService systemConfigService;
    private final SystemConfigAuditService systemConfigAuditService;
    private final FileAttachmentService fileAttachmentService;
    private final OpsAlertDispatcher opsAlertDispatcher;
    private final FeatureFlagCatalogService featureFlagCatalogService;
    /** MA-297：alert-test 探测的 admin_audit_log 留痕。 */
    private final AdminAuditService auditService;

    public SystemConfigController(SystemConfigService systemConfigService,
                                  SystemConfigAuditService systemConfigAuditService,
                                  FileAttachmentService fileAttachmentService,
                                  OpsAlertDispatcher opsAlertDispatcher,
                                  FeatureFlagCatalogService featureFlagCatalogService,
                                  AdminAuditService auditService) {
        this.systemConfigService = systemConfigService;
        this.systemConfigAuditService = systemConfigAuditService;
        this.fileAttachmentService = fileAttachmentService;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.featureFlagCatalogService = featureFlagCatalogService;
        this.auditService = auditService;
    }

    @RequiresPermissions("ops:config:list")
    @GetMapping
    public ApiResponse<List<SystemConfigDto>> list(HttpServletRequest request) {
        return ApiResponse.ok(systemConfigService.listAll());
    }

    /**
     * 功能开关注册表（权威清单）：运营台「功能开关」面板据此分组渲染控件。
     * 只读；写入仍走 {@code PUT /api/v2/ops/admin/system-configs}，所以运行期改完即时生效。
     */
    @RequiresPermissions("ops:config:list")
    @GetMapping("/feature-flags")
    public ApiResponse<FeatureFlagCatalogDto> featureFlags() {
        return ApiResponse.ok(featureFlagCatalogService.catalog());
    }

    @RequiresPermissions(value = {"ops:config:edit", "ops:config:import"}, logical = RequiresPermissions.Logical.OR)
    @PutMapping
    public ApiResponse<SystemConfigDto> upsert(
            HttpServletRequest request,
            @Valid @RequestBody UpsertSystemConfigRequest body) {
        return ApiResponse.ok(systemConfigService.upsert(body, operatorId(request)));
    }

    /** 上传品牌 Logo，返回可写入 ops.brand.logo_url 的地址。 */
    @RequiresPermissions("ops:config:edit")
    @PostMapping(value = "/brand-logo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FileAttachmentDto> uploadBrandLogo(
            HttpServletRequest request,
            @RequestPart("file") MultipartFile file) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        FileAttachmentDto uploaded = fileAttachmentService.uploadOpsBrandLogo(operatorId, file);
        // ADMIN_DEBT 销账：品牌 Logo 上传此前零留痕（写入配置的 upsert 有审计，上传本身没有）
        auditService.appendLog(operatorId, "BRAND_LOGO_UPLOAD", "SYSTEM_CONFIG",
                String.valueOf(uploaded.fileId()),
                "fileName=" + uploaded.fileName() + ",fileSize=" + uploaded.fileSize());
        return ApiResponse.ok(uploaded);
    }

    /**
     * 试发一条测试告警到所有**已配置**的告警渠道，返回逐渠道的真实投递结果。
     *
     * <p>存在的理由：告警渠道（尤其飞书）的配置错误在 HTTP 层是看不出来的 ——
     * 关键词不匹配、签名密钥不对、IP 白名单未放行，平台都返回 200 + 业务码。
     * 有了这个端点，运营在页面上点一下就能确认「到底通不通」，**不需要监控栈**。</p>
     */
    @RequiresPermissions("ops:config:edit")
    @PostMapping("/alert-test")
    public ApiResponse<List<OpsAlertDispatcher.ChannelProbe>> testAlertChannels(
            HttpServletRequest request) {
        // MA-297：探测本身写审计——「谁在何时测过告警渠道」是排查飞书漏报的关键线索。
        auditService.appendLog(operatorId(request), "ALERT_CHANNEL_TEST", "SYSTEM_CONFIG",
                "alert-test", "运营触发告警渠道连通性探测");
        return ApiResponse.ok(opsAlertDispatcher.probeChannels(
                "ALERT_CHANNEL_TEST",
                "【测试】运营告警渠道连通性",
                "这是一条测试消息；收到即表示该渠道配置正确。"));
    }

    /**
     * C1 影响预览（简版）：保存前看旧值/新值/危险标记/受影响说明，不落库。
     * 校验与保存同源（危险键范围、白名单），预览报错即保存也会报错。
     */
    @RequiresPermissions("ops:config:edit")
    @PostMapping("/preview")
    public ApiResponse<java.util.Map<String, Object>> preview(
            @Valid @RequestBody UpsertSystemConfigRequest body) {
        return ApiResponse.ok(systemConfigService.previewChange(body.configKey(), body.configValue()));
    }

    @RequiresPermissions("ops:config:delete")
    @DeleteMapping("/{configKey:.+}")
    public ApiResponse<Void> delete(
            HttpServletRequest request,
            @PathVariable("configKey") String configKey,
            @org.springframework.web.bind.annotation.RequestParam(
                    value = "confirm", required = false, defaultValue = "false") boolean confirm) {
        // C1：危险键删除须 confirm=true（删除回落默认值）；所有删除恒留痕。
        systemConfigService.delete(configKey, operatorId(request), confirm);
        return ApiResponse.ok(null);
    }

    /**
     * 某配置键的变更历史（F1 策略版本）。最新在前；读侧不受
     * {@code ops.config.audit.enabled} 影响 —— 关开关只是不再新增版本，不该让已有历史不可见。
     */
    @RequiresPermissions("ops:config:list")
    @GetMapping("/{configKey}/history")
    public ApiResponse<List<SystemConfigHistoryDto>> history(
            HttpServletRequest request,
            @PathVariable("configKey") String configKey) {
        return ApiResponse.ok(systemConfigAuditService.listHistory(operatorId(request), configKey));
    }

    /**
     * 回滚到指定历史版本的**变更前值**（撤销那一次变更）。本身也是一次 upsert ⇒ 会再留一条历史。
     *
     * <p>权限与写入同级（{@code ops:config:edit}）：回滚会改运行期的真实配置，不是只读操作。
     */
    @RequiresPermissions("ops:config:edit")
    @PostMapping("/{configKey}/rollback")
    public ApiResponse<SystemConfigDto> rollback(
            HttpServletRequest request,
            @PathVariable("configKey") String configKey,
            @Valid @RequestBody ConfigRollbackRequest body) {
        return ApiResponse.ok(
                systemConfigAuditService.rollback(operatorId(request), configKey, body.historyId()));
    }

    /** 回滚请求体：{@code historyId} 来自历史列表。 */
    public record ConfigRollbackRequest(long historyId) {}

    /** V620 路B 双人复核服务（setter 注入，存量构造器不变）。 */
    private SystemConfigChangeReviewService changeReviewService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setChangeReviewService(SystemConfigChangeReviewService changeReviewService) {
        this.changeReviewService = changeReviewService;
    }

    /** 危险配置待复核列表（脱敏展示）。 */
    @RequiresPermissions("ops:config:list")
    @GetMapping("/change-requests/pending")
    public ApiResponse<List<SystemConfigChangeReviewService.ChangeRequestView>> pendingChangeRequests(
            HttpServletRequest request) {
        return ApiResponse.ok(changeReviewService.listPending(operatorId(request)));
    }

    /** 批准危险配置变更（申请人不能自批，批准即生效）。 */
    @RequiresPermissions("ops:config:edit")
    @PostMapping("/change-requests/{requestId}/approve")
    public ApiResponse<SystemConfigChangeReviewService.ChangeRequestView> approveChangeRequest(
            HttpServletRequest request, @PathVariable("requestId") long requestId,
            @RequestBody(required = false) ChangeReviewRequest body) {
        return ApiResponse.ok(changeReviewService.approve(
                operatorId(request), requestId, body == null ? null : body.note()));
    }

    /** 驳回危险配置变更（不生效）。 */
    @RequiresPermissions("ops:config:edit")
    @PostMapping("/change-requests/{requestId}/reject")
    public ApiResponse<SystemConfigChangeReviewService.ChangeRequestView> rejectChangeRequest(
            HttpServletRequest request, @PathVariable("requestId") long requestId,
            @RequestBody(required = false) ChangeReviewRequest body) {
        return ApiResponse.ok(changeReviewService.reject(
                operatorId(request), requestId, body == null ? null : body.note()));
    }

    public record ChangeReviewRequest(String note) {}

    /** 提交时预警：是否存在另一名可用复核人（无则前端须显式提示，防提交后死锁）。 */
    @RequiresPermissions(value = {"ops:config:list", "ops:config:edit"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/change-requests/reviewer-availability")
    public ApiResponse<SystemConfigChangeReviewService.ReviewerAvailability> reviewerAvailability(
            HttpServletRequest request) {
        return ApiResponse.ok(changeReviewService.reviewerAvailability(operatorId(request)));
    }

    /** 申请人撤回自己单（破窗延迟窗口内撤回即取消生效）。 */
    @RequiresPermissions(value = {"ops:config:edit", "ops:config:delete"},
            logical = RequiresPermissions.Logical.OR)
    @PostMapping("/change-requests/{requestId}/withdraw")
    public ApiResponse<SystemConfigChangeReviewService.ChangeRequestView> withdrawChangeRequest(
            HttpServletRequest request, @PathVariable("requestId") long requestId) {
        return ApiResponse.ok(changeReviewService.withdraw(operatorId(request), requestId));
    }

    /** 超管破窗：无可用复核人时 TOTP+原因，1 小时延迟生效可撤回。 */
    @RequiresPermissions("ops:config:edit")
    @PostMapping("/change-requests/{requestId}/break-glass")
    public ApiResponse<SystemConfigChangeReviewService.ChangeRequestView> breakGlassChangeRequest(
            HttpServletRequest request, @PathVariable("requestId") long requestId,
            @RequestBody BreakGlassRequest body) {
        return ApiResponse.ok(changeReviewService.breakGlass(
                operatorId(request), requestId,
                body == null ? null : body.totpCode(), body == null ? null : body.reason()));
    }

    public record BreakGlassRequest(String totpCode, String reason) {}

    /** 取当前操作人；无鉴权上下文（理论上不会走到，端点都带 @RequiresPermissions）时按系统账号记。 */
    private static Long operatorId(HttpServletRequest request) {
        Object attr = request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return attr instanceof Long id ? id : null;
    }
}

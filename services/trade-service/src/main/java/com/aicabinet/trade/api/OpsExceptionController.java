package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.JiangyiDeviceDirectory;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.OpsExceptionAssigneeService;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.service.OpsExceptionService;
import com.aicabinet.trade.service.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v2/ops/admin/exceptions")
public class OpsExceptionController {
    private final OpsExceptionService service;
    private final SessionService sessionService;
    private final JiangyiDeviceDirectory jiangyiDeviceDirectory;
    /** MA-297：危险动作的 admin_audit_log 留痕（与异常动作表 recordAction 并行）。 */
    private final AdminAuditService auditService;
    private final OpsExceptionAssigneeService assigneeService;

    /** 任务A统一展示回填（可选注入：不改构造器签名，手工构造的单测走占位名兜底）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public OpsExceptionController(OpsExceptionService service, SessionService sessionService,
            JiangyiDeviceDirectory jiangyiDeviceDirectory, AdminAuditService auditService,
            OpsExceptionAssigneeService assigneeService) {
        this.service = service; this.sessionService = sessionService;
        this.jiangyiDeviceDirectory = jiangyiDeviceDirectory;
        this.auditService = auditService;
        this.assigneeService = assigneeService;
    }
    @RequiresPermissions("ops:exception:list")
    @GetMapping public ApiResponse<PageResult<DisplayEnrichedDtos.ExceptionEnriched>> list(HttpServletRequest request,
            @RequestParam(required=false) String status,
            @RequestParam(required=false) String severity,
            @RequestParam(required=false) String type,
            @RequestParam(required=false) String overdue,
            @RequestParam(required=false) String unresolved,
            @RequestParam(required=false) Boolean archived,
            @RequestParam(required=false) String includeArchived,
            @RequestParam(required=false) String keyword,
            @RequestParam(required=false) String sessionId,
            @RequestParam(required=false) String deviceId,
            @RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size) {
        // keyword 为跨页跳转定位键（争议行无 exceptionId，带 sessionId/deviceId 落当前记录）；
        // sessionId/deviceId 另作精确过滤。权限与商户设备范围仍在 service 内收口，不因定位放宽。
        // includeArchived=1：跳转目标可能已归档，无 archived 参数时默认仅未归档会把目标藏掉，
        // 故定位跳转带此参同时看归档与未归档；不带时默认不变，archived=true 仍仅看已归档。
        return ApiResponse.ok(display().enrichExceptions(service.list(operator(request), status, severity,
                type, parseFlag(overdue), parseFlag(unresolved), archived,
                parseFlag(includeArchived), keyword, sessionId, deviceId, page, size)));
    }
    /** 转派接收人候选：与转派动作同权限（ops:exception:handle），避免运营角色被 /rbac/operators 403 拦死。 */
    @RequiresPermissions("ops:exception:handle")
    @GetMapping("/assignees")
    public ApiResponse<List<OpsExceptionAssigneeService.AssigneeOption>> assignees() {
        return ApiResponse.ok(assigneeService.listAssignees());
    }
    @RequiresPermissions(value = {"ops:exception:list", "ops:exception:handle"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/{id}") public ApiResponse<OpsExceptionDetailDto> detail(HttpServletRequest request,
            @PathVariable String id) {
        return ApiResponse.ok(service.detail(operator(request), id));
    }
    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/claim") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> claim(HttpServletRequest request, @PathVariable String id) {
        return ApiResponse.ok(display().enrichException(service.claim(operator(request), id)));
    }
    public record BatchExceptionRequest(List<String> exceptionIds) {}

    /** 批量领取（B4）：涉钱异常服务端逐条拒绝，返回逐条结果。路径字面量优先于 /{id}。 */
    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/batch-claim")
    public ApiResponse<List<OpsExceptionService.BatchItemResult>> batchClaim(
            HttpServletRequest request, @RequestBody BatchExceptionRequest body) {
        return ApiResponse.ok(service.batchClaim(operator(request),
                body == null ? null : body.exceptionIds()));
    }

    /** 批量归档（B4）：同上。 */
    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/batch-archive")
    public ApiResponse<List<OpsExceptionService.BatchItemResult>> batchArchive(
            HttpServletRequest request, @RequestBody BatchExceptionRequest body) {
        return ApiResponse.ok(service.batchArchive(operator(request),
                body == null ? null : body.exceptionIds()));
    }

    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/transfer") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> transfer(HttpServletRequest request,
            @PathVariable String id, @Valid @RequestBody TransferOpsExceptionRequest body) {
        if (!assigneeService.isEligible(body.assigneeUserId())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "接收人不是可处理异常的有效运营账号");
        }
        return ApiResponse.ok(display().enrichException(service.transfer(operator(request), id, body.assigneeUserId(), body.reason())));
    }
    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/notes") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> note(HttpServletRequest request,
            @PathVariable String id, @Valid @RequestBody OpsExceptionNoteRequest body) {
        return ApiResponse.ok(display().enrichException(service.addNote(operator(request), id, body.note())));
    }
    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/cancel-session") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> cancelSession(HttpServletRequest request,
            @PathVariable String id, @Valid @RequestBody OpsExceptionDangerActionRequest body) {
        Long operatorId = operator(request);
        OpsExceptionDetailDto detail = service.detail(operatorId, id);
        // 副作用（强取消会话）前先守状态：此前已解决/已关闭异常也能强取消其会话，
        // resolveByAction 的幂等回包还把这次误操作报成成功。同幂等键重放直接回现有结果。
        if (alreadyProcessed(detail, body.idempotencyKey())) {
            return ApiResponse.ok(display().enrichException(detail.exception()));
        }
        String status = detail.exception().status();
        if (!"OPEN".equals(status) && !"PROCESSING".equals(status)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "该异常已解决/已关闭或状态未知，不可取消会话（当前 " + status + "）");
        }
        String sessionId = detail.exception().sessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "该异常未关联购物会话");
        }
        sessionService.forceCancelForOperations(sessionId, body.reason());
        auditService.appendLog(operatorId, "OPS_EXCEPTION_CANCEL_SESSION", "OPS_EXCEPTION", id,
                "强制取消会话 " + sessionId + "：" + body.reason());
        return ApiResponse.ok(display().enrichException(service.resolveByAction(operatorId, id, "OPS_EXCEPTION_CANCEL_SESSION",
                body.idempotencyKey(), "已取消会话并释放设备：" + body.reason())));
    }
    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/retry") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> retry(HttpServletRequest request,
            @PathVariable String id, @Valid @RequestBody OpsExceptionDangerActionRequest body) {
        Long operatorId = operator(request);
        OpsExceptionDetailDto detail = service.detail(operatorId, id);
        if (alreadyProcessed(detail, body.idempotencyKey())) {
            return ApiResponse.ok(display().enrichException(detail.exception()));
        }
        String type = detail.exception().exceptionType();
        if (!java.util.Set.of("RECOGNITION_UNAVAILABLE", "RECOGNITION_FAILED", "SETTLEMENT_FAILED")
                .contains(type)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "该异常类型不支持自动重试");
        }
        String sessionId = detail.exception().sessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "该异常未关联购物会话");
        }
        // 将邑柜没有我方可重放的识别源：重试喂的是 RETIRED 空结果，needReview=true 必然
        // 重新进争议（挣不到结算绿），还会先把 fail_reason 擦成空白抹掉成因线索。
        // 正确出路是「人工商品处置」按实际拿货补扣——空转按钮直接挡掉，别让运营以为重试能救回。
        if (jiangyiDeviceDirectory.isJiangyi(detail.exception().deviceId())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "将邑柜的识别结果只在厂商侧，重试无法重新识别，只会退回人工审核并清空失败原因；"
                            + "请改用「人工商品处置」按实际拿货补扣");
        }
        service.recordAction(operatorId, id, "OPS_EXCEPTION_RETRY", body.idempotencyKey(), body.reason());
        auditService.appendLog(operatorId, "OPS_EXCEPTION_RETRY", "OPS_EXCEPTION", id,
                "重试会话 " + sessionId + "：" + body.reason());
        var session = sessionService.retryForOperations(sessionId);
        if (session.state() == com.aicabinet.common.enums.SessionState.COMPLETED) {
            return ApiResponse.ok(display().enrichException(service.resolveByAction(operatorId, id, "OPS_EXCEPTION_RETRY_SUCCESS",
                    body.idempotencyKey(), "重试成功，会话已完成")));
        }
        return ApiResponse.ok(display().enrichException(service.detail(operatorId, id).exception()));
    }
    @RequiresPermissions(value = {"ops:exception:handle", "ops:dispute:resolve"}, logical = RequiresPermissions.Logical.AND)
    @PostMapping("/{id}/manual-resolve") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> manualResolve(
            HttpServletRequest request, @PathVariable String id,
            @Valid @RequestBody OpsManualResolveRequest body) {
        Long operatorId = operator(request);
        // 审计由 OpsExceptionService.finalizeManualResolve 在成功落账后统一写入；
        // 此处若前置 appendLog，会在录像核验/权限/幂等拒绝时留下“已处置”假审计，且成功时重复两条。
        return ApiResponse.ok(display().enrichException(service.manualResolve(operatorId, id, body.resolutionType(),
                body.items(), body.idempotencyKey(), body.reason(),
                body.videoReviewed(), body.noVideoAck())));
    }
    private boolean alreadyProcessed(OpsExceptionDetailDto detail, String idempotencyKey) {
        String marker = com.aicabinet.trade.service.OpsExceptionService.IDEMPOTENCY_MARKER + idempotencyKey;
        // 只认成功动作的标记：重试尝试（OPS_EXCEPTION_RETRY）在执行前就落标记，
        // 执行失败后同 key 重放此前直接 200 回现有结果、永不重跑。存量尝试标记
        // 同样是 OPS_EXCEPTION_RETRY 动作，一并被此过滤排除。
        return detail.actions().stream().anyMatch(action -> action.detail() != null
                && action.detail().contains(marker)
                && ("OPS_EXCEPTION_RETRY_SUCCESS".equals(action.action())
                        || "OPS_EXCEPTION_CANCEL_SESSION".equals(action.action())
                        || "OPS_EXCEPTION_MANUAL_RESOLVE".equals(action.action())));
    }
    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/resolve") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> resolve(HttpServletRequest request,
            @PathVariable String id, @Valid @RequestBody ResolveOpsExceptionRequest body) {
        return ApiResponse.ok(display().enrichException(service.resolve(operator(request), id, body.resolution())));
    }

    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/archive") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> archive(HttpServletRequest request,
            @PathVariable String id) {
        return ApiResponse.ok(display().enrichException(service.archive(operator(request), id)));
    }

    @RequiresPermissions("ops:exception:handle")
    @PostMapping("/{id}/unarchive") public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> unarchive(HttpServletRequest request,
            @PathVariable String id) {
        return ApiResponse.ok(display().enrichException(service.unarchive(operator(request), id)));
    }

    @RequiresPermissions(value = {"ops:exception:handle", "ops:repair:edit"}, logical = RequiresPermissions.Logical.AND)
    @PostMapping("/{id}/resolve-with-repair")
    public ApiResponse<DisplayEnrichedDtos.ExceptionEnriched> resolveWithRepair(HttpServletRequest request,
            @PathVariable String id, @Valid @RequestBody ResolveOpsExceptionRequest body) {
        return ApiResponse.ok(display().enrichException(service.resolveWithRepair(operator(request), id, body.resolution())));
    }

    private Long operator(HttpServletRequest request) { return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID); }

    private static boolean parseFlag(String raw) {
        if (raw == null || raw.isBlank()) return false;
        String v = raw.trim();
        return "1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v);
    }
}

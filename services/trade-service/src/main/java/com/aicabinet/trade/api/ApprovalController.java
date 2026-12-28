package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.ApprovalDefinitionDto;
import com.aicabinet.common.dto.ApprovalInboxDto;
import com.aicabinet.common.dto.ApprovalTaskDto;
import com.aicabinet.common.dto.CreateApprovalDefinitionRequest;
import com.aicabinet.common.dto.UpsertApprovalDefinitionRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.ApprovalWorkflowService;
import com.aicabinet.trade.service.InventoryAdjustmentService;
import com.aicabinet.trade.service.NotificationService;
import com.aicabinet.trade.service.OpsWarehouseAdminService;
import com.aicabinet.trade.service.ProcurementService;
import com.aicabinet.trade.service.WarehouseStocktakeService;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/ops/admin/approvals")
public class ApprovalController {

    private final ApprovalWorkflowService approvalWorkflowService;
    private final NotificationService notificationService;
    private final ProcurementService procurementService;
    private final InventoryAdjustmentService inventoryAdjustmentService;
    private final OpsWarehouseAdminService warehouseAdminService;
    private final WarehouseStocktakeService warehouseStocktakeService;

    public ApprovalController(ApprovalWorkflowService approvalWorkflowService,
                                NotificationService notificationService,
                                ProcurementService procurementService,
                                InventoryAdjustmentService inventoryAdjustmentService,
                                OpsWarehouseAdminService warehouseAdminService,
                                WarehouseStocktakeService warehouseStocktakeService) {
        this.approvalWorkflowService = approvalWorkflowService;
        this.notificationService = notificationService;
        this.procurementService = procurementService;
        this.inventoryAdjustmentService = inventoryAdjustmentService;
        this.warehouseAdminService = warehouseAdminService;
        this.warehouseStocktakeService = warehouseStocktakeService;
    }

    @RequiresPermissions(value = {"ops:approval:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/inbox")
    public ApiResponse<ApprovalInboxDto> inbox(
            HttpServletRequest request,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(approvalWorkflowService.inbox(operatorId(request), limit));
    }

    @RequiresPermissions(value = {"ops:approval:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/tasks/pending-count")
    public ApiResponse<Long> pendingCount(HttpServletRequest request) {
        return ApiResponse.ok(approvalWorkflowService.countPendingTasks(operatorId(request)));
    }

    @RequiresPermissions(value = {"ops:approval:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/tasks")
    public ApiResponse<List<ApprovalTaskDto>> pendingTasks(
            HttpServletRequest request,
            @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.ok(approvalWorkflowService.listPendingTasks(operatorId(request), limit));
    }

    /** 超管转派待办：body {toUserId, reason}，服务层再校验 ops:admin 与目标用户。 */
    @RequiresPermissions("ops:admin")
    @PostMapping("/tasks/{taskId}/reassign")
    public ApiResponse<ApprovalTaskDto> reassignTask(
            HttpServletRequest request,
            @PathVariable Long taskId,
            @RequestBody(required = false) ReassignTaskRequest body) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        return ApiResponse.ok(approvalWorkflowService.reassignTask(
                operatorId(request), taskId, body.toUserId(), body.reason()));
    }

    public record ReassignTaskRequest(Long toUserId, String reason) {
    }

    @RequiresPermissions(value = {"ops:approval:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/tasks/{taskId}/read")
    public ApiResponse<Void> markTaskRead(HttpServletRequest request, @PathVariable Long taskId) {
        approvalWorkflowService.markTaskRead(operatorId(request), taskId);
        return ApiResponse.ok(null);
    }

    @RequiresPermissions(value = {"ops:approval:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/messages/{id}/read")
    public ApiResponse<Void> markMessageRead(HttpServletRequest request, @PathVariable Long id) {
        notificationService.markOpsRead(operatorId(request), id);
        return ApiResponse.ok(null);
    }

    /**
     * 批量标已读（批次B 收件箱 N+1 闭合）：面板打开一次请求标完可见待办+消息，
     * 替代逐条 POST。body: {taskIds:[...], messageIds:[...]}，返回实际新标条数。
     */
    @RequiresPermissions(value = {"ops:approval:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/inbox/read")
    public ApiResponse<Map<String, Integer>> markInboxRead(
            HttpServletRequest request,
            @RequestBody(required = false) Map<String, List<Long>> body) {
        Long operatorId = operatorId(request);
        List<Long> taskIds = body == null ? List.of() : body.getOrDefault("taskIds", List.of());
        List<Long> messageIds = body == null ? List.of() : body.getOrDefault("messageIds", List.of());
        if ((taskIds != null && taskIds.size() > 200)
                || (messageIds != null && messageIds.size() > 200)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单次批量标已读上限 200 条");
        }
        taskIds = taskIds == null ? List.of() : taskIds;
        messageIds = messageIds == null ? List.of() : messageIds;
        int tasksMarked = approvalWorkflowService.markTasksRead(operatorId, taskIds);
        int messagesMarked = notificationService.markOpsReadBatch(operatorId, messageIds);
        return ApiResponse.ok(Map.of("tasksMarked", tasksMarked, "messagesMarked", messagesMarked));
    }

    /**
     * B6 批量审批（独立审批页）：逐条分发到各业务既有 review 服务，
     * 权限/节点/状态校验全部复用单条路径，不新开绕过口：
     * 采购仍要 ops:procurement:edit（服务层），盘盈/入库仍走各自服务校验，
     * 节点待办人校验在 ApprovalWorkflowService.complete* 内。
     * 幂等：已办结单据单条 review 会冲突报错，逐条回结果不重复落账；
     * 一条失败不回滚已成功条（与逐条点审批语义一致），结果逐条返回。
     * body: {approve, remark, selfReviewConfirmed?, selfReviewReason?, items:[{bizType, bizId}]}，
     * 上限 50 条，驳回 remark 必填；selfReviewConfirmed 透传采购/盘盈/入库三类单人模式
     * 自审通道（引擎复核：超管+提交人+无人可批+确认+理由，理由取 selfReviewReason
     * 缺省回落 remark 并作为审批备注下传）。
     */
    @RequiresPermissions(value = {"ops:approval:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/batch-review")
    public ApiResponse<Map<String, Object>> batchReview(
            HttpServletRequest request,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body == null || !(body.get("approve") instanceof Boolean approve)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "approve 必填");
        }
        String remark = body.get("remark") == null ? null : String.valueOf(body.get("remark")).trim();
        if (!approve && (remark == null || remark.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "驳回备注必填");
        }
        if (remark != null && remark.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "备注过长（上限 500 字）");
        }
        Object rawItems = body.get("items");
        if (!(rawItems instanceof List<?> items) || items.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "items 必填");
        }
        if (items.size() > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次批量审批上限 50 条");
        }
        Long operatorId = operatorId(request);
        // 单人模式自审二次确认标记（采购/盘盈/入库三类 review 均透传，引擎复核单人模式）
        boolean selfReviewConfirmed = Boolean.TRUE.equals(body.get("selfReviewConfirmed"));
        String selfReviewReason = body.get("selfReviewReason") == null
                ? null : String.valueOf(body.get("selfReviewReason")).trim();
        if (selfReviewReason != null && selfReviewReason.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "自审理由过长（上限 500 字）");
        }
        if (selfReviewConfirmed
                && (selfReviewReason == null || selfReviewReason.isBlank())
                && (remark == null || remark.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单人模式自审须填写理由（selfReviewReason 或 remark）");
        }
        // 业务 review 签名以 remark 兼作自审理由：独立理由优先作为备注下传并留痕。
        String effectiveRemark = selfReviewConfirmed
                && selfReviewReason != null && !selfReviewReason.isBlank()
                ? selfReviewReason : remark;
        // 去重：同一单在一次请求里只审一次，防重复分发
        Map<String, Map<?, ?>> deduped = new LinkedHashMap<>();
        List<Map<String, Object>> results = new ArrayList<>();
        for (Object raw : items) {
            if (raw instanceof Map<?, ?> item) {
                String bizType = item.get("bizType") == null ? ""
                        : String.valueOf(item.get("bizType")).trim();
                String bizId = item.get("bizId") == null ? ""
                        : String.valueOf(item.get("bizId")).trim();
                if (deduped.putIfAbsent(bizType + "|" + bizId, item) != null) {
                    // 重复条目只审一次，但必须逐项回失败：静默丢弃会让 total/succeeded
                    // 与提交数对不上，调用方误判「全部处理完」（同非对象条目口径）。
                    Map<String, Object> duplicate = new LinkedHashMap<>();
                    duplicate.put("bizType", bizType);
                    duplicate.put("bizId", bizId);
                    duplicate.put("ok", false);
                    duplicate.put("message", "重复条目，已去重（同一单只审一次）");
                    results.add(duplicate);
                }
            } else {
                // 第18轮：非对象条目此前被静默丢弃，total/succeeded 与提交数对不上，
                // 调用方会误判「全部处理完」。逐项回失败，total 含这类条目。
                Map<String, Object> invalid = new LinkedHashMap<>();
                invalid.put("bizType", "");
                invalid.put("bizId", "");
                invalid.put("ok", false);
                invalid.put("message", "items 条目格式不合法");
                results.add(invalid);
            }
        }
        int succeeded = 0;
        for (Map<?, ?> item : deduped.values()) {
            String bizType = item.get("bizType") == null ? ""
                    : String.valueOf(item.get("bizType")).trim();
            String bizId = item.get("bizId") == null ? ""
                    : String.valueOf(item.get("bizId")).trim();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("bizType", bizType);
            result.put("bizId", bizId);
            try {
                switch (bizType) {
                    case "PURCHASE_ORDER" -> procurementService.reviewPurchaseOrder(
                            operatorId, Long.parseLong(bizId), approve, effectiveRemark, selfReviewConfirmed);
                    case "INVENTORY_ADJUSTMENT", "INVENTORY_LOSS_ADJUSTMENT" ->
                            inventoryAdjustmentService.review(
                                    operatorId, bizId, approve, effectiveRemark, selfReviewConfirmed);
                    case "WAREHOUSE_STOCKTAKE_DIFF" -> warehouseStocktakeService.reviewDiffApproval(
                            operatorId, Long.parseLong(bizId), approve, effectiveRemark,
                            selfReviewConfirmed);
                    case "WAREHOUSE_INBOUND" -> warehouseAdminService.reviewWarehouseInboundAdjustment(
                            operatorId, bizId, approve, effectiveRemark, selfReviewConfirmed);
                    default -> throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "该审批类型不支持批量审批，请到业务页处理");
                }
                result.put("ok", true);
                succeeded++;
            } catch (ResponseStatusException e) {
                result.put("ok", false);
                // 逐项失败绕过 GlobalExceptionHandler，净化口径必须一致：
                // SQL/约束名等内部诊断不得随 results 回落客户端（第18轮）。
                result.put("message", ApiMessages.sanitizeForClient(e.getReason(), "审批失败"));
            } catch (NumberFormatException e) {
                result.put("ok", false);
                result.put("message", "bizId 不合法");
            } catch (RuntimeException e) {
                result.put("ok", false);
                result.put("message", ApiMessages.sanitizeForClient(e.getMessage(), "审批失败"));
            }
            results.add(result);
        }
        return ApiResponse.ok(Map.of(
                "total", results.size(),
                "succeeded", succeeded,
                "failed", results.size() - succeeded,
                "results", results));
    }

    @RequiresPermissions("ops:approval:config")
    @GetMapping("/definitions")
    public ApiResponse<List<ApprovalDefinitionDto>> definitions(HttpServletRequest request) {
        return ApiResponse.ok(approvalWorkflowService.listDefinitions(operatorId(request)));
    }

    @RequiresPermissions("ops:approval:config")
    @PostMapping("/definitions")
    public ApiResponse<ApprovalDefinitionDto> createDefinition(
            HttpServletRequest request,
            @Valid @RequestBody CreateApprovalDefinitionRequest body) {
        return ApiResponse.ok(approvalWorkflowService.createDefinition(operatorId(request), body));
    }

    /** 节点指派命中预览：编辑时实时查命中人数/姓名，空命中保存会被服务层拦截。 */
    @RequiresPermissions("ops:approval:config")
    @PostMapping("/definitions/preview-assignees")
    public ApiResponse<Map<String, Object>> previewAssignees(
            HttpServletRequest request,
            @RequestBody(required = false) Map<String, String> body) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        return ApiResponse.ok(approvalWorkflowService.previewAssignees(
                operatorId(request), body.get("assigneeType"), body.get("assigneeValue")));
    }

    @RequiresPermissions("ops:approval:config")
    @PutMapping("/definitions/{defId}")
    public ApiResponse<ApprovalDefinitionDto> updateDefinition(
            HttpServletRequest request,
            @PathVariable Long defId,
            @Valid @RequestBody UpsertApprovalDefinitionRequest body) {
        return ApiResponse.ok(approvalWorkflowService.updateDefinition(operatorId(request), defId, body));
    }

    @RequiresPermissions("ops:approval:config")
    @DeleteMapping("/definitions/{defId}")
    public ApiResponse<Void> deleteDefinition(HttpServletRequest request, @PathVariable Long defId) {
        approvalWorkflowService.deleteDefinition(operatorId(request), defId);
        return ApiResponse.ok(null);
    }

    /**
     * R9 拍板：后台手动发起审批——「新建审批流定义」零代码即可用（选定义+填业务单号直接建实例）。
     * 定义缺失/禁用/无节点 fail-loud 400；同单已有进行中实例 409。
     * 🔴 仅限非资金自定义类型：资金/系统 bizType 与禁自审定义服务层 400 拒绝
     * （防预造实例绕过业务单据/归属/金额校验），须从对应业务页面提交。
     */
    @RequiresPermissions("ops:approval:config")
    @PostMapping("/instances")
    public ApiResponse<Map<String, Object>> startInstance(
            HttpServletRequest request, @RequestBody Map<String, String> body) {
        var instance = approvalWorkflowService.startManual(
                operatorId(request),
                body.get("bizType"),
                body.get("bizId"),
                body.get("title"));
        return ApiResponse.ok(Map.of(
                "instanceId", instance.getInstanceId(),
                "bizType", instance.getBizType(),
                "bizId", instance.getBizId(),
                "status", instance.getStatus(),
                "title", instance.getTitle() == null ? "" : instance.getTitle()));
    }

    private Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

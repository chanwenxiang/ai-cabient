package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.CsMoneyAction;
import com.aicabinet.trade.service.CsMoneyGuardService;
import com.aicabinet.trade.service.CustomerServiceOpsService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第六轮【售后客服-后端】运营端点（/api/v2/ops/admin 前缀，与既有
 * /api/v2/ops/disputes 工单 CRUD 并存）：证据聚合、回复消费者、重复投诉、
 * 动钱审批、满意度报表、反馈追加消息。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class AdminCustomerServiceController {

    private final CustomerServiceOpsService customerServiceOpsService;
    private final CsMoneyGuardService csMoneyGuardService;

    public AdminCustomerServiceController(CustomerServiceOpsService customerServiceOpsService,
                                          CsMoneyGuardService csMoneyGuardService) {
        this.customerServiceOpsService = customerServiceOpsService;
        this.csMoneyGuardService = csMoneyGuardService;
    }

    /**
     * 回复请求体。正式字段 {@code body}；{@code content} 为旧 admin 包误发字段名的兼容别名
     * （旧包话术预填后发 {content}，body 恒 null 被判空）——部署窗口内旧包也能发，
     * 新包已改发 body。两者都给时以 body 为准。
     */
    public record ReplyRequest(String body, String content) {
        public String effectiveBody() {
            return body != null && !body.isBlank() ? body : content;
        }
    }

    public record ApprovalDecisionRequest(String remark) {
    }

    @RequiresPermissions("ops:dispute:evidence")
    @GetMapping("/disputes/{id}/evidence")
    public ApiResponse<CustomerServiceOpsService.EvidenceView> evidence(
            HttpServletRequest request, @PathVariable("id") String id) {
        return ApiResponse.ok(customerServiceOpsService.evidence(operatorId(request), id));
    }

    @RequiresPermissions("ops:dispute:reply")
    @PostMapping("/disputes/{id}/reply")
    public ApiResponse<CustomerServiceOpsService.ReplyView> reply(
            HttpServletRequest request, @PathVariable("id") String id,
            @RequestBody ReplyRequest body) {
        return ApiResponse.ok(customerServiceOpsService.replyToConsumer(
                operatorId(request), id, body == null ? null : body.effectiveBody()));
    }

    @RequiresPermissions("ops:dispute")
    @GetMapping("/disputes/{id}/related")
    public ApiResponse<CustomerServiceOpsService.RelatedView> related(
            HttpServletRequest request, @PathVariable("id") String id) {
        return ApiResponse.ok(customerServiceOpsService.related(operatorId(request), id));
    }

    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping("/disputes/{id}/related/exception-card")
    public ApiResponse<Map<String, Object>> relatedExceptionCard(
            HttpServletRequest request, @PathVariable("id") String id) {
        return ApiResponse.ok(customerServiceOpsService.createBadCabinetExceptionCard(
                operatorId(request), id));
    }

    @RequiresPermissions("ops:dispute:money-approve")
    @GetMapping("/disputes/money-approvals/pending")
    public ApiResponse<List<CsMoneyAction>> pendingMoneyApprovals(HttpServletRequest request) {
        return ApiResponse.ok(csMoneyGuardService.listPendingApprovals(operatorId(request)));
    }

    @RequiresPermissions("ops:dispute:money-approve")
    @PostMapping("/disputes/money-approvals/{actionId}/approve")
    public ApiResponse<CsMoneyAction> approveMoney(
            HttpServletRequest request, @PathVariable("actionId") Long actionId,
            @RequestBody(required = false) ApprovalDecisionRequest body) {
        return ApiResponse.ok(csMoneyGuardService.approve(operatorId(request), actionId,
                body == null ? null : body.remark()));
    }

    @RequiresPermissions("ops:dispute:money-approve")
    @PostMapping("/disputes/money-approvals/{actionId}/reject")
    public ApiResponse<CsMoneyAction> rejectMoney(
            HttpServletRequest request, @PathVariable("actionId") Long actionId,
            @RequestBody(required = false) ApprovalDecisionRequest body) {
        return ApiResponse.ok(csMoneyGuardService.reject(operatorId(request), actionId,
                body == null ? null : body.remark()));
    }

    @RequiresPermissions("ops:dispute:satisfaction")
    @GetMapping("/disputes/satisfaction-report")
    public ApiResponse<CustomerServiceOpsService.SatisfactionReport> satisfactionReport(
            HttpServletRequest request,
            @RequestParam(name = "days", defaultValue = "30") int days) {
        return ApiResponse.ok(customerServiceOpsService.satisfactionReport(
                operatorId(request), days));
    }

    @RequiresPermissions(value = {"ops:feedback", "ops:feedback:reply"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/feedback/{feedbackId}/messages")
    public ApiResponse<List<Map<String, Object>>> feedbackMessages(
            HttpServletRequest request, @PathVariable("feedbackId") Long feedbackId) {
        return ApiResponse.ok(customerServiceOpsService.feedbackMessages(
                operatorId(request), feedbackId));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

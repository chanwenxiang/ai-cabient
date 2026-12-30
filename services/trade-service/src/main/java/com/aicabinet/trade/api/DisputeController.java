package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.CloseDisputeRequest;
import com.aicabinet.common.dto.DisputeTicketDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ReopenDisputeRequest;
import com.aicabinet.common.dto.ResolveDisputeRequest;
import com.aicabinet.common.dto.ResolveDisputeResultDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.service.DisputeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v2/ops/disputes")
public class DisputeController {

    private final DisputeService disputeService;

    /** 任务A统一展示回填（可选注入：不改构造器签名，手工构造的单测走占位名兜底）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public DisputeController(DisputeService disputeService) {
        this.disputeService = disputeService;
    }

    @RequiresPermissions("ops:dispute")
    @GetMapping
    public ApiResponse<PageResult<DisplayEnrichedDtos.DisputeEnriched>> list(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "orderId", required = false) String orderId,
            @RequestParam(name = "category", required = false) String category,
            @RequestParam(name = "reviewCode", required = false) String reviewCode,
            /** 关键词：工单号 / 会话 / 设备编号·名称 / 订单 / 用户编号 / 原因 / 处理人。 */
            @RequestParam(name = "keyword", required = false) String keyword) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichDisputes(disputeService.listTickets(
                operatorId, new DisputeService.DisputeTicketListQuery(
                        page, size, status, sessionId, deviceId, orderId, category, reviewCode,
                        keyword))));
    }

    @RequiresPermissions("ops:dispute")
    @GetMapping("/{ticketId}")
    public ApiResponse<DisplayEnrichedDtos.DisputeEnriched> get(
            HttpServletRequest request,
            @PathVariable("ticketId") String ticketId) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichDispute(disputeService.getTicket(operatorId, ticketId)));
    }

    /** 后台手动建单入参：会话号/订单号二选一（都给须同属一笔）。 */
    public record CreateDisputeRequest(String sessionId, String orderId, String category,
                                       String reason, String priority) {}

    /** 运营手动创建争议工单（客服代建）：写权限与裁决同码，只读码不可建。 */
    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping
    public ApiResponse<DisplayEnrichedDtos.DisputeEnriched> create(
            HttpServletRequest request,
            @RequestBody(required = false) CreateDisputeRequest body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichDispute(disputeService.createByOperator(
                operatorId,
                body == null ? null : body.sessionId(),
                body == null ? null : body.orderId(),
                body == null ? null : body.category(),
                body == null ? null : body.reason(),
                body == null ? null : body.priority())));
    }

    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping("/{ticketId}/claim")
    public ApiResponse<DisplayEnrichedDtos.DisputeEnriched> claim(
            HttpServletRequest request,
            @PathVariable("ticketId") String ticketId) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichDispute(disputeService.claimTicket(operatorId, ticketId)));
    }

    public record BatchDisputeRequest(java.util.List<String> ticketIds) {}

    public record BatchItemResult(String id, boolean ok, String message) {}

    private static java.util.List<String> normalizeBatchIds(java.util.List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "请选择要批量处理的工单");
        }
        java.util.List<String> out = new java.util.ArrayList<>(new java.util.LinkedHashSet<>(
                ids.stream().filter(id -> id != null && !id.isBlank()).map(String::trim).toList()));
        if (out.isEmpty() || out.size() > 100) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    out.isEmpty() ? "请选择要批量处理的工单" : "单次批量最多 100 条");
        }
        return out;
    }

    /**
     * 批量领取（B4）：只领取不结案、不动钱；逐条走单条 claim（权限/数据范围/状态机
     * 与单条完全一致），失败逐条回原因不连坐。重复领取幂等（同人重复领取不报错）。
     */
    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping("/batch-claim")
    public ApiResponse<java.util.List<BatchItemResult>> batchClaim(
            HttpServletRequest request, @RequestBody BatchDisputeRequest body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        java.util.List<BatchItemResult> results = new java.util.ArrayList<>();
        for (String ticketId : normalizeBatchIds(body == null ? null : body.ticketIds())) {
            try {
                disputeService.claimTicket(operatorId, ticketId);
                results.add(new BatchItemResult(ticketId, true, "已领取"));
            } catch (org.springframework.web.server.ResponseStatusException e) {
                results.add(new BatchItemResult(ticketId, false,
                        e.getReason() == null ? "领取失败" : e.getReason()));
            } catch (RuntimeException e) {
                // 单条非状态异常不得中断整批（前面已领取的会丢结果、后面不再处理）
                results.add(new BatchItemResult(ticketId, false, "领取失败，请重试"));
            }
        }
        return ApiResponse.ok(results);
    }

    /**
     * 批量归档（B4）：争议侧即批量关闭——仅已解决工单可关（单条 close 内校验，
     * 未解决逐条拒绝），关闭不动钱。已关闭重复关闭逐条回原因。
     */
    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping("/batch-close")
    public ApiResponse<java.util.List<BatchItemResult>> batchClose(
            HttpServletRequest request, @RequestBody BatchDisputeRequest body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        java.util.List<BatchItemResult> results = new java.util.ArrayList<>();
        for (String ticketId : normalizeBatchIds(body == null ? null : body.ticketIds())) {
            try {
                disputeService.closeTicket(operatorId, ticketId, null);
                results.add(new BatchItemResult(ticketId, true, "已归档（关闭）"));
            } catch (org.springframework.web.server.ResponseStatusException e) {
                results.add(new BatchItemResult(ticketId, false,
                        e.getReason() == null ? "归档失败" : e.getReason()));
            } catch (RuntimeException e) {
                results.add(new BatchItemResult(ticketId, false, "归档失败，请重试"));
            }
        }
        return ApiResponse.ok(results);
    }

    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping("/{ticketId}/resolve")
    public ApiResponse<ResolveDisputeResultDto> resolve(
            HttpServletRequest request,
            @PathVariable("ticketId") String ticketId,
            @Valid @RequestBody ResolveDisputeRequest body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(disputeService.resolveTicket(operatorId, ticketId, body));
    }

    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping("/{ticketId}/close")
    public ApiResponse<DisplayEnrichedDtos.DisputeEnriched> close(
            HttpServletRequest request,
            @PathVariable("ticketId") String ticketId,
            @Valid @RequestBody(required = false) CloseDisputeRequest body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichDispute(disputeService.closeTicket(operatorId, ticketId, body)));
    }

    @RequiresPermissions("ops:dispute:resolve")
    @PostMapping("/{ticketId}/reopen")
    public ApiResponse<DisplayEnrichedDtos.DisputeEnriched> reopen(
            HttpServletRequest request,
            @PathVariable("ticketId") String ticketId,
            @Valid @RequestBody(required = false) ReopenDisputeRequest body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichDispute(disputeService.reopenTicket(operatorId, ticketId, body)));
    }
}

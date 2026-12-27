package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ReplyFeedbackRequest;
import com.aicabinet.common.dto.UserFeedbackDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.service.UserFeedbackService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v2/ops/feedback")
public class UserFeedbackController {

    private final UserFeedbackService feedbackService;

    /** 任务A统一展示回填（可选注入：不改构造器签名，手工构造的单测走占位名兜底）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public UserFeedbackController(UserFeedbackService feedbackService) {
        this.feedbackService = feedbackService;
    }

    @RequiresPermissions(value = {"ops:feedback", "ops:feedback:reply"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping
    public ApiResponse<PageResult<DisplayEnrichedDtos.FeedbackEnriched>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String feedbackType,
            @RequestParam(required = false) String createdFrom,
            @RequestParam(required = false) String createdTo,
            @RequestParam(defaultValue = "false") boolean overdueOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichFeedbacks(feedbackService.listPage(
                operatorId(request), status, keyword, feedbackType, createdFrom, createdTo,
                overdueOnly, page, size)));
    }

    @RequiresPermissions("ops:feedback:reply")
    @PostMapping("/{feedbackId}/reply")
    public ApiResponse<DisplayEnrichedDtos.FeedbackEnriched> reply(
            HttpServletRequest request,
            @PathVariable Long feedbackId,
            @Valid @RequestBody ReplyFeedbackRequest body) {
        return ApiResponse.ok(display().enrichFeedback(feedbackService.reply(operatorId(request), feedbackId, body)));
    }

    // MA-111：删除是**物理删**用户原文，不能由查看码（ops:feedback）触发——与 reply() 同闸只认回复码
    @RequiresPermissions("ops:feedback:reply")
    @DeleteMapping("/{feedbackId}")
    public ApiResponse<Void> delete(
            HttpServletRequest request,
            @PathVariable Long feedbackId) {
        feedbackService.delete(operatorId(request), feedbackId);
        return ApiResponse.ok(null);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

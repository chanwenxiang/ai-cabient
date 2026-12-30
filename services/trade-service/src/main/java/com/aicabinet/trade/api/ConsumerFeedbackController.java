package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.SubmitFeedbackRequest;
import com.aicabinet.common.dto.UserFeedbackDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RateLimited;
import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.service.UserFeedbackService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v2/feedback")
public class ConsumerFeedbackController {

    private final UserFeedbackService feedbackService;

    public ConsumerFeedbackController(UserFeedbackService feedbackService) {
        this.feedbackService = feedbackService;
    }

    @RateLimited(ApiRateLimitService.ACTION_FEEDBACK)
    @PostMapping
    public ApiResponse<UserFeedbackDto> submit(
            HttpServletRequest request,
            @Valid @RequestBody SubmitFeedbackRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(feedbackService.submit(userId, body));
    }

    // authz: self-service —— userId 只取登录态 ATTR_USER_ID；仅可撤回本人反馈（归属校验在 UserFeedbackService.withdrawMine）
    @PostMapping("/{feedbackId}/withdraw")
    public ApiResponse<UserFeedbackDto> withdraw(
            HttpServletRequest request, @PathVariable Long feedbackId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(feedbackService.withdrawMine(userId, feedbackId));
    }

    public record RateFeedbackRequest(
            @jakarta.validation.constraints.NotNull
            @jakarta.validation.constraints.Min(1)
            @jakarta.validation.constraints.Max(5) Integer rating,
            @jakarta.validation.constraints.Size(max = 500) String comment) {}

    // authz: self-service —— 仅可评价本人已回复反馈（归属/状态/只评一次校验在 rateMine）
    @PostMapping("/{feedbackId}/rating")
    public ApiResponse<UserFeedbackDto> rating(
            HttpServletRequest request, @PathVariable Long feedbackId,
            @Valid @RequestBody RateFeedbackRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(feedbackService.rateMine(userId, feedbackId,
                body == null ? null : body.rating(), body == null ? null : body.comment()));
    }

    public record FollowUpFeedbackRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 1000) String content) {}

    // authz: self-service —— 仅可追问本人已回复反馈（归属/状态校验在 followUpMine，落审计）
    @RateLimited(ApiRateLimitService.ACTION_FEEDBACK)
    @PostMapping("/{feedbackId}/follow-up")
    public ApiResponse<UserFeedbackDto> followUp(
            HttpServletRequest request, @PathVariable Long feedbackId,
            @Valid @RequestBody FollowUpFeedbackRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(feedbackService.followUpMine(userId, feedbackId,
                body == null ? null : body.content()));
    }

    @GetMapping("/mine")
    public ApiResponse<List<UserFeedbackDto>> mine(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(feedbackService.listMine(userId));
    }
}

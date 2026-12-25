package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.service.CustomerServiceOpsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第六轮【售后客服-后端】消费者满意度评分端点：结案/处理后一次，幂等。
 */
@RestController
@RequestMapping("/api/v2/consumer")
public class ConsumerCustomerServiceController {

    private final CustomerServiceOpsService customerServiceOpsService;

    public ConsumerCustomerServiceController(CustomerServiceOpsService customerServiceOpsService) {
        this.customerServiceOpsService = customerServiceOpsService;
    }

    public record RatingRequest(Integer rating, String comment) {
    }

    // authz: self-service —— 只允许登录态 userId 对本人可见/可评价的争议单打分（归属校验在 CustomerServiceOpsService.rateDispute）
    @PostMapping("/disputes/{id}/rating")
    public ApiResponse<CustomerServiceOpsService.RatingView> rateDispute(
            HttpServletRequest request, @PathVariable("id") String id,
            @RequestBody RatingRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(customerServiceOpsService.rateDispute(userId, id,
                body == null ? null : body.rating(), body == null ? null : body.comment()));
    }

    // authz: self-service —— 只允许登录态 userId 对本人反馈打分（归属校验在 CustomerServiceOpsService.rateFeedback）
    @PostMapping("/feedback/{id}/rating")
    public ApiResponse<CustomerServiceOpsService.RatingView> rateFeedback(
            HttpServletRequest request, @PathVariable("id") Long id,
            @RequestBody RatingRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(customerServiceOpsService.rateFeedback(userId, id,
                body == null ? null : body.rating(), body == null ? null : body.comment()));
    }
}

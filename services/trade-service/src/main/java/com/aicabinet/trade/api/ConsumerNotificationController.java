package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.NotificationDto;
import com.aicabinet.common.dto.NotifyPrefDto;
import com.aicabinet.common.dto.WeChatOfficialBindTicketDto;
import com.aicabinet.common.dto.WeChatOfficialBindingStatusDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.ConsumerNotifyPrefService;
import com.aicabinet.trade.service.NotificationService;
import com.aicabinet.trade.service.WeChatOfficialAccountBindingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/member/notifications")
public class ConsumerNotificationController {

    private final NotificationService notificationService;
    private final ConsumerNotifyPrefService notifyPrefService;
    private final WeChatOfficialAccountBindingService officialAccountBindingService;
    private final AdminAuditService auditService;
    private final AuthProperties authProperties;

    public ConsumerNotificationController(NotificationService notificationService,
                                          ConsumerNotifyPrefService notifyPrefService,
                                          WeChatOfficialAccountBindingService officialAccountBindingService,
                                          AdminAuditService auditService,
                                          AuthProperties authProperties) {
        this.notificationService = notificationService;
        this.notifyPrefService = notifyPrefService;
        this.officialAccountBindingService = officialAccountBindingService;
        this.auditService = auditService;
        this.authProperties = authProperties;
    }

    @GetMapping
    public ApiResponse<List<NotificationDto>> list(
            HttpServletRequest request,
            @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.ok(notificationService.consumerNotifications(userId(request), limit));
    }

    @GetMapping("/unread-count")
    public ApiResponse<Map<String, Long>> unreadCount(HttpServletRequest request) {
        return ApiResponse.ok(Map.of("count", notificationService.consumerUnreadCount(userId(request))));
    }

    @PostMapping("/{id}/read")
    public ApiResponse<Void> markRead(HttpServletRequest request, @PathVariable Long id) {
        notificationService.markConsumerRead(userId(request), id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/read-all")
    public ApiResponse<Void> markAllRead(HttpServletRequest request) {
        notificationService.markConsumerAllRead(userId(request));
        return ApiResponse.ok(null);
    }

    @GetMapping("/prefs")
    public ApiResponse<List<NotifyPrefDto>> prefs(HttpServletRequest request) {
        return ApiResponse.ok(notifyPrefService.getPrefs(userId(request)));
    }

    @PutMapping("/prefs")
    public ApiResponse<NotifyPrefDto> updatePref(
            HttpServletRequest request,
            @org.springframework.web.bind.annotation.RequestBody Map<String, Object> body) {
        String category = body.get("category") == null ? "" : String.valueOf(body.get("category"));
        boolean enabled = !"false".equalsIgnoreCase(String.valueOf(body.getOrDefault("enabled", "true")));
        return ApiResponse.ok(notifyPrefService.update(userId(request), category, enabled));
    }

    // authz: self-service —— 票据同时绑定登录态 userId 与浏览器 nonce Cookie，5 分钟一次性消费。
    @PostMapping("/official-account/bind-ticket")
    public ApiResponse<WeChatOfficialBindTicketDto> officialAccountBindTicket(HttpServletRequest request,
                                                                               HttpServletResponse response) {
        Long userId = userId(request);
        String browserNonce = WeChatOfficialBindingCookie.issue();
        WeChatOfficialBindTicketDto ticket = officialAccountBindingService.createTicket(userId, browserNonce);
        WeChatOfficialBindingCookie.add(response, browserNonce, authProperties.cookieSecure());
        auditService.appendLog(userId, "WECHAT_OFFICIAL_BIND_TICKET", "USER", String.valueOf(userId),
                "申请服务号通知授权票据");
        return ApiResponse.ok(ticket);
    }

    // authz: self-service —— 只清本人服务号绑定，不动小程序身份列。
    @PostMapping("/official-account/unbind")
    public ApiResponse<Void> consumerOfficialAccountUnbind(HttpServletRequest request) {
        Long userId = userId(request);
        officialAccountBindingService.unbind(userId);
        auditService.appendLog(userId, "WECHAT_OFFICIAL_UNBIND", "USER", String.valueOf(userId),
                "解除服务号通知绑定");
        return ApiResponse.ok(null);
    }

    @GetMapping("/official-account/status")
    public ApiResponse<WeChatOfficialBindingStatusDto> officialAccountStatus(HttpServletRequest request) {
        return ApiResponse.ok(officialAccountBindingService.status(userId(request)));
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

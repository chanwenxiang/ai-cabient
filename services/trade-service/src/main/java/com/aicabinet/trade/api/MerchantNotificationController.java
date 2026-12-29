package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.MerchantMeDto;
import com.aicabinet.common.dto.NotificationDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.MerchantPortalService;
import com.aicabinet.trade.service.NotificationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/merchant/notifications")
public class MerchantNotificationController {

    private final NotificationService notificationService;
    private final MerchantPortalService merchantPortalService;

    public MerchantNotificationController(NotificationService notificationService,
                                          MerchantPortalService merchantPortalService) {
        this.notificationService = notificationService;
        this.merchantPortalService = merchantPortalService;
    }

    @RequiresPermissions("merchant:portal:access")
    @GetMapping
    public ApiResponse<List<NotificationDto>> list(
            HttpServletRequest request,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String merchantId) {
        return ApiResponse.ok(notificationService.merchantNotifications(
                merchantIds(request, merchantId), userId(request), limit));
    }

    @RequiresPermissions("merchant:portal:access")
    @GetMapping("/unread-count")
    public ApiResponse<Map<String, Long>> unreadCount(
            HttpServletRequest request,
            @RequestParam(required = false) String merchantId) {
        return ApiResponse.ok(Map.of("count", notificationService.merchantUnreadCount(
                merchantIds(request, merchantId), userId(request))));
    }

    @RequiresPermissions("merchant:portal:access")
    @PostMapping("/{id}/read")
    public ApiResponse<Void> markRead(HttpServletRequest request, @PathVariable Long id,
                                      @RequestParam(required = false) String merchantId) {
        notificationService.markMerchantRead(merchantIds(request, merchantId), userId(request), id);
        return ApiResponse.ok(null);
    }

    private Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }

    /**
     * M5：消息范围跟随组织上下文——传 merchantId 只看该商户（须在绑定集内），
     * 不传聚合全部绑定商户。此前固定取 merchants.get(0)，多商户账号在其他组织
     * 视图看到的仍是第一个商户的消息、其余商户消息永远看不到。
     */
    private List<String> merchantIds(HttpServletRequest request, String merchantId) {
        MerchantMeDto me = merchantPortalService.getMe(userId(request));
        if (me == null || me.merchants() == null || me.merchants().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未绑定商户");
        }
        List<String> bound = me.merchants().stream()
                .map(com.aicabinet.common.dto.MerchantDto::merchantId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (merchantId == null || merchantId.isBlank()) {
            return bound;
        }
        String wanted = merchantId.trim();
        if (!bound.contains(wanted)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该商户消息");
        }
        return List.of(wanted);
    }
}

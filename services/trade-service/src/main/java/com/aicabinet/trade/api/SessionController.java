package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.CreateSessionRequest;
import com.aicabinet.common.dto.LiveCartDto;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.OrderViews;
import com.aicabinet.common.dto.SessionCartRequest;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.service.SessionService;
import com.aicabinet.trade.service.UserConsentLogService;
import com.fasterxml.jackson.annotation.JsonView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v2/sessions")
public class SessionController {

    private final SessionService sessionService;
    private final SecurityProperties securityProperties;
    private final UserConsentLogService consentLogService;

    public SessionController(SessionService sessionService, SecurityProperties securityProperties,
                             UserConsentLogService consentLogService) {
        this.sessionService = sessionService;
        this.securityProperties = securityProperties;
        this.consentLogService = consentLogService;
    }

    @PostMapping
    public ApiResponse<SessionDto> create(
            HttpServletRequest request,
            @Valid @RequestBody CreateSessionRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        // V611 录像单独同意服务端门禁：首次开门未勾选同意不放行（前端弹窗可被绕过，
        // 证据链不能只靠前端）。幂等重放/接管已有会话也走本端点时同样要求已同意——
        // 已开过门的用户必然已有同意行，不受影响；存量用户首次新开门会先弹勾选窗。
        if (!consentLogService.hasVideoRecordingConsent(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "VIDEO_CONSENT_REQUIRED：请先勾选同意开门录像告知");
        }
        return ApiResponse.ok(sessionService.createSession(userId, body));
    }

    @GetMapping("/{sessionId}")
    public ApiResponse<SessionDto> get(
            HttpServletRequest request,
            @PathVariable("sessionId") String sessionId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(sessionService.getSession(userId, sessionId));
    }

    @GetMapping("/active")
    public ApiResponse<SessionDto> active(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(sessionService.getActiveSession(userId));
    }

    @PostMapping("/{sessionId}/cancel")
    public ApiResponse<SessionDto> cancel(
            HttpServletRequest request,
            @PathVariable("sessionId") String sessionId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(sessionService.cancelSession(userId, sessionId));
    }

    @PutMapping("/{sessionId}/cart")
    public ApiResponse<SessionDto> updateCart(
            HttpServletRequest request,
            @PathVariable("sessionId") String sessionId,
            @Valid @RequestBody SessionCartRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(sessionService.updateSessionCart(userId, sessionId, body));
    }

    /** 演示关门结算（仅 mockEnabled 环境开放，模拟柜机上报关门事件）。 */
    @PostMapping("/{sessionId}/demo-close")
    public ApiResponse<SessionDto> demoClose(
            HttpServletRequest request,
            @PathVariable("sessionId") String sessionId) {
        if (!securityProperties.mockEnabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "演示关门结算未开启");
        }
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(sessionService.demoCloseSession(userId, sessionId));
    }

    @JsonView(OrderViews.Consumer.class)
    @GetMapping("/{sessionId}/order")
    public ApiResponse<OrderReadModel> getOrder(
            HttpServletRequest request,
            @PathVariable("sessionId") String sessionId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(sessionService.getSessionOrder(userId, sessionId));
    }

    /** 开门中实时购物车（第三方识别推送快照；结算仍以关门识别为准） */
    @GetMapping("/{sessionId}/live-cart")
    public ApiResponse<LiveCartDto> liveCart(
            HttpServletRequest request,
            @PathVariable("sessionId") String sessionId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(sessionService.getLiveCart(userId, sessionId));
    }
}

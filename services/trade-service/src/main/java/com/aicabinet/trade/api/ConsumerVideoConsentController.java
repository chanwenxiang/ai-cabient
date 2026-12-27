package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.service.UserConsentLogService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

/**
 * V611 首次开门录像单独同意（消费者面）。
 *
 * <p>GET 查当前版本是否已同意（小程序首次开门前据此决定是否弹勾选窗）；
 * POST 记录勾选同意（版本+服务端时刻落 user_consent_log，幂等）。
 * 主体只取登录态 userId，不接受 body 传 userId，防替他人伪造同意证据。
 * 未同意时 {@code SessionController#create} 服务端拒绝开门，前端弹窗只是体验层。</p>
 */
@RestController
@RequestMapping("/api/v2/consents/video-recording")
public class ConsumerVideoConsentController {

    private final UserConsentLogService consentLogService;

    public ConsumerVideoConsentController(UserConsentLogService consentLogService) {
        this.consentLogService = consentLogService;
    }

    @GetMapping
    public ApiResponse<VideoConsentView> status(HttpServletRequest request) {
        return ApiResponse.ok(view(consentLogService.videoRecordingConsentStatus(requireUserId(request))));
    }

    // authz: self-service —— 只写登录态 userId 本人的同意证据（userId 取 AuthInterceptor，不接受 body 传入），消费者自助勾选录像告知，无跨用户越权面。
    @PostMapping
    public ApiResponse<VideoConsentView> record(HttpServletRequest request,
                                                @RequestBody(required = false) RecordRequest body) {
        if (body == null || !Boolean.TRUE.equals(body.agreed())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请勾选同意录像告知后再开门");
        }
        try {
            return ApiResponse.ok(view(consentLogService.recordVideoRecordingConsent(
                    requireUserId(request), body.version())));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    // authz: self-service —— 只撤回登录态 userId 本人的录像同意，撤回后开门门禁判未同意。
    @PostMapping("/withdraw")
    public ApiResponse<VideoConsentView> withdraw(HttpServletRequest request) {
        return ApiResponse.ok(view(consentLogService.withdrawVideoRecordingConsent(
                requireUserId(request))));
    }

    private Long requireUserId(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        return userId;
    }

    private VideoConsentView view(UserConsentLogService.VideoRecordingConsentStatus status) {
        return new VideoConsentView(status.consented(), status.version(), status.consentedAt());
    }

    /** agreed 必须显式 true（勾选动作的服务端镜像）；version 为弹窗展示的文案版本。 */
    public record RecordRequest(Boolean agreed, String version) {}

    public record VideoConsentView(boolean consented, String version, Instant consentedAt) {}
}

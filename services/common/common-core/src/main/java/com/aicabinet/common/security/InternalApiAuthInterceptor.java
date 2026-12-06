package com.aicabinet.common.security;

import com.aicabinet.common.constants.InternalApiConstants;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 内部 API 共享密钥校验（trade-service / device-service 共用）。
 * 可选来源 CIDR 白名单；未配置 CIDR 时仅校验密钥。
 */
@Component
public class InternalApiAuthInterceptor implements HandlerInterceptor {

    private final InternalApiProperties internalApiProperties;

    public InternalApiAuthInterceptor(InternalApiProperties internalApiProperties) {
        this.internalApiProperties = internalApiProperties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!internalApiProperties.isConfigured()) {
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            return false;
        }
        String provided = request.getHeader(InternalApiConstants.API_KEY_HEADER);
        if (provided == null || !constantTimeEquals(provided, internalApiProperties.key())) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            return false;
        }
        // 🔴 P1-11（2026-12-05）：来源白名单**缺省 deny**。
        //
        // 原实现是 `hasCidrRestriction() && !isAllowed(...)` —— 未配置 CIDR 时整条判据短路放行，
        // 只校验 key。而 dev 的默认 key 就写在本仓库的 application.yml 与 infra/.env 里
        // （`dev-internal-key-change-me`），于是「默认 key + 空 CIDR」= **任意 IP 可调内部面**：
        // 开门、重启、模型下发、把 OPENING 单置 FAILED 并释放预授权、读任意设备视频。
        // 任一服务的 key 泄露即横向打通全部内部面。
        //
        // 现在：没配 CIDR 就拒绝，除非显式 allow-any-source（本地联调逃生阀，prod/staging 由启动校验拦）。
        if (!internalApiProperties.hasCidrRestriction()) {
            if (!internalApiProperties.allowAnySource()) {
                // 2026-12-05 实测教训：这个分支原先只 setStatus，响应是**空 body 403**。
                // P1-11 上线后 E2E 的 /internal/** 全挂，看到的就是「心跳 403、无任何原因」，
                // 排查只能翻拦截器源码。现在把成因写进 body（不泄露配置值本身）。
                deny(response, "INTERNAL_API_SOURCE_NOT_CONFIGURED");
                return false;
            }
            return true;
        }
        if (!CidrAllowlist.isAllowed(resolveClientIp(request), internalApiProperties.allowedCidrList())) {
            deny(response, "INTERNAL_API_SOURCE_DENIED");
            return false;
        }
        return true;
    }

    /** 403 统一出口：状态码 + 可诊断的 JSON body（不落 IP、不落配置值）。 */
    private static void deny(HttpServletResponse response, String reason) {
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        try {
            response.getWriter().write("{\"message\":\"" + reason + "\"}");
        } catch (java.io.IOException ignored) {
            // 写 body 失败不影响拒绝语义
        }
    }

    /**
     * M08：来源 IP 解析顺序 —— 仅当直连地址落在可信代理网段内时，才依次采用
     * 第一个合法的 X-Forwarded-For 左值 → X-Real-IP；否则一律使用 getRemoteAddr()。
     * 未配置 trusted-proxy-cidrs（默认空）时行为与旧版完全一致（只用直连地址），
     * 因此「配了 allowed-cidrs 但没配 trusted-proxy」的直连场景不受影响。
     */
    private String resolveClientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        if (internalApiProperties.hasTrustedProxy()
                && CidrAllowlist.isAllowed(remoteAddr, internalApiProperties.trustedProxyCidrList())) {
            String forwardedFor = request.getHeader("X-Forwarded-For");
            String candidate = firstValidIp(forwardedFor);
            if (candidate != null) {
                return candidate;
            }
            candidate = validIp(request.getHeader("X-Real-IP"));
            if (candidate != null) {
                return candidate;
            }
        }
        return remoteAddr;
    }

    /** 取 X-Forwarded-For 第一个左值（trim 后须为合法 IP），非法则忽略整个头。 */
    private static String firstValidIp(String xff) {
        if (xff == null || xff.isBlank()) {
            return null;
        }
        return validIp(xff.split(",")[0]);
    }

    private static String validIp(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return CidrAllowlist.isIpv4Literal(v) ? v : null;
    }

    private static boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(
                left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8));
    }
}

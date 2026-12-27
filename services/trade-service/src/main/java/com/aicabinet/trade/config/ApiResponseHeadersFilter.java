package com.aicabinet.trade.config;

import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.SessionCookieService;
import com.aicabinet.trade.support.ApiMessages;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * API 响应头与未登录面收敛（2026-12-27 未登录复测）：
 *
 * <ul>
 *   <li>此前 /api/** 响应普遍无 Cache-Control：图形验证码、401、公开配置都可被
 *       浏览器/中间缓存按启发式规则留存，验证码图片与登录态错误尤其不该进缓存。
 *       本过滤器在进入 DispatcherServlet 前预置 {@code Cache-Control: no-store}；
 *       下游确需缓存的端点（如公开媒体图）用 setHeader/ResponseEntity 显式覆盖即可。
 *   <li>内容协商可按 Accept 返回 JSON 或 YAML（Jackson YAML 转换器在类路径上），
 *       此前 Vary 只有 Origin/Access-Control-*，共享缓存可能把 YAML 变体喂给
 *       要 JSON 的客户端。预置 {@code Vary: Accept} 与下游 addHeader 的 Vary 并存。
 *   <li>405 先于鉴权可枚举端点：AuthInterceptor 是 HandlerInterceptor，方法不匹配
 *       在 handler mapping 阶段就抛 405，未登录者用错误方法即可区分「端点存在
 *       （405+Allow）/不存在（401）」。本过滤器在 DispatcherServlet 之前对受保护
 *       路径（/api/v2/** 减 WebConfig 白名单）做与 AuthInterceptor 同口径的
 *       Bearer/Cookie 校验，未登录一律先 401；已登录请求照常进入，后续拦截器
 *       仍做 CSRF/强制改密等完整校验。CORS 预检放行给框架处理（预检不带凭据，
 *       此前被 401 拦截，跨域调用在预检阶段就失败）。
 *   <li>Allow 头剔除 TRACE/CONNECT：框架默认 OPTIONS 的 Allow 含 TRACE，
 *       与实际禁用口径不一致，也给扫描器多一个指纹。
 * </ul>
 */
@Component
@Order(2)
public class ApiResponseHeadersFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final JwtService jwtService;
    private final SessionCookieService sessionCookieService;

    public ApiResponseHeadersFilter(JwtService jwtService, SessionCookieService sessionCookieService) {
        this.jwtService = jwtService;
        this.sessionCookieService = sessionCookieService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = pathWithinApplication(request);
        if (!path.startsWith("/api/")) {
            filterChain.doFilter(request, response);
            return;
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.addHeader(HttpHeaders.VARY, HttpHeaders.ACCEPT);
        if (isProtectedApiPath(path) && !isCorsPreFlight(request) && !hasValidToken(request, path)) {
            writeUnauthorized(request, response);
            return;
        }
        filterChain.doFilter(request, new AllowSanitizingResponse(response));
    }

    /** 受保护 = /api/v2/** 且不在 WebConfig 免登录白名单内（与 AuthInterceptor 覆盖面一致）。 */
    static boolean isProtectedApiPath(String path) {
        if (!path.startsWith("/api/v2/")) {
            return false;
        }
        for (String pattern : WebConfig.AUTH_EXCLUDE_PATTERNS) {
            if (pattern.endsWith("/**")) {
                String base = pattern.substring(0, pattern.length() - 3);
                if (path.equals(base) || path.startsWith(base + "/")) {
                    return false;
                }
            } else if (path.equals(pattern)) {
                return false;
            }
        }
        return true;
    }

    static boolean isCorsPreFlight(HttpServletRequest request) {
        return "OPTIONS".equalsIgnoreCase(request.getMethod())
                && request.getHeader(HttpHeaders.ORIGIN) != null
                && request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD) != null;
    }

    private boolean hasValidToken(HttpServletRequest request, String path) {
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        String token = null;
        if (auth != null && auth.startsWith(BEARER)) {
            token = auth.substring(BEARER.length());
        } else {
            token = sessionCookieService.resolveTokenForPath(request, path);
        }
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            jwtService.validateAndGetPrincipal(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void writeUnauthorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        boolean presented = (auth != null && auth.startsWith(BEARER))
                || sessionCookieService.resolveTokenForPath(request, pathWithinApplication(request)) != null;
        String message = presented ? ApiMessages.INVALID_TOKEN : ApiMessages.MISSING_TOKEN;
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String body = "{\"code\":401,\"message\":\"" + jsonEscape(message) + "\",\"data\":null}";
        response.getWriter().write(body);
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return "";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            String stripped = uri.substring(contextPath.length());
            return stripped.isEmpty() ? "/" : stripped;
        }
        return uri;
    }

    /** Allow 头剔除 TRACE/CONNECT，其余方法原样保留顺序。 */
    static String sanitizeAllow(String value) {
        if (value == null) {
            return null;
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(m -> !m.isEmpty()
                        && !"TRACE".equalsIgnoreCase(m)
                        && !"CONNECT".equalsIgnoreCase(m))
                .collect(Collectors.joining(", "));
    }

    private static final class AllowSanitizingResponse extends HttpServletResponseWrapper {
        AllowSanitizingResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void setHeader(String name, String value) {
            super.setHeader(name, HttpHeaders.ALLOW.equalsIgnoreCase(name) ? sanitizeAllow(value) : value);
        }

        @Override
        public void addHeader(String name, String value) {
            super.addHeader(name, HttpHeaders.ALLOW.equalsIgnoreCase(name) ? sanitizeAllow(value) : value);
        }
    }
}

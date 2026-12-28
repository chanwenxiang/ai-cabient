package com.aicabinet.trade.auth;

import com.aicabinet.trade.support.ApiMessages;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

@Component
public class AuthInterceptor implements HandlerInterceptor {
    private static final String BEARER = "Bearer ";

    /**
     * 首登强制改密态（JWT {@code mc} claim）下仍放行的端点：仅自助改密本身。
     * 登录/登出/刷新/验证码/忘记密码都在 {@code /api/v2/auth/**}，整体不在本拦截器范围（见 WebConfig
     * AUTH_EXCLUDE_PATTERNS），天然可用，无需在此登记。
     */
    private static final Set<String> MUST_CHANGE_ALLOWED_PATHS = Set.of(
            "/api/v2/ops/admin/rbac/me/password",
            "/api/v2/merchant/password-change"
    );

    public static final String ATTR_USER_ID = "userId";
    public static final String ATTR_ACCOUNT_TYPE = "accountType";

    private final JwtService jwtService;
    private final SessionCookieService sessionCookieService;

    public AuthInterceptor(JwtService jwtService, SessionCookieService sessionCookieService) {
        this.jwtService = jwtService;
        this.sessionCookieService = sessionCookieService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // CORS 预检不带凭据（浏览器规范），此前被本拦截器 401，跨域调用在预检阶段
        // 就失败。预检只放行给框架的 PreFlight/OPTIONS 处理：handler 若是业务
        // HandlerMethod（控制器方法会被真正执行）则不放行，仍走完整鉴权。
        if (isCorsPreFlight(request) && !isBusinessHandler(handler)) {
            return true;
        }
        String auth = request.getHeader("Authorization");
        boolean viaCookie = false;
        if (auth == null || !auth.startsWith(BEARER)) {
            String cookieToken = sessionCookieService.resolveTokenForPath(request, pathWithinApplication(request));
            if (cookieToken != null) {
                auth = BEARER + cookieToken;
                viaCookie = true;
            }
            // S2：已移除 GET ?access_token= 后备——token 会进访问日志/浏览器历史；
            // 前端下载一律走 Bearer 下载（uni.downloadFile/downloadAuthFile）或 presigned URL。
        }
        if (auth == null || !auth.startsWith(BEARER)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, ApiMessages.MISSING_TOKEN);
        }
        // CSRF 双保险：Cookie 会话的写请求必须带同源标记头（小程序走 Bearer，不受影响）。
        if (viaCookie && isStateChanging(request.getMethod()) && !isXhr(request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.CSRF_HEADER_REQUIRED);
        }
        JwtService.SessionPrincipal principal;
        try {
            principal = jwtService.validateAndGetPrincipal(auth.substring(7));
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, ApiMessages.INVALID_TOKEN);
        }
        // 首登强制改密：未改密前拒绝一切业务端点（仅放行改密本身），防止绕过前端直接调用。
        // 置于 try/catch 之外——否则这条 403 会被验签失败的 catch 吞成 401。
        if (principal.mustChangePassword() && !MUST_CHANGE_ALLOWED_PATHS.contains(pathWithinApplication(request))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PASSWORD_CHANGE_REQUIRED);
        }
        request.setAttribute(ATTR_USER_ID, principal.userId());
        request.setAttribute(ATTR_ACCOUNT_TYPE, principal.accountType());
        return true;
    }

    /**
     * 去 context-path 后的应用内路径（m-3）：白名单匹配与 Cookie 路径判定统一用该值，
     * 避免未来配置 server.servlet.context-path 后 `/api/v2/...` 精确匹配全部失配。
     */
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

    private static boolean isCorsPreFlight(HttpServletRequest request) {
        return "OPTIONS".equalsIgnoreCase(request.getMethod())
                && request.getHeader("Origin") != null
                && request.getHeader("Access-Control-Request-Method") != null;
    }

    /** 业务控制器方法（非 Spring 框架内部 handler，如 PreFlightHandler）。 */
    private static boolean isBusinessHandler(Object handler) {
        return handler instanceof org.springframework.web.method.HandlerMethod handlerMethod
                && !handlerMethod.getBeanType().getName().startsWith("org.springframework.");
    }

    private static boolean isStateChanging(String method) {
        return "POST".equalsIgnoreCase(method)
                || "PUT".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method)
                || "DELETE".equalsIgnoreCase(method);
    }

    private static boolean isXhr(HttpServletRequest request) {
        String value = request.getHeader("X-Requested-With");
        return value != null && value.toLowerCase().contains("xmlhttprequest");
    }
}

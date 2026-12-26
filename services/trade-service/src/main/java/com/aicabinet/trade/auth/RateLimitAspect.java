package com.aicabinet.trade.auth;

import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.util.ClientIpResolver;
import com.aicabinet.trade.support.ApiMessages;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@link RateLimited} 切面。Order 100：排在 PermissionAspect 之后，
 * 无权限的请求先 403、不消耗限流配额。
 *
 * <p>IP 口径与短信发码一致：走 {@code ClientIpResolver}——可信私网反代后采信
 * 网关覆写的 X-Real-IP，直连公网忽略伪造头（第11轮：forward-headers-strategy
 * 实际未配置，只信 remoteAddr 会让全平台共用网关 IP 限流桶）。
 *
 * <p>高危4 fail-closed：未知 action、IP 型 action 未登记、以及无 HTTP 请求上下文
 * 一律拒绝并告警，禁止静默不限流。存量 {@code @RateLimited} 全部标注在
 * Controller 的 HTTP 端点上（无定时任务/内部服务调用），故 {@code request == null}
 * 只可能是非 HTTP 直调或上下文丢失，拒绝不会误伤内部调用；内部逻辑如需限流应
 * 直接调用 {@link ApiRateLimitService} 的对应方法，不要挂本注解。
 * action 登记表在 {@link ApiRateLimitService#assertUserActionAllowed} /
 * {@link ApiRateLimitService#assertIpActionAllowed}，新增 action 必须先登记。
 */
@Aspect
@Component
@Order(100)
public class RateLimitAspect {

    private static final Logger log = LoggerFactory.getLogger(RateLimitAspect.class);

    private final ApiRateLimitService rateLimitService;

    public RateLimitAspect(ApiRateLimitService rateLimitService) {
        this.rateLimitService = rateLimitService;
    }

    @Before("@annotation(rateLimited)")
    public void check(RateLimited rateLimited) {
        String action = rateLimited.value();
        HttpServletRequest request = currentRequest();
        if (request == null) {
            log.warn("rate limit fail-closed: no http request context action={} ip={}",
                    action, rateLimited.ip());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "限流上下文缺失，拒绝访问");
        }
        if (rateLimited.ip() || isIpOnlyAction(action)) {
            if (!rateLimited.ip()) {
                // captcha/open_landing 是匿名 IP 型动作，误写 ip=false 时仍按 IP 限流
                // 并告警，而不是按用户限流时因无登录态静默放行。
                log.warn("rate limit action={} is ip-only but annotated ip=false, "
                        + "falling back to ip limit", action);
            }
            rateLimitService.assertIpActionAllowed(action, ClientIpResolver.resolve(request));
            return;
        }
        Object userIdAttr = request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        Long userId = userIdAttr instanceof Long id ? id : null;
        if (userId == null || userId <= 0) {
            // 用户型动作的存量端点全部需登录；无 userId 说明拦截器被绕过或标注错位，
            // 与 PermissionAspect 同口径 401，禁止以空键静默不限流。
            log.warn("rate limit fail-closed: missing userId action={}", action);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, ApiMessages.MISSING_TOKEN);
        }
        rateLimitService.assertUserActionAllowed(action, userId);
    }

    private static boolean isIpOnlyAction(String action) {
        return ApiRateLimitService.ACTION_CAPTCHA.equals(action)
                || ApiRateLimitService.ACTION_OPEN_LANDING.equals(action);
    }

    private static HttpServletRequest currentRequest() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes servletAttrs)) {
            return null;
        }
        return servletAttrs.getRequest();
    }
}

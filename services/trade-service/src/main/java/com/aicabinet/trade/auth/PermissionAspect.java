package com.aicabinet.trade.auth;

import com.aicabinet.trade.service.PermissionService;
import com.aicabinet.trade.support.ApiMessages;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

@Aspect
@Component
// 安全路2：显式高优先级，保证权限判定先于限流/导出守卫切面（无权限不消耗限流配额）。
@org.springframework.core.annotation.Order(10)
public class PermissionAspect {

    private final PermissionService permissionService;

    public PermissionAspect(PermissionService permissionService) {
        this.permissionService = permissionService;
    }

    @Before("@annotation(requiresPermissions)")
    public void checkMethod(RequiresPermissions requiresPermissions) {
        enforce(requiresPermissions);
    }

    @Before("@within(requiresPermissions) && !@annotation(com.aicabinet.trade.auth.RequiresPermissions)")
    public void checkType(RequiresPermissions requiresPermissions) {
        enforce(requiresPermissions);
    }

    private void enforce(RequiresPermissions requiresPermissions) {
        Long userId = currentUserId();
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, ApiMessages.MISSING_TOKEN);
        }
        String[] codes = requiresPermissions.value();
        // 批次B fail-closed：value() 无默认值，空数组/全空白只能是显式误写——
        // 原实现直接放行（仅验登录），注解写错即静默失去权限门。仅登录语义的端点
        // 不应挂本注解；确有存量空码调用方会在测试环境以 403 显式暴露，而非静默放行。
        if (codes == null || codes.length == 0
                || java.util.Arrays.stream(codes).allMatch(c -> c == null || c.isBlank())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "权限配置缺失，拒绝访问");
        }
        if (requiresPermissions.logical() == RequiresPermissions.Logical.OR) {
            permissionService.requireAnyPermission(userId, codes);
        } else {
            for (String code : codes) {
                permissionService.requirePermission(userId, code);
            }
        }
    }

    private static Long currentUserId() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes servletAttrs)) {
            return null;
        }
        HttpServletRequest request = servletAttrs.getRequest();
        Object userId = request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return userId instanceof Long id ? id : null;
    }
}

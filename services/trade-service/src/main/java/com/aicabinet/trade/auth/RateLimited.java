package com.aicabinet.trade.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 安全路2：端点限流标注，复用 {@code ApiRateLimitService} 既有 Redis 计数器。
 * {@code value} 取 {@code ApiRateLimitService.ACTION_*}；{@code ip=true} 时按来源 IP
 * 分钟窗（匿名端点，如图形验证码），否则按登录用户小时窗。
 * 具体上限在 ApiRateLimitService 内按动作统一维护，注解不重复写数字，避免口径漂移。
 * 仅限 HTTP 端点：未知/未登记 action、无请求上下文、无登录态（用户型）一律
 * fail-closed 拒绝并告警；新 action 须先在 ApiRateLimitService 登记再标注。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RateLimited {

    String value();

    boolean ip() default false;
}

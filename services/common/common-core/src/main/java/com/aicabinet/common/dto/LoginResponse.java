package com.aicabinet.common.dto;

public record LoginResponse(
        String token,
        Long userId,
        long expiresInSeconds,
        long serverBootEpoch,
        boolean cookieEnabled,
        boolean twoFactorRequired,
        /** 首登强制改密：true=当前为临时密码，前端须先引导改密才能进入业务；服务端由 AuthInterceptor 兜底硬拦。 */
        boolean mustChangePassword
) {}

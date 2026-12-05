package com.aicabinet.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.List;

/** 内部 API 密钥、可选来源 CIDR 白名单与可信代理网段（trade-service / device-service 共用）。 */
@ConfigurationProperties(prefix = "aicabinet.internal-api")
public record InternalApiProperties(
        String key,
        /** 逗号分隔 CIDR，如 10.0.0.0/8,172.16.0.0/12；空=不限制 */
        String allowedCidrs,
        /** M08：可信反代网段（逗号分隔 CIDR）。空=不信任 X-Forwarded-For/X-Real-IP（保持直连语义） */
        String trustedProxyCidrs,
        /**
         * P1-11：**是否允许「未配置任何 CIDR」时放行任意来源**。默认 false（缺省 deny）。
         *
         * <p>原语义是「空 CIDR = 不限制来源，只校验 key」—— 于是「默认 key + 空 CIDR」在非
         * prod/staging profile 下等于**任意 IP 可调**内部面（开门、重启、模型下发、读任意设备视频、
         * 把 OPENING 单置 FAILED 释放预授权）。key 一旦泄露（默认值就写在仓库里）横向全通。
         *
         * <p>改成显式逃生阀：只有本地联调/CI 这种「容器网段不可预知」的场景才置 true；
         * prod/staging 启动校验会拒绝 true（见 ProductionStartupValidator）。
         */
        boolean allowAnySource
) {

    public boolean isConfigured() {
        return key != null && !key.isBlank();
    }

    public List<String> allowedCidrList() {
        return splitCidrs(allowedCidrs);
    }

    public List<String> trustedProxyCidrList() {
        return splitCidrs(trustedProxyCidrs);
    }

    /**
     * 是否配置了来源 CIDR 白名单。
     *
     * <p>P1-11：**未配置 ≠ 不限制**。调用方（拦截器）在返回 false 时一律拒绝，
     * 除非 {@link #allowAnySource()} 显式为 true。历史注释写的是「未配置时不限制来源 IP
     * （本地/联调默认）」—— 正是那个默认把「默认 key + 空 CIDR」变成了任意 IP 可调的入口。
     */
    public boolean hasCidrRestriction() {
        return !allowedCidrList().isEmpty();
    }

    /** M08：仅当请求确实来自可信代理网段时才允许解析转发头。 */
    public boolean hasTrustedProxy() {
        return !trustedProxyCidrList().isEmpty();
    }

    private static List<String> splitCidrs(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}

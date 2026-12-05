package com.aicabinet.trade.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "aicabinet.cors")
public record CorsProperties(List<String> allowedOrigins) {

    /**
     * §04#24（2026-12-06）：prod 的 `${CORS_ORIGIN:}` 留空时 Spring 会注入一个**空串元素**
     * （列表形态 `[""]`）——WebConfig 会滤掉它（注释里写了「空串不是合法 origin」），但
     * ProductionStartupValidator 对空串直接抛异常 ⇒ 「同源部署留空」这个 prod yml 注释里
     * 明文支持的合法形态，反而必炸启动。归一化收敛在这里：trim + 滤空，全空 ⇒ 空列表
     * （= 同源部署，不放宽跨域），WebConfig 与 validator 两个消费方语义自然对齐。
     */
    public CorsProperties {
        allowedOrigins = allowedOrigins == null
                ? List.of()
                : allowedOrigins.stream()
                        .map(o -> o == null ? "" : o.trim())
                        .filter(o -> !o.isEmpty())
                        .toList();
    }
}

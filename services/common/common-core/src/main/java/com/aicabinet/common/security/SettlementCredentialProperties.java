package com.aicabinet.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 转发方持有的单机结算凭据（V595 一机一密启用，2026-12-24）。
 *
 * <p>trade 侧 {@code device_settlement_credential} 只存盐+哈希，明文 secret
 * 仅签发响应返回一次（ops 接口 POST /api/v2/ops/admin/devices/{deviceId}/settlement-credential）；
 * 运营把明文注入该柜机对应的转发方（jiangyi-gateway / device-service）部署配置，
 * 调用结算端点（edge-results / door-event / gravity-deltas）时按 body deviceId
 * 携带 {@code X-Device-Id} + {@code X-Device-Secret}，与 trade 侧
 * SettlementDeviceCredentialInterceptor 期望对齐。绝不经内部接口回取明文——
 * 持 fleet key 即可取任意单机 secret 会使一机一密失效。</p>
 *
 * <p>{@code secrets} 格式：{@code deviceId:secret} 对，逗号/分号/换行分隔，
 * 如 {@code 123456789012:abc,210987654321:def}。secret 为签发返回的
 * base64url 串（无 {@code : , ;} 与填充 {@code =}），可安全分隔。
 * 只在部署环境注入（env {@code DEVICE_SETTLEMENT_SECRETS}），不落仓库。
 * 未配置/未含某机 = 该机继续走 fleet 共享 key 回退并 WARN 计数
 * （见 {@link DeviceSettlementCredentialProvider}），逐机迁移、零停机。</p>
 */
@ConfigurationProperties(prefix = "aicabinet.settlement-credential")
public record SettlementCredentialProperties(String secrets) {

    public static SettlementCredentialProperties empty() {
        return new SettlementCredentialProperties(null);
    }
}

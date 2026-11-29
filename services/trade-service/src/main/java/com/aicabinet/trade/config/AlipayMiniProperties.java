package com.aicabinet.trade.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 支付宝**小程序**应用配置（与网页应用分开）。
 *
 * <p>小程序内支付（{@code alipay.trade.create} + 客户端 {@code my.tradePay}）必须使用
 * 小程序应用的 app_id。当前网页应用已退役，{@code app-id} 未配置时回退主应用 AppID；
 * 主应用应与小程序应用保持一致，不得拿其它应用的私钥/证书签名。
 *
 * <p>未配置时：小程序端充值/结算 fail-closed，**不**退回 wap——小程序里提交
 * HTML 表单会被支付宝客户端拦截，用户只会看到白屏，比明确报错更难排查。
 */
@ConfigurationProperties(prefix = "aicabinet.alipay.mp")
public record AlipayMiniProperties(boolean enabled, String appId) {

    public boolean isConfigured() {
        return enabled && appId != null && !appId.isBlank();
    }
}

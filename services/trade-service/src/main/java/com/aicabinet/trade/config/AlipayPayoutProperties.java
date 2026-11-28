package com.aicabinet.trade.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "aicabinet.alipay.payout")
public record AlipayPayoutProperties(
        boolean enabled,
        String certPath,
        String alipayPublicCertPath,
        String rootCertPath,
        String notifyUrl,
        String appId,
        String privateKey
) {
}

package com.aicabinet.trade.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "aicabinet.minio")
public record MinioProperties(
        String endpoint,
        String publicEndpoint,
        String accessKey,
        String secretKey,
        String bucket,
        int presignExpirySeconds
) {
    public MinioProperties {
        if (presignExpirySeconds <= 0) {
            presignExpirySeconds = 3600;
        }
        // 第13轮：配置层同步钳制上限 24h，与 MinioVideoService 签名层双保险，
        // 防运维误配超长有效期签出长效裸链（SigV4 本身最长 7 天）。
        if (presignExpirySeconds > 24 * 60 * 60) {
            presignExpirySeconds = 24 * 60 * 60;
        }
    }
}

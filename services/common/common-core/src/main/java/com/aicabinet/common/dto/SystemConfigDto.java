package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 系统配置下发 DTO。
 *
 * <p>敏感键（webhook / 签名密钥 / SMTP 密码等，见 SystemConfigService.isSensitiveKey）
 * 的 {@code configValue} 只下发掩码占位 {@code ******}，绝不下发原值；
 * {@code valueSet} 保留「是否已设置」标识，前端据此区分「已配置（掩码）」与「未配置」，
 * 不必靠猜掩码字符串。更新时原样回传掩码占位表示不修改原值。</p>
 */
public record SystemConfigDto(
        String configKey,
        String configValue,
        String description,
        Instant updatedAt,
        boolean valueSet
) {
    /** 兼容存量四参构造点：valueSet 由下发值是否非空推导（敏感键已设置时下发掩码，非空）。 */
    public SystemConfigDto(String configKey, String configValue, String description,
                           Instant updatedAt) {
        this(configKey, configValue, description, updatedAt,
                configValue != null && !configValue.isBlank());
    }
}

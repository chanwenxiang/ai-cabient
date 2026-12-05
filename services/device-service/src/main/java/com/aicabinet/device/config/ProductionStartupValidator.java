package com.aicabinet.device.config;

import com.aicabinet.common.security.InternalApiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class ProductionStartupValidator {

    private static final Logger log = LoggerFactory.getLogger(ProductionStartupValidator.class);
    private static final String DEV_INTERNAL_KEY = "dev-internal-key-change-me";

    private final Environment environment;
    private final InternalApiProperties internalApiProperties;
    private final MqttProperties mqttProperties;

    public ProductionStartupValidator(Environment environment,
                                      InternalApiProperties internalApiProperties,
                                      MqttProperties mqttProperties) {
        this.environment = environment;
        this.internalApiProperties = internalApiProperties;
        this.mqttProperties = mqttProperties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void validateProductionConfig() {
        if (!isStrictProfile()) {
            return;
        }
        requireSecret(internalApiProperties.key(), DEV_INTERNAL_KEY, "INTERNAL_API_KEY");
        // P1-11：生产/预发禁止「允许任意来源」的逃生阀（只该用于本地联调/CI）
        if ((isProdProfile() || isStagingProfile()) && internalApiProperties.allowAnySource()) {
            throw new IllegalStateException(
                    "Production/staging forbids INTERNAL_API_ALLOW_ANY_SOURCE=true for device-service "
                            + "(it would accept /internal/** from any source IP with a valid key)");
        }
        if (isProdProfile() && !internalApiProperties.hasCidrRestriction()) {
            throw new IllegalStateException(
                    "Production requires INTERNAL_API_ALLOWED_CIDRS for device-service /internal/**");
        }
        if (isStagingProfile() && !internalApiProperties.hasCidrRestriction()) {
            throw new IllegalStateException(
                    "Staging requires INTERNAL_API_ALLOWED_CIDRS for device-service /internal/**");
        }
        if (isStagingProfile()) {
            log.warn("device-service staging mode — MQTT TLS check skipped");
            return;
        }
        if (mqttProperties.broker() != null
                && mqttProperties.broker().trim().toLowerCase().startsWith("tcp://")) {
            // MA-440（2026-12-05）：TCP 豁免已撤。此前 2026-10-13 留了 MQTT_ALLOW_TCP=true 的
            // 过渡开关（当时 TLS truststore 供给链未落地、无柜机经 MQTT 接入）。现在 8883 TLS
            // 全链已通（后端 pub/evt 两个连接常驻、证书由 Let's Encrypt 续期 hook 维护），
            // 继续保留开关只会给「broker URL 被改回 tcp://」留后门，故直接硬拒绝。
            throw new IllegalStateException("Production MQTT must use ssl:// broker URL "
                    + "(plaintext tcp:// is no longer permitted; MA-440 removed the transition opt-out)");
        }
        if (!mqttProperties.hasCredentials()) {
            throw new IllegalStateException("Production requires MQTT username/password");
        }
        if ("device-service".equals(mqttProperties.clientId())) {
            throw new IllegalStateException("Production requires a unique MQTT_CLIENT_ID per deployment");
        }
        if (mqttProperties.password().length() < 16) {
            throw new IllegalStateException("MQTT_PASSWORD must be at least 16 characters in production");
        }
        log.info("device-service production configuration validated");
    }

    private boolean isStrictProfile() {
        return isProdProfile() || isStagingProfile();
    }

    private boolean isProdProfile() {
        for (String profile : environment.getActiveProfiles()) {
            if ("prod".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return false;
    }

    private boolean isStagingProfile() {
        for (String profile : environment.getActiveProfiles()) {
            if ("staging".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return "true".equalsIgnoreCase(System.getenv("AICABINET_STAGING_MODE"));
    }

    private static void requireSecret(String actual, String forbiddenDefault, String name) {
        if (actual == null || actual.isBlank() || forbiddenDefault.equals(actual)) {
            throw new IllegalStateException("Production/staging requires a strong " + name);
        }
        if (actual.length() < 32) {
            throw new IllegalStateException(name + " must be at least 32 characters");
        }
    }
}

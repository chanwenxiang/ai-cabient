package com.aicabinet.device.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aicabinet.common.security.InternalApiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

/**
 * 钉住 device 生产门禁的 MQTT 协议约束。
 *
 * <p>2026-12-05（MA-440）：TCP 豁免已撤。8883 TLS 全链已在生产实测通过（后端 pub/evt 两个
 * 连接常驻），继续保留 {@code MQTT_ALLOW_TCP} 等于给「哪天 broker URL 被改回 tcp://」留后门。
 * 现在无论是否设置该变量，prod 只接受 {@code ssl://}。
 */
class DeviceProductionValidatorMqttTcpGateTest {

    private ProductionStartupValidator build(String brokerUrl, String allowTcp) {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        when(environment.getProperty("MQTT_ALLOW_TCP", "")).thenReturn(allowTcp);

        InternalApiProperties internalApiProperties = mock(InternalApiProperties.class);
        when(internalApiProperties.key()).thenReturn("prod-internal-key-32bytes-at-least!!");
        when(internalApiProperties.hasCidrRestriction()).thenReturn(true);

        MqttProperties mqttProperties = mock(MqttProperties.class);
        when(mqttProperties.broker()).thenReturn(brokerUrl);
        when(mqttProperties.hasCredentials()).thenReturn(true);
        when(mqttProperties.clientId()).thenReturn("device-service-prod-120.25.246.179");
        when(mqttProperties.password()).thenReturn("prod-mqtt-password-32bytes-min!!");

        return new ProductionStartupValidator(environment, internalApiProperties, mqttProperties);
    }

    @Test
    void prodTcpBrokerStillRejectedByDefault() {
        ProductionStartupValidator v = build("tcp://emqx:1883", "");
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ssl://");
    }

    /**
     * 撤豁免的负向钉：即使部署环境里还留着历史变量 {@code MQTT_ALLOW_TCP=true}，
     * 也不能放行明文 broker——否则「撤豁免」只是改了个字面量。
     */
    @Test
    void prodTcpBrokerRejectedEvenWhenLegacyOptOutVariableIsSet() {
        ProductionStartupValidator v = build("tcp://emqx:1883", "true");
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ssl://");
    }

    @Test
    void prodSslBrokerNeverRequiresOptOut() {
        ProductionStartupValidator v = build("ssl://emqx:8883", "");
        assertThatCode(v::validateProductionConfig).doesNotThrowAnyException();
    }

    /** URL 带大写/前后空格也算 tcp：判定用 trim + regionMatches，避免「tcp:// 」绕过。 */
    @Test
    void prodTcpBrokerWithLeadingSpaceIsRejected() {
        ProductionStartupValidator v = build("  tcp://emqx:1883", "");
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ssl://");
    }
}

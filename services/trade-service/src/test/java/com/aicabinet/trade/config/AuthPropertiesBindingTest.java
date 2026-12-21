package com.aicabinet.trade.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 防止 AuthProperties / SmsProperties record 多构造器导致 {@code @ConfigurationProperties} 绑定失败。
 *
 * <p>历史回归：SmsProperties 曾加 11 参便捷构造器兼容旧测试，Spring 将其绑定为 null ⇒
 * {@code authProperties.sms()} 空指针，服务在 ApplicationReadyEvent 阶段启动失败。</p>
 */
class AuthPropertiesBindingTest {

    @Test
    void bindsSmsNestedRecordWithCanonicalConstructorOnly() {
        Map<String, Object> source = new HashMap<>();
        source.put("aicabinet.auth.jwt-secret", "test-secret");
        source.put("aicabinet.auth.expiration-seconds", "3600");
        source.put("aicabinet.auth.cookie-enabled", "true");
        source.put("aicabinet.auth.cookie-secure", "false");
        source.put("aicabinet.auth.login-max-failures", "5");
        source.put("aicabinet.auth.login-lock-minutes", "15");
        source.put("aicabinet.auth.sms.mock-code", "123456");
        source.put("aicabinet.auth.sms.ttl-seconds", "300");
        source.put("aicabinet.auth.sms.provider", "aliyun");
        source.put("aicabinet.auth.sms.aliyun-access-key-id", "ak");
        source.put("aicabinet.auth.sms.aliyun-access-key-secret", "sk");
        source.put("aicabinet.auth.sms.aliyun-sign-name", "sign");
        source.put("aicabinet.auth.sms.aliyun-template-code", "SMS_1");
        source.put("aicabinet.auth.sms.aliyun-region-id", "cn-hangzhou");
        source.put("aicabinet.auth.sms.provision-enabled", "true");
        source.put("aicabinet.auth.sms.provision-template-code", "SMS_CREATE");
        source.put("aicabinet.auth.sms.provision-reset-template-code", "SMS_RESET");
        source.put("aicabinet.auth.refresh-grace-seconds", "86400");
        source.put("aicabinet.auth.max-session-seconds", "2592000");

        AuthProperties props = new Binder(new MapConfigurationPropertySource(source))
                .bind("aicabinet.auth", Bindable.of(AuthProperties.class))
                .orElseThrow(() -> new AssertionError("AuthProperties failed to bind"));

        assertNotNull(props.sms(), "sms 嵌套 record 必须绑定成功（多构造器会导致绑定为 null）");
        assertEquals("123456", props.sms().mockCode());
        assertEquals("aliyun", props.sms().provider());
        assertEquals("SMS_CREATE", props.sms().provisionTemplateCode());
        assertEquals("SMS_RESET", props.sms().provisionResetTemplateCode());
        assertTrue(props.sms().provisionEnabled());
    }
}

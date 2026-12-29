package com.aicabinet.trade.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aicabinet.common.security.InternalApiProperties;
import com.aicabinet.trade.config.AuthProperties.SmsProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

/**
 * 2026-10-13 生产首启调整（用户决策：暂不上微信/支付宝，余额-only 阶段）钉住测试：
 * <ul>
 *   <li>WECHAT_PAY_ENABLED=true 且凭据不全 ⇒ 仍硬拒绝（fail-loud 不变，负向验证）；</li>
 *   <li>WECHAT_PAY_ENABLED=false 凭据空 ⇒ 放行（WARN），身份核验/小程序同档降级；</li>
 *   <li>WECHAT_MINIAPP_ENABLED=true 且凭据不全 ⇒ 硬拒绝。</li>
 * </ul>
 */
class ProductionStartupValidatorPaymentModeTest {

    @Test
    void prodPayEnabledButUnconfiguredStillThrows() {
        ProductionStartupValidator v = build(true, false, false, false, false);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("WeChat Pay V3");
    }

    @Test
    void prodPayExplicitlyDisabledWithNoCredentialsPasses() {
        ProductionStartupValidator v = build(false, false, false, false, false);
        assertThatCode(v::validateProductionConfig).doesNotThrowAnyException();
    }

    @Test
    void prodMiniAppEnabledButUnconfiguredStillThrows() {
        ProductionStartupValidator v = build(true, true, true, false, false);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MiniApp");
    }

    @Test
    void prodPayEnabledRequiresIdentityVerifyUpstream() {
        ProductionStartupValidator v = build(true, true, false, false, false);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IDENTITY_VERIFY_BASE_URL");
    }

    @Test
    void prodPayDisabledToleratesMissingIdentityVerify() {
        ProductionStartupValidator v = build(false, false, false, false, false);
        assertThatCode(v::validateProductionConfig).doesNotThrowAnyException();
    }

    // A11：支付宝同档分级——enabled 但证书不全硬拒绝；小程序开但主应用未配硬拒绝；
    // 显式关闭放行（WARN）。
    @Test
    void prodAlipayEnabledButUnconfiguredThrows() {
        ProductionStartupValidator v = build(false, false, false, false, true, true, false, false, false);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Alipay configuration");
    }

    @Test
    void prodAlipayMpEnabledWithoutMainAppThrows() {
        ProductionStartupValidator v = build(false, false, false, false, true, false, false, true, true);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ALIPAY_MP_ENABLED=true requires Alipay main-app");
    }

    @Test
    void prodAlipayExplicitlyDisabledPasses() {
        ProductionStartupValidator v = build(false, false, false, false, true, false, false, false, false);
        assertThatCode(v::validateProductionConfig).doesNotThrowAnyException();
    }

    private static ProductionStartupValidator build(
            boolean payEnabled, boolean payConfigured,
            boolean miniappEnabled, boolean miniappConfigured,
            boolean identityConfigured) {
        return build(payEnabled, payConfigured, miniappEnabled, miniappConfigured,
                identityConfigured, false, false, false, false);
    }

    /** 全部其余凭据均为「合法生产值」，只让微信/支付宝开关与身份核验按参数变化。 */
    private static ProductionStartupValidator build(
            boolean payEnabled, boolean payConfigured,
            boolean miniappEnabled, boolean miniappConfigured,
            boolean identityConfigured,
            boolean alipayEnabled, boolean alipayConfigured,
            boolean alipayMpEnabled, boolean alipayMpConfigured) {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("prod-db-password-not-default");
        when(environment.getProperty("PUBLIC_BASE_URL", "")).thenReturn("https://admin.example.com");

        SecurityProperties securityProperties = mock(SecurityProperties.class);
        when(securityProperties.mockEnabled()).thenReturn(false);

        StagingProperties stagingProperties = mock(StagingProperties.class);
        when(stagingProperties.stagingMode()).thenReturn(false);

        InternalApiProperties internalApiProperties = mock(InternalApiProperties.class);
        when(internalApiProperties.key()).thenReturn("prod-internal-key-32bytes-at-least!!");
        when(internalApiProperties.hasCidrRestriction()).thenReturn(true);

        AuthProperties authProperties = mock(AuthProperties.class);
        when(authProperties.jwtSecret()).thenReturn("prod-jwt-secret-32bytes-at-least!!!!");
        when(authProperties.cookieEnabled()).thenReturn(true);
        when(authProperties.cookieSecure()).thenReturn(true);
        when(authProperties.sms()).thenReturn(new SmsProperties(
                "482913", 300, "https://sms.example.com/send",
                "webhook", null, null, null, null, null, null, null, null));

        WeChatPayProperties weChatPayProperties = mock(WeChatPayProperties.class);
        when(weChatPayProperties.enabled()).thenReturn(payEnabled);
        when(weChatPayProperties.isConfigured()).thenReturn(payEnabled && payConfigured);
        when(weChatPayProperties.platformCert()).thenReturn("");
        when(weChatPayProperties.platformCertAutoFetch()).thenReturn(true);

        WeChatMiniAppProperties weChatMiniAppProperties = mock(WeChatMiniAppProperties.class);
        when(weChatMiniAppProperties.enabled()).thenReturn(miniappEnabled);
        when(weChatMiniAppProperties.isConfigured()).thenReturn(miniappEnabled && miniappConfigured);


        MinioProperties minioProperties = mock(MinioProperties.class);
        when(minioProperties.accessKey()).thenReturn("prod-minio-user");
        when(minioProperties.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");

        CorsProperties corsProperties = mock(CorsProperties.class);
        when(corsProperties.allowedOrigins()).thenReturn(List.of("https://kuangfuquan.com"));

        ProfitSharingProperties profitSharingProperties = mock(ProfitSharingProperties.class);
        when(profitSharingProperties.enabled()).thenReturn(false);

        PayScoreProperties payScoreProperties = mock(PayScoreProperties.class);
        when(payScoreProperties.enabled()).thenReturn(false);

        ReconciliationProperties reconciliationProperties = mock(ReconciliationProperties.class);
        when(reconciliationProperties.mockEnabled()).thenReturn(false);
        when(reconciliationProperties.scheduledEnabled()).thenReturn(true);

        CheckoutProperties checkoutProperties = mock(CheckoutProperties.class);
        when(checkoutProperties.balanceOnly()).thenReturn(true);

        LineWithdrawProperties lineWithdrawProperties = mock(LineWithdrawProperties.class);
        when(lineWithdrawProperties.mockEnabled()).thenReturn(false);

        MerchantWithdrawProperties merchantWithdrawProperties = mock(MerchantWithdrawProperties.class);
        when(merchantWithdrawProperties.mockEnabled()).thenReturn(false);

        IdentityVerifyProperties identityVerifyProperties = mock(IdentityVerifyProperties.class);
        when(identityVerifyProperties.isConfigured()).thenReturn(identityConfigured);

        AlipayProperties alipayProperties = mock(AlipayProperties.class);
        when(alipayProperties.enabled()).thenReturn(alipayEnabled);
        when(alipayProperties.isConfigured()).thenReturn(alipayEnabled && alipayConfigured);

        AlipayMiniProperties alipayMiniProperties = mock(AlipayMiniProperties.class);
        when(alipayMiniProperties.enabled()).thenReturn(alipayMpEnabled);
        when(alipayMiniProperties.isConfigured()).thenReturn(alipayMpEnabled && alipayMpConfigured);

        return new ProductionStartupValidator(
                environment,
                securityProperties,
                stagingProperties,
                internalApiProperties,
                authProperties,
                weChatPayProperties,
                weChatMiniAppProperties,
                minioProperties,
                corsProperties,
                profitSharingProperties,
                payScoreProperties,
                reconciliationProperties,
                checkoutProperties,
                lineWithdrawProperties,
                merchantWithdrawProperties,
                identityVerifyProperties,
                alipayProperties,
                alipayMiniProperties);
    }
}

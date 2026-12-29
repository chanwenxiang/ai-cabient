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

class ProductionStartupValidatorTest {

    /** 最近一次 buildValidator(...) 造出的对账属性桩：用例可改桩后复验启动校验的分支。 */
    private ReconciliationProperties lastReconciliationProperties;

    /** 最近一次 buildValidator(...) 造出的支付分/微信支付属性桩：支付分校验用例改桩复验。 */
    private PayScoreProperties lastPayScoreProperties;
    private WeChatPayProperties lastWeChatPayProperties;
    private AlipayProperties lastAlipayProperties;
    private AlipayMiniProperties lastAlipayMiniProperties;

    @Test
    void prodRejectsBuiltInMockSmsCode() {
        ProductionStartupValidator validator = buildValidator("prod", "123456", true, true);
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mock SMS code");
    }

    @Test
    void prodRequiresSecureCookie() {
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, false);
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUTH_COOKIE_SECURE");
    }

    @Test
    void prodRequiresCookieEnabled() {
        ProductionStartupValidator validator = buildValidator("prod", "482913", false, true);
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUTH_COOKIE_ENABLED");
    }

    @Test
    void stagingRequiresCookieEnabled() {
        ProductionStartupValidator validator = buildValidator("staging", "482913", false, true);
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUTH_COOKIE_ENABLED");
    }

    @Test
    void prodAcceptsRealSmsCodeWithSecureCookie() {
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        validator.validateProductionConfig();
    }

    @Test
    void unknownProfileRejectsBuiltInDevSecrets() {
        // MA-322：uat / 空 profile 以前整段跳过校验（只认 prod/staging）⇒ 默认 JWT/内部 key 可上线
        ProductionStartupValidator validator = buildValidator(
                "uat", "482913", true, true,
                "ai-cabinet-dev-secret-key-32bytes!!", "dev-internal-key-change-me");
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void devProfileAllowsBuiltInDevSecrets() {
        // dev 是显式的本地 profile：允许默认值，仍走 warn 早退
        ProductionStartupValidator validator = buildValidator(
                "dev", "123456", false, false,
                "ai-cabinet-dev-secret-key-32bytes!!", "dev-internal-key-change-me");
        validator.validateProductionConfig();
    }

    @Test
    void prodAcceptsAliyunSmsWithoutWebhook() {
        // 2026-10-20 短信双轨：只配阿里云四件套、无 webhook URL ⇒ 合法生产配置（生产实证曾被误拦）
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("prod-minio-user");
        when(minio.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");
        SmsProperties aliyunOnly = new SmsProperties(
                null, 300, null,
                "aliyun", "LTAI-ak", "aliyun-sk-at-least-16ch", "深圳前海易购科创智能设备", "SMS_512651638", "cn-hangzhou",
                null, null, null);
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidrSms(
                environment, minio, List.of("https://ops.example.com"), true, aliyunOnly);
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("prod-db-password-not-default");
        v.validateProductionConfig();
    }

    @Test
    void prodRejectsMissingSmsChannel() {
        // 2026-10-20 短信双轨：webhook 与阿里云都没配 ⇒ 仍 fail-closed（消息改双轨口径）
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("prod-minio-user");
        when(minio.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");
        SmsProperties none = new SmsProperties(
                null, 300, null, "webhook", null, null, null, null, null, null, null, null);
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidrSms(
                environment, minio, List.of("https://ops.example.com"), true, none);
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("prod-db-password-not-default");
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("requires an SMS channel");
    }

    @Test
    void prodAcceptsWithSeedEnvNoneExplicit() {
        // AU-177：seed_env 显式 none（application-prod.yml 硬编码形态）⇒ 正常通过
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("prod-minio-user");
        when(minio.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidr(
                environment, minio, List.of("https://ops.example.com"), true);
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("prod-db-password-not-default");
        when(environment.getProperty("aicabinet.seed_env")).thenReturn("none");
        v.validateProductionConfig();
    }

    @Test
    void prodRejectsSeedEnvNotNone() {
        // AU-177：seed_env 被改动/env 覆盖为非 none ⇒ 演示超管会带全家上生产，fail-fast
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("prod-minio-user");
        when(minio.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidr(
                environment, minio, List.of("https://ops.example.com"), true);
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("prod-db-password-not-default");
        when(environment.getProperty("aicabinet.seed_env")).thenReturn("local");
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SEED_ENV=none");
    }

    @Test
    void prodRejectsDefaultDatasourcePassword() {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("prod-minio-user");
        when(minio.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidr(
                environment, minio, List.of("https://ops.example.com"), true);
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("aicabinet");
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SPRING_DATASOURCE_PASSWORD");
    }

    @Test
    void prodRejectsDefaultMinioCredentials() {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("minioadmin");
        when(minio.secretKey()).thenReturn("changed-secret-key-32bytes!!!!!");
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidr(
                environment, minio, List.of("https://ops.example.com"), true);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MinIO");
    }

    @Test
    void prodRejectsLocalhostCors() {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("prod-minio-user");
        when(minio.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidr(
                environment, minio, List.of("http://localhost:5173", "https://ops.example.com"), true);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CORS_ORIGIN");
    }

    @Test
    void prodRejectsEmptyInternalCidr() {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});
        MinioProperties minio = mock(MinioProperties.class);
        when(minio.accessKey()).thenReturn("prod-minio-user");
        when(minio.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");
        ProductionStartupValidator v = buildValidatorWithMinioCorsCidr(
                environment, minio, List.of("https://ops.example.com"), false);
        assertThatThrownBy(v::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INTERNAL_API_ALLOWED_CIDRS");
    }

    /**
     * F1（收敛计划 2026-11-17）：生产关闭对账调度必须**拒绝启动**。
     * 否则每日对账照跑但只落 SKIPPED，运营台显示「有执行记录」，而「渠道已扣/本地未记」的
     * 差异从此无人收口 —— 静默程度与彻底停跑完全相同。
     */
    @Test
    void prodRejectsReconciliationScheduledDisabled() {
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        when(lastReconciliationProperties.scheduledEnabled()).thenReturn(false);

        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RECON_SCHEDULED_ENABLED");
    }

    /**
     * 拿到微信下发的 service_id + 微信支付 V3 已配置即可开启支付分：旧口径还要求
     * PAYSCORE_LIVE_CHARGE_ENABLED + 一个并不存在的代扣网关，合法配置被拦成启动失败。
     */
    @Test
    void prodAcceptsPayScoreWithServiceIdWithoutChargeGateway() {
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        when(lastPayScoreProperties.enabled()).thenReturn(true);
        when(lastPayScoreProperties.hasServiceId()).thenReturn(true);
        when(lastPayScoreProperties.liveChargeEnabled()).thenReturn(false);
        when(lastPayScoreProperties.hasChargeGateway()).thenReturn(false);
        when(lastWeChatPayProperties.enabled()).thenReturn(true);
        when(lastWeChatPayProperties.isConfigured()).thenReturn(true);

        validator.validateProductionConfig();
    }

    @Test
    void prodRejectsPayScoreEnabledWithoutServiceId() {
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        when(lastPayScoreProperties.enabled()).thenReturn(true);
        when(lastPayScoreProperties.hasServiceId()).thenReturn(false);

        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PAYSCORE_SERVICE_ID");
    }

    @Test
    void prodRejectsPayScoreEnabledWithoutWeChatPay() {
        // 支付分开、微信支付关：签约/创单/完结无 V3 通道，仍 fail-closed（消息指明支付分前置）
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        when(lastPayScoreProperties.enabled()).thenReturn(true);
        when(lastPayScoreProperties.hasServiceId()).thenReturn(true);
        when(lastWeChatPayProperties.enabled()).thenReturn(false);
        when(lastWeChatPayProperties.isConfigured()).thenReturn(false);

        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PAYSCORE_ENABLED=true requires WeChat Pay V3");
    }

    private ProductionStartupValidator buildValidatorWithMinioCorsCidr(
            Environment environment,
            MinioProperties minioProperties,
            List<String> corsOrigins,
            boolean hasCidr) {
        return buildValidatorWithMinioCorsCidrSms(environment, minioProperties, corsOrigins, hasCidr,
                new SmsProperties("482913", 300, "https://sms.example.com/send",
                        "webhook", null, null, null, null, null, null, null, null));
    }

    /** 2026-10-20 短信双轨：SmsProperties 可注入 aliyun-only / 双缺形态。 */
    private ProductionStartupValidator buildValidatorWithMinioCorsCidrSms(
            Environment environment,
            MinioProperties minioProperties,
            List<String> corsOrigins,
            boolean hasCidr,
            SmsProperties sms) {
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("prod-db-password-not-default");
        when(environment.getProperty("PUBLIC_BASE_URL", "")).thenReturn("https://admin.example.com");
        SecurityProperties securityProperties = mock(SecurityProperties.class);
        when(securityProperties.mockEnabled()).thenReturn(false);
        StagingProperties stagingProperties = mock(StagingProperties.class);
        when(stagingProperties.stagingMode()).thenReturn(false);
        InternalApiProperties internalApiProperties = mock(InternalApiProperties.class);
        when(internalApiProperties.key()).thenReturn("prod-internal-key-32bytes-at-least!!");
        when(internalApiProperties.hasCidrRestriction()).thenReturn(hasCidr);
        AuthProperties authProperties = mock(AuthProperties.class);
        when(authProperties.jwtSecret()).thenReturn("prod-jwt-secret-32bytes-at-least!!!!");
        when(authProperties.cookieEnabled()).thenReturn(true);
        when(authProperties.cookieSecure()).thenReturn(true);
        when(authProperties.sms()).thenReturn(sms);
        WeChatPayProperties weChatPayProperties = mock(WeChatPayProperties.class);
        when(weChatPayProperties.isConfigured()).thenReturn(true);
        when(weChatPayProperties.platformCertAutoFetch()).thenReturn(true);
        when(weChatPayProperties.platformCert()).thenReturn(null);
        WeChatMiniAppProperties weChatMiniAppProperties = mock(WeChatMiniAppProperties.class);
        when(weChatMiniAppProperties.isConfigured()).thenReturn(true);
        CorsProperties corsProperties = mock(CorsProperties.class);
        when(corsProperties.allowedOrigins()).thenReturn(corsOrigins);
        ProfitSharingProperties profitSharingProperties = mock(ProfitSharingProperties.class);
        when(profitSharingProperties.enabled()).thenReturn(false);
        PayScoreProperties payScoreProperties = mock(PayScoreProperties.class);
        lastPayScoreProperties = payScoreProperties;
        lastWeChatPayProperties = weChatPayProperties;
        when(payScoreProperties.enabled()).thenReturn(false);
        ReconciliationProperties reconciliationProperties = mock(ReconciliationProperties.class);
        lastReconciliationProperties = reconciliationProperties;
        when(reconciliationProperties.mockEnabled()).thenReturn(false);
        when(reconciliationProperties.scheduledEnabled()).thenReturn(true);
        CheckoutProperties checkoutProperties = mock(CheckoutProperties.class);
        when(checkoutProperties.balanceOnly()).thenReturn(false);
        LineWithdrawProperties lineWithdrawProperties = mock(LineWithdrawProperties.class);
        when(lineWithdrawProperties.mockEnabled()).thenReturn(false);
        MerchantWithdrawProperties merchantWithdrawProperties = mock(MerchantWithdrawProperties.class);
        when(merchantWithdrawProperties.mockEnabled()).thenReturn(false);
        IdentityVerifyProperties identityVerifyProperties = mock(IdentityVerifyProperties.class);
        when(identityVerifyProperties.isConfigured()).thenReturn(true);
        return new ProductionStartupValidator(
                environment, securityProperties, stagingProperties, internalApiProperties, authProperties,
                weChatPayProperties, weChatMiniAppProperties, minioProperties, corsProperties,
                profitSharingProperties, payScoreProperties, reconciliationProperties, checkoutProperties,
                lineWithdrawProperties, merchantWithdrawProperties, identityVerifyProperties,
                mock(AlipayProperties.class), mock(AlipayMiniProperties.class));
    }

    private ProductionStartupValidator buildValidator(
            String profile, String smsCode, boolean cookieEnabled, boolean cookieSecure) {
        return buildValidator(profile, smsCode, cookieEnabled, cookieSecure,
                "prod-jwt-secret-32bytes-at-least!!!!", "prod-internal-key-32bytes-at-least!!");
    }

    private ProductionStartupValidator buildValidator(
            String profile, String smsCode, boolean cookieEnabled, boolean cookieSecure,
            String jwtSecret, String internalKey) {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {profile});
        when(environment.getProperty("spring.datasource.password", "")).thenReturn("prod-db-password-not-default");
        when(environment.getProperty("PUBLIC_BASE_URL", "")).thenReturn("https://admin.example.com");

        SecurityProperties securityProperties = mock(SecurityProperties.class);
        when(securityProperties.mockEnabled()).thenReturn(false);

        StagingProperties stagingProperties = mock(StagingProperties.class);
        when(stagingProperties.stagingMode()).thenReturn("staging".equals(profile));

        InternalApiProperties internalApiProperties = mock(InternalApiProperties.class);
        when(internalApiProperties.key()).thenReturn(internalKey);
        when(internalApiProperties.hasCidrRestriction()).thenReturn(true);

        AuthProperties authProperties = mock(AuthProperties.class);
        when(authProperties.jwtSecret()).thenReturn(jwtSecret);
        when(authProperties.cookieEnabled()).thenReturn(cookieEnabled);
        when(authProperties.cookieSecure()).thenReturn(cookieSecure);
        when(authProperties.sms()).thenReturn(new SmsProperties(
                smsCode, 300, "https://sms.example.com/send",
                "webhook", null, null, null, null, null, null, null, null));

        WeChatPayProperties weChatPayProperties = mock(WeChatPayProperties.class);
        when(weChatPayProperties.isConfigured()).thenReturn(true);
        when(weChatPayProperties.platformCertAutoFetch()).thenReturn(true);
        when(weChatPayProperties.platformCert()).thenReturn(null);

        WeChatMiniAppProperties weChatMiniAppProperties = mock(WeChatMiniAppProperties.class);
        when(weChatMiniAppProperties.isConfigured()).thenReturn(true);


        MinioProperties minioProperties = mock(MinioProperties.class);
        when(minioProperties.accessKey()).thenReturn("prod-minio-user");
        when(minioProperties.secretKey()).thenReturn("prod-minio-secret-32bytes-at-least");

        CorsProperties corsProperties = mock(CorsProperties.class);
        when(corsProperties.allowedOrigins()).thenReturn(List.of("https://ops.example.com"));

        ProfitSharingProperties profitSharingProperties = mock(ProfitSharingProperties.class);
        when(profitSharingProperties.enabled()).thenReturn(false);

        PayScoreProperties payScoreProperties = mock(PayScoreProperties.class);
        lastPayScoreProperties = payScoreProperties;
        lastWeChatPayProperties = weChatPayProperties;
        when(payScoreProperties.enabled()).thenReturn(false);

        ReconciliationProperties reconciliationProperties = mock(ReconciliationProperties.class);
        lastReconciliationProperties = reconciliationProperties;
        when(reconciliationProperties.mockEnabled()).thenReturn(false);
        when(reconciliationProperties.scheduledEnabled()).thenReturn(true);

        CheckoutProperties checkoutProperties = mock(CheckoutProperties.class);
        when(checkoutProperties.balanceOnly()).thenReturn(false);

        LineWithdrawProperties lineWithdrawProperties = mock(LineWithdrawProperties.class);
        when(lineWithdrawProperties.mockEnabled()).thenReturn(false);

        MerchantWithdrawProperties merchantWithdrawProperties = mock(MerchantWithdrawProperties.class);
        when(merchantWithdrawProperties.mockEnabled()).thenReturn(false);

        IdentityVerifyProperties identityVerifyProperties = mock(IdentityVerifyProperties.class);
        when(identityVerifyProperties.isConfigured()).thenReturn(true);

        AlipayProperties alipayProperties = mock(AlipayProperties.class);
        lastAlipayProperties = alipayProperties;
        AlipayMiniProperties alipayMiniProperties = mock(AlipayMiniProperties.class);
        lastAlipayMiniProperties = alipayMiniProperties;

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

    @Test
    void prodRejectsAlipayEnabledButNotConfigured() {
        // A11：支付宝开启但证书未配不得带病启动（新用户授权必 503 且无启动信号）
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        when(lastAlipayProperties.enabled()).thenReturn(true);
        when(lastAlipayProperties.isConfigured()).thenReturn(false);
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Alipay configuration");
    }

    @Test
    void prodRejectsAlipayMiniEnabledWithoutMainAppConfig() {
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        when(lastAlipayMiniProperties.enabled()).thenReturn(true);
        when(lastAlipayMiniProperties.isConfigured()).thenReturn(true);
        when(lastAlipayProperties.isConfigured()).thenReturn(false);
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ALIPAY_MP_ENABLED");
    }

    @Test
    void prodRejectsAlipayCertFilesMissing() {
        // A-1：路径都填了但证书文件不存在/不可读，同样不得带病启动
        ProductionStartupValidator validator = buildValidator("prod", "482913", true, true);
        when(lastAlipayProperties.enabled()).thenReturn(true);
        when(lastAlipayProperties.isConfigured()).thenReturn(true);
        when(lastAlipayProperties.certificateFilesPresent()).thenReturn(false);
        when(lastAlipayProperties.missingCertificateConfigItems())
                .thenReturn(List.of("ALIPAY_CERT_PATH"));
        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ALIPAY_CERT_PATH")
                .hasMessageContaining("支付宝授权暂未开通");
    }

    @Test
    void stagingAlipayIncompleteWarnsNotThrows() {
        // A-1：staging 证书未配只告警不硬拒（soak），但不得静默跳过校验
        ProductionStartupValidator validator = buildValidator("staging", "482913", true, true);
        when(lastAlipayProperties.enabled()).thenReturn(true);
        when(lastAlipayProperties.isConfigured()).thenReturn(false);
        assertThatCode(validator::validateProductionConfig).doesNotThrowAnyException();
    }

    @Test
    void prodRejectsReconciliationMock() {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] {"prod"});

        SecurityProperties securityProperties = mock(SecurityProperties.class);
        when(securityProperties.mockEnabled()).thenReturn(false);

        StagingProperties stagingProperties = mock(StagingProperties.class);
        when(stagingProperties.stagingMode()).thenReturn(false);

        InternalApiProperties internalApiProperties = mock(InternalApiProperties.class);
        when(internalApiProperties.key()).thenReturn("prod-internal-key-32bytes-at-least!!");

        AuthProperties authProperties = mock(AuthProperties.class);
        when(authProperties.jwtSecret()).thenReturn("prod-jwt-secret-32bytes-at-least!!!!");
        when(authProperties.cookieEnabled()).thenReturn(true);
        when(authProperties.cookieSecure()).thenReturn(true);
        when(authProperties.sms()).thenReturn(new SmsProperties(
                "482913", 300, "https://sms.example.com/send",
                "webhook", null, null, null, null, null, null, null, null));

        ReconciliationProperties reconciliationProperties = mock(ReconciliationProperties.class);
        lastReconciliationProperties = reconciliationProperties;
        when(reconciliationProperties.mockEnabled()).thenReturn(true);
        when(reconciliationProperties.scheduledEnabled()).thenReturn(true);

        LineWithdrawProperties lineWithdrawProperties = mock(LineWithdrawProperties.class);
        when(lineWithdrawProperties.mockEnabled()).thenReturn(false);
        MerchantWithdrawProperties merchantWithdrawProperties = mock(MerchantWithdrawProperties.class);
        when(merchantWithdrawProperties.mockEnabled()).thenReturn(false);

        ProductionStartupValidator validator = new ProductionStartupValidator(
                environment,
                securityProperties,
                stagingProperties,
                internalApiProperties,
                authProperties,
                mock(WeChatPayProperties.class),
                mock(WeChatMiniAppProperties.class),
                mock(MinioProperties.class),
                mock(CorsProperties.class),
                mock(ProfitSharingProperties.class),
                mock(PayScoreProperties.class),
                reconciliationProperties,
                mock(CheckoutProperties.class),
                lineWithdrawProperties,
                merchantWithdrawProperties,
                mock(IdentityVerifyProperties.class),
                mock(AlipayProperties.class),
                mock(AlipayMiniProperties.class));

        assertThatThrownBy(validator::validateProductionConfig)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RECON_MOCK_ENABLED");
    }
}

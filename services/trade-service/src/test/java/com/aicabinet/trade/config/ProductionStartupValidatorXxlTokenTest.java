package com.aicabinet.trade.config;

import com.aicabinet.common.security.InternalApiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * XXL-JOB accessToken 严格校验：启用 XXL 的严格 profile 下，开发默认/占位/短 token 拒绝启动；
 * 未启用 XXL 不校验（无调度部署不误拦）。校验顺序在 JWT 之前，故强 token 用例以
 * 「倒在 JWT 校验」证明 XXL 段已放行。
 */
class ProductionStartupValidatorXxlTokenTest {

    private ProductionStartupValidator buildValidator(boolean xxlEnabled, String accessToken) {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[] { "prod" });
        when(environment.getProperty("aicabinet.xxljob.enabled", Boolean.class, false))
                .thenReturn(xxlEnabled);
        when(environment.getProperty("xxl.job.access-token")).thenReturn(accessToken);
        return new ProductionStartupValidator(
                environment,
                mock(SecurityProperties.class),
                mock(StagingProperties.class),
                mock(InternalApiProperties.class),
                mock(AuthProperties.class),
                mock(WeChatPayProperties.class),
                mock(WeChatMiniAppProperties.class),
                mock(MinioProperties.class),
                mock(CorsProperties.class),
                mock(ProfitSharingProperties.class),
                mock(PayScoreProperties.class),
                mock(ReconciliationProperties.class),
                mock(CheckoutProperties.class),
                mock(LineWithdrawProperties.class),
                mock(MerchantWithdrawProperties.class),
                mock(IdentityVerifyProperties.class),
                mock(AlipayProperties.class),
                mock(AlipayMiniProperties.class));
    }

    @Test
    void devDefaultTokenRejectedWhenXxlEnabled() {
        assertThatThrownBy(() -> buildValidator(true, "dev-xxl-token").validateProductionConfig())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("XXL_JOB_ACCESS_TOKEN");
    }

    @Test
    void placeholderTokenRejectedWhenXxlEnabled() {
        assertThatThrownBy(
                () -> buildValidator(true, "CHANGE-ME-xxl-access-token-32bytes-min").validateProductionConfig())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("XXL_JOB_ACCESS_TOKEN");
    }

    @Test
    void strongTokenPassesXxlCheck() {
        assertThatThrownBy(
                () -> buildValidator(true, "k7f2m9x4q8w1e6r3t5y0u2i4o6p8a0s2d4f6").validateProductionConfig())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void disabledXxlSkipsTokenCheck() {
        assertThatThrownBy(() -> buildValidator(false, "dev-xxl-token").validateProductionConfig())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }
}

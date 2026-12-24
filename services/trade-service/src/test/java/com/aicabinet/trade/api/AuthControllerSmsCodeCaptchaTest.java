package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.LoginThrottleService;
import com.aicabinet.trade.auth.SessionCookieService;
import com.aicabinet.trade.service.AuthService;
import com.aicabinet.trade.service.CaptchaService;
import com.aicabinet.trade.service.OpsTwoFactorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.*;

/**
 * A5：消费者短信发码图形验证码改为失败达阈值后才要求；
 * 无 purpose 的旧请求保持运营重置口径（静默成功防枚举），不得误伤。
 */
@ExtendWith(MockitoExtension.class)
class AuthControllerSmsCodeCaptchaTest {

    @Mock private AuthService authService;
    @Mock private JwtService jwtService;
    @Mock private CaptchaService captchaService;
    @Mock private SessionCookieService sessionCookieService;
    @Mock private OpsTwoFactorService opsTwoFactorService;
    @Mock private LoginThrottleService loginThrottleService;

    private AuthController controller;

    @BeforeEach
    void setUp() {
        controller = new AuthController(authService, jwtService, captchaService,
                sessionCookieService, opsTwoFactorService, loginThrottleService);
    }

    @Test
    void consumerPurpose_belowFailureThreshold_sendsWithoutCaptcha() {
        when(loginThrottleService.failureCount("13800000001")).thenReturn(1L);

        controller.sendSms("13800000001", null, null, "consumer", null);

        verify(captchaService, never()).verifyOrThrow(any(), any());
        verify(authService).sendSmsCode("13800000001", null);
        verify(authService, never()).sendOperatorResetSmsCode(anyString(), any());
    }

    @Test
    void consumerPurpose_atFailureThreshold_requiresCaptcha() {
        lenient().when(loginThrottleService.failureCount("13800000001")).thenReturn(2L);

        controller.sendSms("13800000001", "cid", "abcd", "consumer", null);

        verify(captchaService).verifyOrThrow("cid", "abcd");
        verify(authService).sendSmsCode("13800000001", null);
    }

    @Test
    void consumerPurpose_captchaProvided_alwaysVerified() {
        controller.sendSms("13800000001", "cid", "abcd", "consumer", null);

        verify(captchaService).verifyOrThrow("cid", "abcd");
        verify(authService).sendSmsCode("13800000001", null);
        verify(loginThrottleService, never()).failureCount(anyString());
    }

    @Test
    void noPurposeNoCaptcha_keepsOperatorResetPath() {
        controller.sendSms("13800000001", null, null, null, null);

        verify(authService).sendOperatorResetSmsCode("13800000001", null);
        verify(authService, never()).sendSmsCode(anyString(), any());
        verify(captchaService, never()).verifyOrThrow(any(), any());
    }

    @Test
    void noPurposeWithCaptcha_keepsLegacyConsumerPath() {
        controller.sendSms("13800000001", "cid", "abcd", null, null);

        verify(captchaService).verifyOrThrow("cid", "abcd");
        verify(authService).sendSmsCode("13800000001", null);
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.AdminPasswordResetRequest;
import com.aicabinet.common.dto.AlipayLoginRequest;
import com.aicabinet.common.dto.WxLoginRequest;
import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.LoginThrottleService;
import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.PhoneVerifyLogMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payment.AlipayOauthClient;
import com.aicabinet.trade.sms.SmsCodeService;
import com.aicabinet.trade.support.ServerBootMarker;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import com.aicabinet.trade.wechat.WeChatWebOAuthClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;
import com.aicabinet.trade.wechat.MiniAppTarget;

@ExtendWith(MockitoExtension.class)
class AuthConcurrencyTest {

    @Mock private UserInfoMapper userInfoRepository;
    @Mock private UserAccountMapper userAccountRepository;
    @Mock private JwtService jwtService;
    @Mock private WeChatMiniAppClient weChatMiniAppClient;
    @Mock private WeChatWebOAuthClient weChatWebOAuthClient;
    @Mock private AlipayOauthClient alipayOauthClient;
    @Mock private SmsCodeService smsCodeService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private ServerBootMarker serverBootMarker;
    @Mock private LoginThrottleService loginThrottleService;
    @Mock private PhoneVerifyLogMapper phoneVerifyLogMapper;
    @Mock private DistributedLockService distributedLockService;

    private AuthService service;

    @BeforeEach
    void setUp() {
        service = new AuthService(userInfoRepository, userAccountRepository, jwtService,
                weChatMiniAppClient, weChatWebOAuthClient, alipayOauthClient, smsCodeService,
                passwordEncoder, serverBootMarker,
                new AuthProperties("test-secret", 3600L, false, false, 5, 15, null, AuthProperties.DEFAULT_REFRESH_GRACE_SECONDS, AuthProperties.DEFAULT_MAX_SESSION_SECONDS),
                new SecurityProperties(false),
                loginThrottleService, phoneVerifyLogMapper, distributedLockService,
                new UserConsentLogService(org.mockito.Mockito.mock(com.aicabinet.trade.mapper.UserConsentLogMapper.class), null), null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void wxLogin_whenLockBusy_rejectsWithConflict() {
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult("openid-1", "sess"));
        when(distributedLockService.tryLock(
                AuthService.wxOpenIdLockKey("openid-1"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.wxLogin(new WxLoginRequest("wx-code", null, null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void alipayLogin_whenLockBusy_rejectsWithConflict() {
        when(alipayOauthClient.resolveUserId("ali-code")).thenReturn("alipay-user-1");
        when(distributedLockService.tryLock(
                AuthService.alipayUserLockKey("alipay-user-1"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.alipayLogin(new AlipayLoginRequest("ali-code")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void adminResetPassword_whenLockBusy_rejectsWithConflict() {
        UserInfo operator = new UserInfo();
        operator.setUserId(CabinetConstants.OPERATOR_USER_ID_START);
        operator.setPhoneNumber("13900000001");
        operator.setStatus("ACTIVE");
        when(userInfoRepository.findByPhoneNumber("13900000001")).thenReturn(Optional.of(operator));
        when(userInfoRepository.findById(CabinetConstants.OPERATOR_USER_ID_START)).thenReturn(Optional.of(operator));
        when(smsCodeService.verifyCode("13900000001", "123456")).thenReturn(true);
        when(distributedLockService.tryLock(
                AccountService.userAccountLockKey(CabinetConstants.OPERATOR_USER_ID_START), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminResetPassword(new AdminPasswordResetRequest(
                        "13900000001", "123456", null, null, "newpass1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }
}

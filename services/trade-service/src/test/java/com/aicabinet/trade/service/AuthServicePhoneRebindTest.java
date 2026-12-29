package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.PhoneRebindRequest;
import com.aicabinet.common.dto.PhoneRebindSendCodeRequest;
import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.LoginThrottleService;
import com.aicabinet.trade.auth.SessionRevocationService;
import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.domain.PhoneVerifyLog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.PhoneVerifyLogMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserConsentLogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payment.AlipayOauthClient;
import com.aicabinet.trade.sms.SmsCodeService;
import com.aicabinet.trade.support.ServerBootMarker;
import com.aicabinet.trade.wechat.MiniAppTarget;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import com.aicabinet.trade.wechat.WeChatWebOAuthClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** V604 手机号换绑：双验证码/微信授权、占用拒绝、审计、会话作废。 */
@ExtendWith(MockitoExtension.class)
class AuthServicePhoneRebindTest {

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
    @Mock private SessionRevocationService sessionRevocationService;

    private AuthService service;
    private UserInfo user;

    @BeforeEach
    void setUp() {
        service = new AuthService(userInfoRepository, userAccountRepository, jwtService,
                weChatMiniAppClient, weChatWebOAuthClient, alipayOauthClient, smsCodeService,
                passwordEncoder, serverBootMarker,
                new AuthProperties("test-secret", 3600L, false, false, 5, 15, null,
                        AuthProperties.DEFAULT_REFRESH_GRACE_SECONDS,
                        AuthProperties.DEFAULT_MAX_SESSION_SECONDS),
                new SecurityProperties(false),
                loginThrottleService, phoneVerifyLogMapper, distributedLockService,
                new UserConsentLogService(mock(UserConsentLogMapper.class), null), null);
        ReflectionTestUtils.setField(service, "self", service);
        ReflectionTestUtils.setField(service, "sessionRevocationService", sessionRevocationService);
        user = new UserInfo();
        user.setUserId(10001L);
        user.setPhoneNumber("13800000001");
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_CONSUMER);
        user.setStatus("ACTIVE");
    }

    private void stubRebindable() {
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13900000002")).thenReturn(List.of());
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(userInfoRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(user));
    }

    private void stubToken() {
        when(jwtService.createToken(eq(10001L), anyString(), isNull(), eq(false)))
                .thenReturn("new-token");
        when(jwtService.getExpirationSeconds()).thenReturn(3600L);
    }

    @Test
    void rebind_oldAndNewSmsCodes_successAuditsAndRevokesSessions() {
        stubRebindable();
        stubToken();
        when(smsCodeService.verifyCode("13800000001", "111111")).thenReturn(true);
        when(smsCodeService.verifyCode("13900000002", "222222")).thenReturn(true);

        var resp = service.rebindPhone(10001L,
                new PhoneRebindRequest("111111", null, "13900000002", "222222"));

        assertEquals("new-token", resp.token());
        assertEquals("13900000002", user.getPhoneNumber());
        verify(sessionRevocationService).bumpUserEpochQuietly(10001L);
        verify(userInfoRepository).save(user);
        ArgumentCaptor<PhoneVerifyLog> captor = ArgumentCaptor.forClass(PhoneVerifyLog.class);
        verify(phoneVerifyLogMapper).insert(captor.capture());
        assertEquals("PHONE_REBIND", captor.getValue().getChannel());
        assertEquals("13900000002", captor.getValue().getPhone());
    }

    @Test
    void rebind_wxPhoneCodeProvingOldPhone_successWithoutOldSms() {
        stubRebindable();
        stubToken();
        when(weChatMiniAppClient.getPhoneNumber("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn("13800000001");
        when(smsCodeService.verifyCode("13900000002", "222222")).thenReturn(true);

        service.rebindPhone(10001L,
                new PhoneRebindRequest(null, "wx-code", "13900000002", "222222"));

        assertEquals("13900000002", user.getPhoneNumber());
        verify(smsCodeService, never()).verifyCode(eq("13800000001"), anyString());
    }

    @Test
    void rebind_wxPhoneMismatch_rejectedBeforeConsumingNewCode() {
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13900000002")).thenReturn(List.of());
        when(weChatMiniAppClient.getPhoneNumber("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn("13700000003");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.rebindPhone(10001L,
                        new PhoneRebindRequest(null, "wx-code", "13900000002", "222222")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
    }

    @Test
    void rebind_newPhoneOccupied_rejectedWithCustomerServiceHint() {
        UserInfo other = new UserInfo();
        other.setUserId(20002L);
        other.setPhoneNumber("13900000002");
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13900000002")).thenReturn(List.of(other));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.rebindPhone(10001L,
                        new PhoneRebindRequest("111111", null, "13900000002", "222222")));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getMessage().contains("联系客服"));
        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
    }

    @Test
    void rebind_wrongOldCode_rejectedAndPhoneUnchanged() {
        stubRebindable();
        when(smsCodeService.verifyCode("13800000001", "000000")).thenReturn(false);

        assertThrows(ResponseStatusException.class,
                () -> service.rebindPhone(10001L,
                        new PhoneRebindRequest("000000", null, "13900000002", "222222")));
        assertEquals("13800000001", user.getPhoneNumber());
        verify(sessionRevocationService, never()).bumpUserEpoch(anyLong());
    }

    @Test
    void sendCode_newPhoneOccupied_doesNotSendSms() {
        UserInfo other = new UserInfo();
        other.setUserId(20002L);
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13900000002")).thenReturn(List.of(other));

        assertThrows(ResponseStatusException.class,
                () -> service.sendPhoneRebindCode(10001L,
                        new PhoneRebindSendCodeRequest("NEW", "13900000002")));
        verify(smsCodeService, never()).sendCode(anyString());
    }

    @Test
    void sendCode_oldTarget_sendsToBoundPhone() {
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        service.sendPhoneRebindCode(10001L, new PhoneRebindSendCodeRequest("OLD", null));
        verify(smsCodeService).sendCode("13800000001");
    }
}

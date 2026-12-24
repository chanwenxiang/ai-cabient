package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.PhoneBindRequest;
import com.aicabinet.common.dto.PhoneBindSendCodeRequest;
import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.LoginThrottleService;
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
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** A5 首次绑定手机号：占位号账号短信/微信授权绑定、占用拒绝、已绑拒绝、审计。 */
@ExtendWith(MockitoExtension.class)
class AuthServicePhoneBindTest {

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
        user = new UserInfo();
        user.setUserId(10001L);
        user.setPhoneNumber("wx10001");
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_CONSUMER);
        user.setStatus("ACTIVE");
    }

    private void stubBindable() {
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13800000001")).thenReturn(List.of());
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(userInfoRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(user));
    }

    @Test
    void bind_smsCode_successAuditsSmsChannel() {
        stubBindable();
        when(smsCodeService.verifyCode("13800000001", "111111")).thenReturn(true);

        service.bindPhone(10001L, new PhoneBindRequest("13800000001", "111111", null));

        assertEquals("13800000001", user.getPhoneNumber());
        verify(userInfoRepository).save(user);
        ArgumentCaptor<PhoneVerifyLog> captor = ArgumentCaptor.forClass(PhoneVerifyLog.class);
        verify(phoneVerifyLogMapper).insert(captor.capture());
        assertEquals("SMS", captor.getValue().getChannel());
        assertEquals("13800000001", captor.getValue().getPhone());
    }

    @Test
    void bind_wxPhoneCode_usesServerExchangedPhoneNotClientPlaintext() {
        stubBindable();
        when(weChatMiniAppClient.getPhoneNumber("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn("13800000001");

        service.bindPhone(10001L, new PhoneBindRequest("13999999999", null, "wx-code"));

        assertEquals("13800000001", user.getPhoneNumber());
        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
        ArgumentCaptor<PhoneVerifyLog> captor = ArgumentCaptor.forClass(PhoneVerifyLog.class);
        verify(phoneVerifyLogMapper).insert(captor.capture());
        assertEquals("WECHAT", captor.getValue().getChannel());
    }

    @Test
    void bind_phoneOccupied_rejectedBeforeVerifyingCode() {
        UserInfo other = new UserInfo();
        other.setUserId(20002L);
        other.setPhoneNumber("13800000001");
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13800000001")).thenReturn(List.of(other));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.bindPhone(10001L,
                        new PhoneBindRequest("13800000001", "111111", null)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("wx10001", user.getPhoneNumber());
        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
    }

    @Test
    void bind_alreadyHasRealPhone_rejectedUseRebind() {
        user.setPhoneNumber("13700000003");
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.bindPhone(10001L,
                        new PhoneBindRequest("13800000001", "111111", null)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(smsCodeService, never()).verifyCode(anyString(), anyString());
    }

    @Test
    void bind_wrongSmsCode_rejectedAndPhoneUnchanged() {
        stubBindable();
        when(smsCodeService.verifyCode("13800000001", "000000")).thenReturn(false);

        assertThrows(ResponseStatusException.class,
                () -> service.bindPhone(10001L,
                        new PhoneBindRequest("13800000001", "000000", null)));
        assertEquals("wx10001", user.getPhoneNumber());
        verify(userInfoRepository, never()).save(any());
    }

    @Test
    void sendCode_occupiedPhone_doesNotSendSms() {
        UserInfo other = new UserInfo();
        other.setUserId(20002L);
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13800000001")).thenReturn(List.of(other));

        assertThrows(ResponseStatusException.class,
                () -> service.sendPhoneBindCode(10001L,
                        new PhoneBindSendCodeRequest("13800000001")));
        verify(smsCodeService, never()).sendCode(anyString());
    }

    @Test
    void sendCode_placeholderAccount_sends() {
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(user));
        when(userInfoRepository.findAllByPhoneNumber("13800000001")).thenReturn(List.of());

        service.sendPhoneBindCode(10001L, new PhoneBindSendCodeRequest("13800000001"));

        verify(smsCodeService).sendCode("13800000001");
    }
}

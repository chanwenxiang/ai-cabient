package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.LoginRequest;
import com.aicabinet.common.dto.PasswordLoginRequest;
import com.aicabinet.common.dto.LoginResponse;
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
import com.aicabinet.trade.support.ApiMessages;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.aicabinet.trade.wechat.MiniAppTarget;

/**
 * C13 / H22 / H23：微信登录手机号必须服务端换取；短信验证码登录接入 2FA；刷新会话校验停用账号。
 */
@ExtendWith(MockitoExtension.class)
class AuthServicePhoneAndTwoFactorTest {

    private static final String OPEN_ID = "openid-1";
    private static final String PHONE = "13800138000";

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
        ReflectionTestUtils.setField(service, "self", service);
        // 手机号统一占用锁：fail-closed 下按 key 精确 stubbing 漏掉 PhoneOccupancyLockKeys 会 409
        org.mockito.Mockito.lenient().when(distributedLockService
                        .tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
    }

    private UserInfo consumerUser() {
        UserInfo user = new UserInfo();
        user.setUserId(100L);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_CONSUMER);
        user.setPhoneNumber(PHONE);
        user.setStatus("ACTIVE");
        return user;
    }

    private void stubSuccessfulLoginOrCreate(UserInfo user) {
        when(distributedLockService.tryLock(AuthService.wxOpenIdLockKey(OPEN_ID), 60L, 5L)).thenReturn(true);
        when(userInfoRepository.findByWxOpenId(OPEN_ID)).thenReturn(Optional.empty());
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(userInfoRepository.findByIdForUpdate(user.getUserId())).thenReturn(Optional.of(user));
        when(jwtService.createToken(eq(user.getUserId()), eq(CabinetConstants.ACCOUNT_TYPE_CONSUMER), any(), anyBoolean())).thenReturn("token");
        when(jwtService.getExpirationSeconds()).thenReturn(3600L);
    }

    // ---- DC-10（2026-10-19 拍板）：status 是登录闸门——INACTIVE/DELETED 消费者登录即拒 ----

    @Test
    void smsLogin_inactiveConsumer_forbidden_dc10() {
        UserInfo user = consumerUser();
        user.setStatus("INACTIVE");
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.login(new LoginRequest(PHONE, "123456", null)));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(jwtService, never()).createToken(anyLong(), anyString(), any(), anyBoolean());
    }

    @Test
    void passwordLogin_inactiveConsumer_forbidden_dc10() {
        UserInfo user = consumerUser();
        user.setStatus("INACTIVE");
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.loginByPassword(new PasswordLoginRequest(PHONE, "pw", null, null)));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    void wxLogin_openIdMatchedDeletedAccount_forbidden_dc10() {
        UserInfo user = consumerUser();
        user.setStatus("DELETED");
        user.setWxOpenId(OPEN_ID);
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        when(distributedLockService.tryLock(AuthService.wxOpenIdLockKey(OPEN_ID), 60L, 5L)).thenReturn(true);
        when(userInfoRepository.findByWxOpenId(OPEN_ID)).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.wxLogin(new WxLoginRequest("wx-code", null, null)));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(jwtService, never()).createToken(anyLong(), anyString(), any(), anyBoolean());
    }

    @Test
    void smsLogin_activeConsumer_stillPassesGate_dc10() {
        // 反向钉住：ACTIVE 账号不被闸门误伤
        UserInfo user = consumerUser();
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(smsCodeService.verifyCode(PHONE, "123456")).thenReturn(true);
        when(jwtService.createToken(eq(user.getUserId()), eq(CabinetConstants.ACCOUNT_TYPE_CONSUMER), any(), anyBoolean())).thenReturn("token");
        when(jwtService.getExpirationSeconds()).thenReturn(3600L);

        LoginResponse response = service.login(new LoginRequest(PHONE, "123456", null));

        assertEquals(user.getUserId(), response.userId());
    }

    @Test
    void wxLogin_withPhoneCode_bindsServerResolvedPhoneNumber() {
        // C13：phoneCode 非空时走服务端 getuserphonenumber，绑定的是换来的手机号
        UserInfo user = consumerUser();
        stubSuccessfulLoginOrCreate(user);
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        when(weChatMiniAppClient.getPhoneNumber("phone-code", MiniAppTarget.CONSUMER)).thenReturn(PHONE);

        LoginResponse response = service.wxLogin(new WxLoginRequest("wx-code", null, "phone-code"));

        assertEquals(user.getUserId(), response.userId());
        verify(userInfoRepository).save(user);
        assertEquals(OPEN_ID, user.getWxOpenId());
    }

    @Test
    void wxLogin_clientPhoneWithoutCode_rejectedWhenNotMock() {
        // C13：mock 关闭时，客户端明文 phoneNumber 无授权码 → 拒绝（防知手机号即可接管账号）
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.wxLogin(new WxLoginRequest("wx-code", PHONE, null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("需提供手机号授权码", ex.getReason());
        verify(weChatMiniAppClient, never()).getPhoneNumber(anyString(), any());
    }

    @Test
    void wxLogin_clientPhoneWithoutCode_allowedWhenMock() {
        // dev 兼容：mock 开启时允许沿用请求体 phoneNumber，且不触发服务端换号
        UserInfo user = consumerUser();
        stubSuccessfulLoginOrCreate(user);
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        ReflectionTestUtils.setField(service, "securityProperties", new SecurityProperties(true));

        LoginResponse response = service.wxLogin(new WxLoginRequest("wx-code", PHONE, null));

        assertEquals(user.getUserId(), response.userId());
        verify(weChatMiniAppClient, never()).getPhoneNumber(anyString(), any());
    }

    @Test
    void wxLogin_phoneCodeResolvedEmpty_rejected() {
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        when(weChatMiniAppClient.getPhoneNumber("phone-code", MiniAppTarget.CONSUMER)).thenReturn("");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.wxLogin(new WxLoginRequest("wx-code", null, "phone-code")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void adminLogin_totpEnabled_returnsChallengeInsteadOfToken() {
        // H22：短信验证码后台登录也必须过 2FA，不得直接签发正式 token
        UserInfo operator = operatorUser();
        operator.setTotpEnabled(true);
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(operator));
        when(smsCodeService.verifyCode(PHONE, "123456")).thenReturn(true);
        when(userInfoRepository.findById(operator.getUserId())).thenReturn(Optional.of(operator));
        when(jwtService.createTwoFactorChallengeToken(operator.getUserId())).thenReturn("challenge");

        LoginResponse response = service.adminLogin(new LoginRequest(PHONE, "123456", null));

        assertEquals("challenge", response.token());
        assertEquals(operator.getUserId(), response.userId());
        assertTrue(response.twoFactorRequired());
        verify(jwtService).createTwoFactorChallengeToken(operator.getUserId());
        verify(jwtService, never()).createToken(anyLong(), anyString(), any(), anyBoolean());
    }

    @Test
    void adminLogin_totpDisabled_returnsSessionToken() {
        UserInfo operator = operatorUser();
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(operator));
        when(smsCodeService.verifyCode(PHONE, "123456")).thenReturn(true);
        when(jwtService.createToken(eq(operator.getUserId()), eq(CabinetConstants.ACCOUNT_TYPE_OPERATOR), any(), anyBoolean()))
                .thenReturn("session-token");
        when(jwtService.getExpirationSeconds()).thenReturn(3600L);
        when(userInfoRepository.findById(operator.getUserId())).thenReturn(Optional.of(operator));

        LoginResponse response = service.adminLogin(new LoginRequest(PHONE, "123456", null));

        assertEquals("session-token", response.token());
        assertFalse(response.twoFactorRequired());
        verify(jwtService, never()).createTwoFactorChallengeToken(anyLong());
    }

    @Test
    void refreshSession_inactiveAccount_forbidden() {
        // H23：停用账号不得续期
        UserInfo user = consumerUser();
        user.setStatus("INACTIVE");
        when(userInfoRepository.findById(100L)).thenReturn(Optional.of(user));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.refreshSession(100L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals(ApiMessages.ACCOUNT_DISABLED, ex.getReason());
        verify(jwtService, never()).createToken(anyLong(), anyString(), any(), anyBoolean());
    }

    // ---- MA-371（2026-11-20 真机验收）：既有 openid 账号 + 一键授权手机号必须补绑 ----

    private UserInfo guestByOpenId() {
        UserInfo user = new UserInfo();
        user.setUserId(100L);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_CONSUMER);
        // 游客占位符：createWxConsumer 落库值
        user.setPhoneNumber("wx100");
        user.setWxOpenId(OPEN_ID);
        user.setStatus("ACTIVE");
        return user;
    }

    private void stubExistingOpenIdAccount(UserInfo user) {
        when(distributedLockService.tryLock(AuthService.wxOpenIdLockKey(OPEN_ID), 60L, 5L)).thenReturn(true);
        when(userInfoRepository.findByWxOpenId(OPEN_ID)).thenReturn(Optional.of(user));
    }

    private void stubTokenFor(UserInfo user) {
        when(jwtService.createToken(eq(user.getUserId()), eq(CabinetConstants.ACCOUNT_TYPE_CONSUMER), any(), anyBoolean())).thenReturn("token");
        when(jwtService.getExpirationSeconds()).thenReturn(3600L);
    }

    @Test
    void wxLogin_existingOpenIdAccount_bindsAuthorizedPhone_ma371() {
        // 缺陷复现：老账号（openid 已存在、手机号还是 wx{id} 占位）走一键授权，手机号必须落库
        UserInfo user = guestByOpenId();
        stubExistingOpenIdAccount(user);
        stubTokenFor(user);
        when(userInfoRepository.findByIdForUpdate(user.getUserId())).thenReturn(Optional.of(user));
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        when(weChatMiniAppClient.getPhoneNumber("phone-code", MiniAppTarget.CONSUMER)).thenReturn(PHONE);
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());

        LoginResponse response = service.wxLogin(new WxLoginRequest("wx-code", null, "phone-code"));

        assertEquals(user.getUserId(), response.userId());
        assertEquals(PHONE, user.getPhoneNumber());
        verify(userInfoRepository).save(user);
        verify(phoneVerifyLogMapper).insert(any());
    }

    @Test
    void wxLogin_existingOpenIdAccountWithoutPhoneCode_keepsPlaceholder_ma371() {
        // 反向钉住：没授权手机号的普通登录不得改动账号手机号
        UserInfo user = guestByOpenId();
        stubExistingOpenIdAccount(user);
        stubTokenFor(user);
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));

        service.wxLogin(new WxLoginRequest("wx-code", null, null));

        assertEquals("wx100", user.getPhoneNumber());
        verify(userInfoRepository, never()).save(user);
    }

    @Test
    void wxLogin_existingOpenIdAccountWithRealPhone_doesNotRebind_ma371() {
        // 已有真实手机号：不静默换绑（换绑属账号所有权变更，需独立入口）
        UserInfo user = guestByOpenId();
        user.setPhoneNumber(PHONE);
        stubExistingOpenIdAccount(user);
        stubTokenFor(user);
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        when(weChatMiniAppClient.getPhoneNumber("phone-code", MiniAppTarget.CONSUMER)).thenReturn("13900139000");

        service.wxLogin(new WxLoginRequest("wx-code", null, "phone-code"));

        assertEquals(PHONE, user.getPhoneNumber());
        verify(userInfoRepository, never()).save(user);
    }

    @Test
    void wxLogin_authorizedPhoneOwnedByAnotherAccount_conflict_ma371() {
        // 授权手机号已被别的账号占用 ⇒ 409 拒绝抢占，且不写库
        UserInfo user = guestByOpenId();
        stubExistingOpenIdAccount(user);
        UserInfo owner = consumerUser();
        owner.setUserId(200L);
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        when(weChatMiniAppClient.getPhoneNumber("phone-code", MiniAppTarget.CONSUMER)).thenReturn(PHONE);
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(owner));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.wxLogin(new WxLoginRequest("wx-code", null, "phone-code")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("wx100", user.getPhoneNumber());
        verify(userInfoRepository, never()).save(user);
    }

    @Test
    void smsLogin_operatorAccount_forbidden_noTotpBypass() {
        UserInfo operator = operatorUser();
        operator.setTotpEnabled(true);
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(operator));
        when(smsCodeService.verifyCode(PHONE, "123456")).thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.login(new LoginRequest(PHONE, "123456", null)));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(jwtService, never()).createToken(anyLong(), anyString(), any(), anyBoolean());
    }

    @Test
    void wxLogin_operatorPhone_forbidden_noTotpBypass() {
        UserInfo operator = operatorUser();
        operator.setTotpEnabled(true);
        when(distributedLockService.tryLock(AuthService.wxOpenIdLockKey(OPEN_ID), 60L, 5L)).thenReturn(true);
        when(userInfoRepository.findByWxOpenId(OPEN_ID)).thenReturn(Optional.empty());
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(operator));
        when(userInfoRepository.findByIdForUpdate(operator.getUserId())).thenReturn(Optional.of(operator));
        when(weChatMiniAppClient.code2Session("wx-code", MiniAppTarget.CONSUMER))
                .thenReturn(new WeChatMiniAppClient.Code2SessionResult(OPEN_ID, "sess"));
        when(weChatMiniAppClient.getPhoneNumber("phone-code", MiniAppTarget.CONSUMER)).thenReturn(PHONE);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.wxLogin(new WxLoginRequest("wx-code", null, "phone-code")));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(jwtService, never()).createToken(anyLong(), anyString(), any(), anyBoolean());
    }

    // ---- A-1（2026-12-29）：支付宝新用户降级短信登录须有注册路径 ----

    @Test
    void sendSmsCode_unregisteredPhone_sendsCode_a1() {
        // 改前 requireExistingUser 在发码一步拒未注册号，降级路径是死胡同
        service.sendSmsCode(PHONE);
        verify(smsCodeService).sendCode(PHONE, null);
    }

    @Test
    void smsLogin_unregisteredPhone_registersConsumer_a1() {
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());
        when(smsCodeService.verifyCode(PHONE, "123456")).thenReturn(true);
        when(distributedLockService.tryLock(AuthService.smsRegisterLockKey(PHONE), 60L, 5L))
                .thenReturn(true);
        when(userInfoRepository.findAllByPhoneNumber(PHONE)).thenReturn(List.of());
        when(userInfoRepository.nextConsumerUserId(anyLong())).thenReturn(123L);
        when(jwtService.createToken(eq(123L), eq(CabinetConstants.ACCOUNT_TYPE_CONSUMER), any(),
                anyBoolean())).thenReturn("token");
        when(jwtService.getExpirationSeconds()).thenReturn(3600L);

        LoginResponse response = service.login(new LoginRequest(PHONE, "123456", null));

        assertEquals(123L, response.userId());
        org.mockito.ArgumentCaptor<UserInfo> captor =
                org.mockito.ArgumentCaptor.forClass(UserInfo.class);
        verify(userInfoRepository).save(captor.capture());
        assertEquals(PHONE, captor.getValue().getPhoneNumber());
        assertEquals(CabinetConstants.ACCOUNT_TYPE_CONSUMER, captor.getValue().getAccountType());
        verify(userAccountRepository).save(any());
    }

    @Test
    void adminLogin_unregisteredPhone_stillRejectedNoRegister_a1() {
        // 运营入口不注册：未注册号照旧凭证无效，且绝不建档
        when(userInfoRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());
        when(loginThrottleService.recordFailure(PHONE)).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminLogin(new LoginRequest(PHONE, "123456", null)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(userInfoRepository, never()).save(any());
        verify(jwtService, never()).createToken(anyLong(), anyString(), any(), anyBoolean());
    }

    private UserInfo operatorUser() {
        UserInfo user = new UserInfo();
        user.setUserId(CabinetConstants.OPERATOR_USER_ID_START);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_OPERATOR);
        user.setPhoneNumber(PHONE);
        user.setStatus("ACTIVE");
        return user;
    }
}

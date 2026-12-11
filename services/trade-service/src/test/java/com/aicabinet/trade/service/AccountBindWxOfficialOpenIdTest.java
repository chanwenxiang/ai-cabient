package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.identity.IdentityVerifyClient;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserConsentLogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CB-100：服务号 openid 绑定唯一性（同端一个 openid 只能绑一个账号）。
 *
 * <p>钉住三件事：① 同端（OPERATOR）已有账号绑了该 openid ⇒ 409 且不写库（否则日报会给同一个人发两条，
 * 2026-12-11 生产实锤）；② 跨端（消费者 vs 商户操作员）共用 openid 是合法场景，**有意不拦**；
 * ③ 无冲突时照常绑定。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountBindWxOfficialOpenIdTest {

    static {
        // 纯 Mockito 环境需手动注册 TableInfo 缓存（lambda 列解析依赖，惯例同 AccountDeleteOwnAccountTest）
        org.apache.ibatis.builder.MapperBuilderAssistant assistant =
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, UserInfo.class);
    }

    @Mock private UserInfoMapper userInfoRepository;
    @Mock private UserAccountMapper userAccountRepository;
    @Mock private PayScoreService payScoreService;
    @Mock private BalanceLedgerService balanceLedgerService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private IdentityVerifyClient identityVerifyClient;
    @Mock private BalanceRefundRequestMapper balanceRefundRequestMapper;
    @Mock private UserConsentLogMapper consentLogMapper;

    private AccountService service;

    @BeforeEach
    void setUp() {
        service = new AccountService(userInfoRepository, userAccountRepository,
                payScoreService, balanceLedgerService, distributedLockService, identityVerifyClient,
                balanceRefundRequestMapper, new UserConsentLogService(consentLogMapper, null), null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    private UserInfo operator(long userId) {
        UserInfo u = new UserInfo();
        u.setUserId(userId);
        u.setStatus("ACTIVE");
        u.setAccountType("OPERATOR");
        u.setPhoneNumber("13900008888");
        return u;
    }

    private UserInfo consumer(long userId) {
        UserInfo u = new UserInfo();
        u.setUserId(userId);
        u.setStatus("ACTIVE");
        u.setAccountType("CONSUMER");
        u.setPhoneNumber("13800000001");
        return u;
    }

    @Test
    void rejectsWhenSameAudienceAccountAlreadyHoldsTheOpenId() {
        when(userInfoRepository.findByIdForUpdate(100000008L)).thenReturn(Optional.of(operator(100000008L)));
        when(userInfoRepository.selectList(any())).thenReturn(List.of(operator(100000007L)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.bindWxOfficialOpenId(100000008L, "wx-app", "openid-shared"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userInfoRepository, never()).save(any(UserInfo.class));
    }

    @Test
    void allowsWhenExistingHolderIsOtherAudience() {
        UserInfo me = operator(100000007L);
        when(userInfoRepository.findByIdForUpdate(100000007L)).thenReturn(Optional.of(me));
        when(userInfoRepository.selectList(any())).thenReturn(List.of(consumer(1L)));

        service.bindWxOfficialOpenId(100000007L, "wx-app", "openid-shared");

        assertEquals("openid-shared", me.getWxOfficialOpenId());
        assertEquals("wx-app", me.getWxOfficialAppId());
        verify(userInfoRepository).save(me);
    }

    @Test
    void bindsWhenNobodyElseHoldsTheOpenId() {
        UserInfo me = operator(100000007L);
        when(userInfoRepository.findByIdForUpdate(100000007L)).thenReturn(Optional.of(me));
        when(userInfoRepository.selectList(any())).thenReturn(List.of());

        service.bindWxOfficialOpenId(100000007L, "wx-app", "openid-x");

        assertEquals("openid-x", me.getWxOfficialOpenId());
        assertEquals("wx-app", me.getWxOfficialAppId());
        verify(userInfoRepository).save(me);
    }

    @Test
    void legacyNullAccountTypeFallsBackToUserIdRange() {
        // account_type 为空的历史数据按 userId 号段判端：>= OPERATOR_USER_ID_START 视为商户端。
        UserInfo me = new UserInfo();
        me.setUserId(100000008L);
        me.setStatus("ACTIVE");
        me.setAccountType(null);
        when(userInfoRepository.findByIdForUpdate(100000008L)).thenReturn(Optional.of(me));
        UserInfo other = new UserInfo();
        other.setUserId(100000007L);
        other.setStatus("ACTIVE");
        other.setAccountType(null);
        when(userInfoRepository.selectList(any())).thenReturn(List.of(other));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.bindWxOfficialOpenId(100000008L, "wx-app", "openid-shared"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(userInfoRepository, never()).save(any(UserInfo.class));
    }
}

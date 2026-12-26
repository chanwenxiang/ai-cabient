package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserConsentLog;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.identity.IdentityVerifyClient;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserConsentLogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.AuditPiiMask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第19轮A面（数据生命周期/隐私）：注销残留清理、审计脱敏列名补漏、录像同意撤回。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Round19PrivacyLifecycleTest {

    static {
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
    @Mock private JdbcTemplate jdbcTemplate;

    @Test
    void deleteOwnAccount_wipesResidualPersonalData() {
        UserInfo user = new UserInfo();
        user.setUserId(100L);
        user.setPhoneNumber("13800001234");
        user.setWxOpenId("openid-x");
        user.setStatus("ACTIVE");
        UserAccount account = new UserAccount();
        account.setUserId(100L);
        when(userInfoRepository.findByIdForUpdate(100L)).thenReturn(Optional.of(user));
        when(userAccountRepository.findById(100L)).thenReturn(Optional.of(account));
        when(balanceRefundRequestMapper.countByUserIdAndStatus(100L, "PROCESSING")).thenReturn(0L);
        when(userInfoRepository.update(any(), any())).thenReturn(1);

        AccountService service = new AccountService(userInfoRepository, userAccountRepository,
                payScoreService, balanceLedgerService, distributedLockService, identityVerifyClient,
                balanceRefundRequestMapper, new UserConsentLogService(consentLogMapper, null), null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "jdbcTemplate", jdbcTemplate);

        service.deleteOwnAccount(100L);

        verify(jdbcTemplate).update(
                eq("UPDATE user_feedback SET contact_info = NULL WHERE user_id = ?"), eq(100L));
        verify(jdbcTemplate).update(eq("DELETE FROM user_notify_pref WHERE user_id = ?"), eq(100L));
        verify(jdbcTemplate).update(eq("DELETE FROM notification_log WHERE user_id = ?"), eq(100L));
        verify(jdbcTemplate).update(anyString(), eq("13800001234"));
        verify(jdbcTemplate).update(
                eq("UPDATE wechat_kf_message SET openid = 'ANONYMIZED' WHERE openid = ?"),
                eq("openid-x"));
    }

    @Test
    void auditMask_coversNameNicknameContactInfoAvatarAndSuffixedEmail() {
        assertTrue(AuditPiiMask.isSensitiveColumn("name"));
        assertTrue(AuditPiiMask.isSensitiveColumn("nickname"));
        assertTrue(AuditPiiMask.isSensitiveColumn("contact_info"));
        assertTrue(AuditPiiMask.isSensitiveColumn("avatar_url"));
        assertTrue(AuditPiiMask.isSensitiveColumn("alert_contact_email"));
        assertEquals("张*", AuditPiiMask.maskColumnValue("name", "张三"));
        assertEquals("***", AuditPiiMask.maskColumnValue("contact_info", "13800001234"));
        assertEquals("***", AuditPiiMask.maskColumnValue("avatar_url", "https://x/y.png"));
        assertEquals("a***@b.c", AuditPiiMask.maskColumnValue("alert_contact_email", "a@b.c"));
        assertFalse(AuditPiiMask.maskText("alert_contact_email=a@b.c").contains("a@b.c"));
        assertFalse(AuditPiiMask.maskText("contact_info=13800001234").contains("13800001234"));
    }

    @Test
    void videoConsent_withdrawn_statusFalseAndReconsentClearsWithdraw() {
        UserConsentLogService service = new UserConsentLogService(consentLogMapper, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        UserConsentLog withdrawRow = new UserConsentLog();
        when(consentLogMapper.findByUserTypeVersion(100L,
                UserConsentLog.TYPE_VIDEO_RECORDING_WITHDRAW,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION))
                .thenReturn(Optional.of(withdrawRow));

        assertFalse(service.videoRecordingConsentStatus(100L).consented());
        assertFalse(service.withdrawVideoRecordingConsent(100L).consented());
        verify(consentLogMapper).insertIgnoreConflict(100L,
                UserConsentLog.TYPE_VIDEO_RECORDING_WITHDRAW,
                UserConsentLogService.VIDEO_RECORDING_CONSENT_VERSION);
    }
}

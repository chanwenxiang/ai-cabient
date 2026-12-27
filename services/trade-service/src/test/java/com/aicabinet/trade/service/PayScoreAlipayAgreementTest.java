package com.aicabinet.trade.service;

import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PayScoreAlipayAgreementTest {
    static {
        // M01 门禁修复引入 LambdaUpdateWrapper：纯 Mockito 环境需手动注册 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                UserInfo.class);
    }


    @Mock UserInfoMapper userInfoRepository;
    @Mock com.aicabinet.trade.config.PayScoreProperties payScoreProperties;
    @Mock com.aicabinet.trade.config.SecurityProperties securityProperties;
    @Mock com.aicabinet.trade.config.WeChatPayProperties weChatPayProperties;
    @Mock com.aicabinet.trade.payment.AlipayPayClient alipayPayClient;
    @Mock com.aicabinet.trade.payment.AgreementChargeClient agreementChargeClient;
    @Mock DistributedLockService distributedLockService;

    @InjectMocks PayScoreService payScoreService;

    @org.junit.jupiter.api.BeforeEach
    void stubLock() {
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
    }

    @Test
    void pendingPrefix_notReady() {
        UserInfo u = new UserInfo();
        u.setAlipayAgreementId("PENDING:EXT-1");
        assertFalse(PayScoreService.isActiveAlipayAgreementId(u.getAlipayAgreementId()));
        assertFalse(payScoreService.isPasswordFreeReady(u));
    }

    /** M-12 拆段：live 签约先落 PENDING、再生成表单，返回 pending + form。 */
    @Test
    void signAlipayAgreement_live_persistsPendingThenBuildsForm() {
        UserInfo u = new UserInfo();
        u.setUserId(10002L);
        when(userInfoRepository.findByIdForUpdate(10002L)).thenReturn(Optional.of(u));
        when(userInfoRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(alipayPayClient.isConfigured()).thenReturn(true);
        when(securityProperties.mockEnabled()).thenReturn(false);
        when(alipayPayClient.createAgreementSignForm(anyString())).thenReturn("<form>sign</form>");

        var result = payScoreService.signAlipayAgreement(10002L);

        assertTrue(result.pending());
        assertFalse(result.active());
        assertEquals("<form>sign</form>", result.signFormHtml());
        assertEquals("PENDING:" + result.contractId(), u.getAlipayAgreementId());
        verify(alipayPayClient).createAgreementSignForm(result.contractId());
    }

    @Test
    void bindFromNotify_activatesAgreement() {
        UserInfo u = new UserInfo();
        u.setUserId(10001L);
        u.setAlipayAgreementId("PENDING:EXT-ABC");
        when(userInfoRepository.findByAlipayAgreementId("PENDING:EXT-ABC")).thenReturn(Optional.of(u));
        when(userInfoRepository.findByIdForUpdate(10001L)).thenReturn(Optional.of(u));
        when(userInfoRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        boolean ok = payScoreService.bindAlipayAgreementFromNotify("EXT-ABC", "2024AGREE001", "NORMAL");
        assertTrue(ok);
        ArgumentCaptor<UserInfo> cap = ArgumentCaptor.forClass(UserInfo.class);
        verify(userInfoRepository).save(cap.capture());
        assertEquals("2024AGREE001", cap.getValue().getAlipayAgreementId());
        assertTrue(payScoreService.isPasswordFreeReady(cap.getValue()));
    }
}

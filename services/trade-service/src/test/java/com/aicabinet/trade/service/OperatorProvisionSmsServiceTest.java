package com.aicabinet.trade.service;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.AliyunSmsSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 初始密码短信下发：建号/重置分模板、带 phone+password、开关关跳过、异常吞掉不阻断。 */
@ExtendWith(MockitoExtension.class)
class OperatorProvisionSmsServiceTest {

    @Mock AuthProperties authProperties;
    @Mock AliyunSmsSender aliyunSmsSender;
    @Mock UserInfoMapper userInfoRepository;

    OperatorProvisionSmsService svc;

    @BeforeEach
    void setUp() {
        svc = new OperatorProvisionSmsService(authProperties, aliyunSmsSender, userInfoRepository);
    }

    /** 阿里云四件套齐 + provision 开关 + 建号/重置模板码。 */
    private static AuthProperties.SmsProperties sms(boolean provisionEnabled, String createTpl, String resetTpl) {
        return new AuthProperties.SmsProperties("", 300, "", "aliyun",
                "ak", "sk", "深圳前海易购科创智能设备", "SMS_VERIF", "cn-hangzhou",
                provisionEnabled, createTpl, resetTpl);
    }

    private static UserInfo user(String phone) {
        UserInfo u = new UserInfo();
        u.setPhoneNumber(phone);
        return u;
    }

    @Test
    void provisionDisabled_skipsSend() {
        when(authProperties.sms()).thenReturn(sms(false, "SMS_CREATE", "SMS_RESET"));
        assertFalse(svc.notifyCreated(1L, "ab123456"), "开关关闭=未派发");
        verifyNoInteractions(aliyunSmsSender, userInfoRepository);
    }

    @Test
    void created_usesCreateTemplateWithPhoneAndPassword() {
        when(authProperties.sms()).thenReturn(sms(true, "SMS_512786912", "SMS_512821824"));
        when(userInfoRepository.selectById(1L)).thenReturn(user("13900000003"));

        svc.notifyCreated(1L, "ab123456");

        verify(aliyunSmsSender).sendMessage("13900000003", "SMS_512786912",
                Map.of("phone", "139****0003", "password", "ab123456"));
    }

    @Test
    void reset_usesResetTemplate() {
        when(authProperties.sms()).thenReturn(sms(true, "SMS_512786912", "SMS_512821824"));
        when(userInfoRepository.selectById(2L)).thenReturn(user("13900000004"));

        assertTrue(svc.notifyReset(2L, "xy987654"));

        verify(aliyunSmsSender).sendMessage("13900000004", "SMS_512821824",
                Map.of("phone", "139****0004", "password", "xy987654"));
    }

    @Test
    void resetTemplateMissing_skipsSend() {
        // 重置模板码没配 → 重置不发（建号模板码有也不用于重置）
        when(authProperties.sms()).thenReturn(sms(true, "SMS_512786912", null));
        svc.notifyReset(3L, "ab123456");
        verifyNoInteractions(aliyunSmsSender, userInfoRepository);
    }

    @Test
    void sendThrows_swallowedNotBlocking() {
        when(authProperties.sms()).thenReturn(sms(true, "SMS_512786912", "SMS_512821824"));
        when(userInfoRepository.selectById(1L)).thenReturn(user("13900000003"));
        doThrow(new RuntimeException("aliyun down"))
                .when(aliyunSmsSender).sendMessage(any(), any(), any());

        assertDoesNotThrow(() -> assertFalse(svc.notifyCreated(1L, "ab123456")));
    }
}

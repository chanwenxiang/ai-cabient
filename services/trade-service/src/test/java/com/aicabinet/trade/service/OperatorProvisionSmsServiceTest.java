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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 初始密码短信下发：开关关跳过、就绪按 ${password} 发、发送异常吞掉不阻断。 */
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

    /** 阿里云四件套齐 + provision 开关/模板码。 */
    private static AuthProperties.SmsProperties sms(boolean provisionEnabled, String provisionTemplateCode) {
        return new AuthProperties.SmsProperties("", 300, "", "aliyun",
                "ak", "sk", "深圳前海易购科创智能设备", "SMS_VERIF", "cn-hangzhou",
                provisionEnabled, provisionTemplateCode);
    }

    @Test
    void provisionDisabled_skipsSend() {
        when(authProperties.sms()).thenReturn(sms(false, "SMS_512881871"));
        svc.notifyInitialPassword(1L, "ab123456");
        verifyNoInteractions(aliyunSmsSender, userInfoRepository);
    }

    @Test
    void ready_sendsWithPasswordVar() {
        when(authProperties.sms()).thenReturn(sms(true, "SMS_512881871"));
        UserInfo u = new UserInfo();
        u.setPhoneNumber("13900000003");
        when(userInfoRepository.selectById(1L)).thenReturn(u);

        svc.notifyInitialPassword(1L, "ab123456");

        verify(aliyunSmsSender).sendMessage("13900000003", "SMS_512881871", Map.of("password", "ab123456"));
    }

    @Test
    void sendThrows_swallowedNotBlocking() {
        when(authProperties.sms()).thenReturn(sms(true, "SMS_512881871"));
        UserInfo u = new UserInfo();
        u.setPhoneNumber("13900000003");
        when(userInfoRepository.selectById(1L)).thenReturn(u);
        doThrow(new RuntimeException("aliyun down"))
                .when(aliyunSmsSender).sendMessage(any(), any(), any());

        assertDoesNotThrow(() -> svc.notifyInitialPassword(1L, "ab123456"));
    }
}

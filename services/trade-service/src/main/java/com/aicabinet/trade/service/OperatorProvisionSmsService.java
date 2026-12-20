package com.aicabinet.trade.service;

import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.sms.AliyunSmsSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 建号 / 超管重置后，用阿里云「通知」模板把一次性初始密码下发到账号本人手机号。
 *
 * <p>全程「尽力而为」：开关未开（{@code aicabinet.auth.sms.provision-enabled}）、模板/密钥未配齐、
 * 或发送失败，都只记日志，<b>绝不阻断建号或重置主流程</b>——密码仍可在后台一次性回显后人工转告。
 */
@Service
public class OperatorProvisionSmsService {

    private static final Logger log = LoggerFactory.getLogger(OperatorProvisionSmsService.class);

    private final AuthProperties authProperties;
    private final AliyunSmsSender aliyunSmsSender;
    private final UserInfoMapper userInfoRepository;

    public OperatorProvisionSmsService(AuthProperties authProperties,
                                       AliyunSmsSender aliyunSmsSender,
                                       UserInfoMapper userInfoRepository) {
        this.authProperties = authProperties;
        this.aliyunSmsSender = aliyunSmsSender;
        this.userInfoRepository = userInfoRepository;
    }

    /** 按 userId 取手机号并发送初始密码；开关关或未就绪即静默跳过。 */
    public void notifyInitialPassword(Long userId, String password) {
        if (userId == null || password == null || password.isBlank()) {
            return;
        }
        AuthProperties.SmsProperties sms = authProperties.sms();
        if (sms == null || !sms.provisionReady()) {
            return;
        }
        UserInfo user = userInfoRepository.selectById(userId);
        String phone = user == null ? null : user.getPhoneNumber();
        if (phone == null || phone.isBlank()) {
            log.warn("provision sms skipped: phone missing userId={}", userId);
            return;
        }
        try {
            aliyunSmsSender.sendMessage(phone, sms.provisionTemplateCode(), Map.of("password", password));
            log.info("provision sms dispatched userId={}", userId);
        } catch (Exception e) {
            // 短信失败不影响账号已创建/已重置；管理员仍可在后台看到/转告密码
            log.warn("provision sms failed userId={}", userId, e);
        }
    }
}

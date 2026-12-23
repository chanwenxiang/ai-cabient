package com.aicabinet.trade.service;

import com.aicabinet.common.util.PhoneMask;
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
 * <p>建号与重置走<b>不同模板</b>（措辞不同：「账号已开通」vs「密码已重置」），模板变量均为
 * {@code ${phone}}（掩码手机号）+ {@code ${password}}，需与阿里云模板声明的变量名严格一致。
 *
 * <p>全程「尽力而为」：开关未开（{@code aicabinet.auth.sms.provision-enabled}）、模板码未配、
 * 阿里云未配齐、或发送失败，都只记日志，<b>绝不阻断建号或重置主流程</b>——密码仍可在后台一次性回显。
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

    /** 建号后下发初始密码（用建号模板）。返回是否已成功派发短信（未配置/失败返回 false）。 */
    public boolean notifyCreated(Long userId, String password) {
        AuthProperties.SmsProperties sms = authProperties.sms();
        if (sms == null) {
            return false;
        }
        return send(userId, password, sms.provisionTemplateCode(), sms);
    }

    /** 超管重置/重发后下发新密码（用重置模板）。返回是否已成功派发短信（未配置/失败返回 false）。 */
    public boolean notifyReset(Long userId, String password) {
        AuthProperties.SmsProperties sms = authProperties.sms();
        if (sms == null) {
            return false;
        }
        return send(userId, password, sms.provisionResetTemplateCode(), sms);
    }

    private boolean send(Long userId, String password, String templateCode, AuthProperties.SmsProperties sms) {
        if (userId == null || password == null || password.isBlank()) {
            return false;
        }
        // 开关关 / 该操作模板码未配 / 阿里云四件套不全 ⇒ 静默跳过（密码仍走后台回显）
        if (!Boolean.TRUE.equals(sms.provisionEnabled())
                || templateCode == null || templateCode.isBlank()
                || !sms.hasAliyun()) {
            return false;
        }
        UserInfo user = userInfoRepository.selectById(userId);
        String phone = user == null ? null : user.getPhoneNumber();
        if (phone == null || phone.isBlank()) {
            log.warn("provision sms skipped: phone missing userId={}", userId);
            return false;
        }
        try {
            aliyunSmsSender.sendMessage(phone, templateCode,
                    Map.of("phone", PhoneMask.mask(phone), "password", password));
            log.info("provision sms dispatched userId={} template={}", userId, templateCode);
            return true;
        } catch (Exception e) {
            // 短信失败不影响账号已创建/已重置；管理员仍可在后台看到/转告密码
            log.warn("provision sms failed userId={}", userId, e);
            return false;
        }
    }
}

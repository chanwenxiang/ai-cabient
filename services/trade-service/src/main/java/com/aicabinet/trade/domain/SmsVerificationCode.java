package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 短信验证码（V623 起明文不落库）：只存随机盐 + HMAC 哈希，校验时对输入码
 * 做同样哈希后恒定时间比对。盐口径与设备结算凭据一致（16 字节随机盐 hex），
 * pepper 口径与 2FA 恢复码一致（HMAC-SHA256，密钥 JWT_SECRET）。
 */
@TableName("sms_verification_code")
@Getter
@Setter
public class SmsVerificationCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String phoneNumber;

    /** HMAC-SHA256(pepper, codeSalt + ":" + phoneNumber + ":" + code) hex。 */
    private String codeHash;

    /** 16 字节随机盐 hex。 */
    private String codeSalt;

    private Instant expiresAt;

    private Instant usedAt;

    private Instant createdAt;
}

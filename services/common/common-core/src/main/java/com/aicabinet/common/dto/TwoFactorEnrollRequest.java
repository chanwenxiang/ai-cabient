package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 运营台 2FA 绑定（enroll）请求体。
 *
 * <p>绑定会下发 TOTP 明文密钥并作废旧后备码，与 confirm/disable 同口径须先验当前密码：
 * 仅持有被劫持会话时不得拿到密钥（否则受害者随后确认绑定同一待确认密钥，攻击者已抄走）。</p>
 */
public record TwoFactorEnrollRequest(
        @NotBlank String password
) {}

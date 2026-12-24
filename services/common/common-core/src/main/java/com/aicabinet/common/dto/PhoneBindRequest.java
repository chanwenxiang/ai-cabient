package com.aicabinet.common.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 首次绑定手机号（A5）：所有权证明二选一——code 短信验证码（须与 phone 同传），
 * 或 wxPhoneCode 微信 getPhoneNumber 授权码（服务端换取手机号，客户端明文不作数，C13）。
 * 已有真实手机号的账号走换绑（PhoneRebindRequest），本入口一律拒绝。
 */
public record PhoneBindRequest(
        @Pattern(regexp = "^1\\d{10}$", message = "手机号格式不正确") String phone,
        @Size(max = 8) String code,
        @Size(max = 256) String wxPhoneCode
) {}

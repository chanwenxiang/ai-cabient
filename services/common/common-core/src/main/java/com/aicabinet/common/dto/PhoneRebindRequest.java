package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 手机号换绑（V604）：旧号所有权证明二选一——oldCode 旧号短信验证码，
 * 或 wxPhoneCode 微信 getPhoneNumber 授权码（服务端换取的手机号须等于旧号）；
 * newCode 为新号短信验证码，始终必填。新号已被占用一律拒绝并提示联系客服合并。
 */
public record PhoneRebindRequest(
        @Size(max = 8) String oldCode,
        @Size(max = 256) String wxPhoneCode,
        @NotBlank @Pattern(regexp = "^1\\d{10}$", message = "手机号格式不正确") String newPhone,
        @NotBlank @Size(max = 8) String newCode
) {}

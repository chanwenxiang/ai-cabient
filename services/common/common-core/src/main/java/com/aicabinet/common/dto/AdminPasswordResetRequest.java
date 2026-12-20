package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;

/** 运营/商户忘记密码：短信验证码重置（不要求图形验证码）。 */
public record AdminPasswordResetRequest(
        @NotBlank(message = "手机号不能为空") String phoneNumber,
        @NotBlank(message = "短信验证码不能为空") String smsCode,
        @NotBlank(message = "新密码不能为空") String newPassword
) {}

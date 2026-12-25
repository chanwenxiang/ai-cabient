package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 首次绑定手机号发码（A5）：仅限已登录、当前为 wx{id}/ali{id} 占位号的消费者账号。
 * 发码前服务端先查占用，已占用号不发码（不做静默账号合并）。
 */
public record PhoneBindSendCodeRequest(
        @NotBlank @Pattern(regexp = "^1\\d{10}$", message = "手机号格式不正确") String phone
) {}

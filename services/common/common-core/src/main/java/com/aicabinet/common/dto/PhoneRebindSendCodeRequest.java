package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 换绑发码（V604）：target=OLD 发到当前绑定号；target=NEW 发到 newPhone（先查占用再发码）。 */
public record PhoneRebindSendCodeRequest(
        @NotBlank @Pattern(regexp = "^(OLD|NEW)$", message = "发码目标不正确") String target,
        @Pattern(regexp = "^$|^1\\d{10}$", message = "手机号格式不正确") String newPhone
) {}

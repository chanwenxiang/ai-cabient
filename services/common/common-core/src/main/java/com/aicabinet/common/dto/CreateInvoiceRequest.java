package com.aicabinet.common.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateInvoiceRequest(
        @NotBlank @Size(max = 128) String title,
        /** 选填；填写时须为 15-20 位数字或大写字母（与商户端税号资料同口径，T-02） */
        @Size(max = 32)
        @Pattern(regexp = "^$|^[0-9A-Z]{15,20}$", message = "税号应为 15-20 位数字或大写字母")
        String taxNo,
        @Size(max = 128)
        @Email(message = "邮箱格式不正确")
        String email
) {}

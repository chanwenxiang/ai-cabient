package com.aicabinet.common.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateInvoiceRequest(
        @NotBlank @Size(max = 128) String title,
        /** 企业抬头必填（服务层强制）；填写时须为 15-20 位数字或大写字母（与商户端税号资料同口径，T-02） */
        @Size(max = 32)
        @Pattern(regexp = "^$|^[0-9A-Z]{15,20}$", message = "税号应为 15-20 位数字或大写字母")
        String taxNo,
        @Size(max = 128)
        @Email(message = "邮箱格式不正确")
        String email,
        /** 抬头类型 PERSONAL/ENTERPRISE；老客户端不传时按是否填税号推断，企业抬头无税号一律拒绝（V604） */
        @Pattern(regexp = "^$|^(PERSONAL|ENTERPRISE)$", message = "抬头类型不正确")
        String titleType
) {
    /** 老客户端/存量调用兼容构造：titleType 为空，服务层按税号推断。 */
    public CreateInvoiceRequest(String title, String taxNo, String email) {
        this(title, taxNo, email, null);
    }
}

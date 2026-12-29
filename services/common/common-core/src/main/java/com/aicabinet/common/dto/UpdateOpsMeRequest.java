package com.aicabinet.common.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 运营账号自助更新个人资料。
 * <p>C14：换绑手机号需提供发往新号码的短信验证码（phoneSmsCode），手机号未变更时可不传。
 * 外部82条 8-1：换绑另须当前登录密码（currentPassword）步进校验——只验新号短信时，
 * 盗用会话即可把手机号换到攻击者号码再走找回密码接管；手机号未变更时可不传。</p>
 */
public record UpdateOpsMeRequest(
        @NotBlank(message = "手机号不能为空")
        @Size(max = 32)
        String phoneNumber,
        @NotBlank(message = "姓名不能为空")
        @Size(max = 64)
        String name,
        @Email(message = "邮箱格式不正确")
        @Size(max = 128)
        String email,
        @Size(max = 512)
        String avatarUrl,
        String phoneSmsCode,
        String currentPassword
) {
    /** 兼容旧调用方（无密码步进）：换绑时服务端仍会因缺 currentPassword 拒绝。 */
    public UpdateOpsMeRequest(String phoneNumber, String name, String email,
                              String avatarUrl, String phoneSmsCode) {
        this(phoneNumber, name, email, avatarUrl, phoneSmsCode, null);
    }
}

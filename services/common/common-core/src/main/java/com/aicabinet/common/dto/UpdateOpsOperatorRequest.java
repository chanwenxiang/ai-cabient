package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 编辑运营账号资料；改密请走独立重置密码接口。
 * <p>C14：换绑手机号需提供发往新号码的短信验证码（phoneSmsCode），手机号未变更时可不传。
 * 外部82条 8-1：换绑另须操作者本人当前登录密码（currentPassword）步进校验——
 * 只验新号短信时，持 assign:edit 者可把他人手机号换到自己号码再找回密码接管。</p>
 */
public record UpdateOpsOperatorRequest(
        // 可空：编辑弹窗里列表给的是脱敏手机号，留空=保持原号（换绑才填新号并带 phoneSmsCode）
        @Size(max = 32)
        String phoneNumber,
        @NotBlank(message = "姓名不能为空")
        @Size(max = 64)
        String name,
        String status,
        List<Long> deptIds,
        Long primaryDeptId,
        String phoneSmsCode,
        String currentPassword
) {
    /** 兼容旧调用方（无密码步进）：换绑时服务端仍会因缺 currentPassword 拒绝。 */
    public UpdateOpsOperatorRequest(String phoneNumber, String name, String status,
                                    List<Long> deptIds, Long primaryDeptId, String phoneSmsCode) {
        this(phoneNumber, name, status, deptIds, primaryDeptId, phoneSmsCode, null);
    }
}

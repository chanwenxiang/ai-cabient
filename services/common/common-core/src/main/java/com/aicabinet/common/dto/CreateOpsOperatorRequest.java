package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CreateOpsOperatorRequest(
        @NotBlank(message = "手机号不能为空")
        @Size(max = 32)
        String phoneNumber,
        @NotBlank(message = "姓名不能为空")
        @Size(max = 64)
        String name,
        /**
         * 已弃用：密码改由服务端随机生成（首登强制改密）。保留字段仅为兼容旧调用方，传入值被忽略。
         */
        @Deprecated
        String password,
        String status,
        List<Long> roleIds,
        List<Long> deptIds,
        Long primaryDeptId
) {}

package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 运营台 2FA 的 confirm/disable 请求体（登录 challenge 不走这个 DTO，密码字段互不影响）。
 *
 * <p>§04#13（2026-12-06）：confirm/disable 原先只验 6 位动态码——会话被劫持后攻击者
 * 可以在 90 秒窗口内完成绑定/关闭，2FA 反而变成攻击者快速落锁的工具。加当前密码
 * step-up：动态码（持有物）+ 密码（记忆物）双因子都过才允许改 2FA 状态。</p>
 */
public record TwoFactorCodeRequest(
        @NotBlank String code,
        @NotBlank String password
) {}

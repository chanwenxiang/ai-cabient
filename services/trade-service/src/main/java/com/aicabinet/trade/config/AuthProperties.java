package com.aicabinet.trade.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "aicabinet.auth")
// ⚠️ 铁律 71 家族：@ConfigurationProperties record 只允许一个（canonical）构造器。
// 历史教训：曾加过 7 参便捷构造器，Spring 构造器绑定在多构造器下报
// "Failed to instantiate: No default constructor found"，容器无限重启。
// 测试需要默认宽限期时传 AuthProperties.DEFAULT_REFRESH_GRACE_SECONDS。
public record AuthProperties(
        String jwtSecret,
        long expirationSeconds,
        boolean cookieEnabled,
        boolean cookieSecure,
        int loginMaxFailures,
        int loginLockMinutes,
        SmsProperties sms,
        /** 过期 token 仅允许 refresh 的宽限期（秒）。0/负数回退默认 86400（24h）。 */
        long refreshGraceSeconds,
        /**
         * P1-9：会话**绝对**上限（秒），从**首次登录**算起 —— 不因 refresh 而重置。
         *
         * <p>为什么必须有：{@code refresh-grace-seconds} 只约束「单个 token 过期后还能续多久」，
         * 而 refresh 每次都发新 token、新 token 又有新的宽限窗口 ⇒ 服务端无法回答
         * 「这个账号最长能在线多久」，泄露的 Bearer token 每 7 天刷一次即可**永久**保持会话。
         *
         * <p>为什么取 30 天（而不是等于 7 天宽限）：7 天是 2026-10-24 用户拍板的
         * 「补货员每周开一次≈免密」体验线，压到 7 天会变成「每周必输一次密码」。
         * 30 天 ≈ 最多连续 4 周不重登，把泄露 token 的利用窗口从「无限」收窄到 30 天，
         * 同时不动那条体验线。<b>此值属产品决策，可经
         * {@code aicabinet.auth.max-session-seconds} 调整。</b>
         *
         * <p>0/负数表示**不限制**（仅用于本地联调排障，生产不得为 0 —— 由
         * {@code check:auth-max-session} 门禁兜住）。
         */
        long maxSessionSeconds
) {
    /** 未显式配置 refresh-grace-seconds 时的默认宽限期：24 小时。 */
    public static final long DEFAULT_REFRESH_GRACE_SECONDS = 86400L;

    /** P1-9：未配置 max-session-seconds 时的默认会话绝对上限：30 天。 */
    public static final long DEFAULT_MAX_SESSION_SECONDS = 2_592_000L;

    public AuthProperties {
        if (refreshGraceSeconds <= 0) {
            refreshGraceSeconds = DEFAULT_REFRESH_GRACE_SECONDS;
        }
        if (maxSessionSeconds < 0) {
            maxSessionSeconds = DEFAULT_MAX_SESSION_SECONDS;
        }
    }
    public record SmsProperties(
            String mockCode,
            int ttlSeconds,
            String webhookUrl,
            /** webhook（默认）| aliyun | auto（有阿里云密钥则用阿里云） */
            String provider,
            String aliyunAccessKeyId,
            String aliyunAccessKeySecret,
            String aliyunSignName,
            String aliyunTemplateCode,
            String aliyunRegionId,
            /** 建号/超管重置后是否用阿里云短信下发初始密码；默认关（模板批下来再开）。 */
            Boolean provisionEnabled,
            /** 初始密码通知模板 CODE（阿里云，建号），如 SMS_512786912。 */
            String provisionTemplateCode,
            /** 密码重置通知模板 CODE（阿里云，超管重置），如 SMS_512821824。 */
            String provisionResetTemplateCode
    ) {
        public SmsProperties {
            if (provider == null || provider.isBlank()) {
                provider = "webhook";
            }
        }

        public boolean hasWebhook() {
            return webhookUrl != null && !webhookUrl.isBlank();
        }

        /** 阿里云短信四件套（AK/SK/签名/模板）是否配齐；与 hasWebhook 双轨任一即可。 */
        public boolean hasAliyun() {
            return aliyunAccessKeyId != null && !aliyunAccessKeyId.isBlank()
                    && aliyunAccessKeySecret != null && !aliyunAccessKeySecret.isBlank()
                    && aliyunSignName != null && !aliyunSignName.isBlank()
                    && aliyunTemplateCode != null && !aliyunTemplateCode.isBlank();
        }

        /** 初始密码短信是否可用：开关开 + 通知模板码非空 + 阿里云四件套齐。 */
        public boolean provisionReady() {
            return Boolean.TRUE.equals(provisionEnabled)
                    && provisionTemplateCode != null && !provisionTemplateCode.isBlank()
                    && hasAliyun();
        }
    }
}

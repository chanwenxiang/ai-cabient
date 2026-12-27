package com.aicabinet.common.util;

/**
 * 手机号脱敏：日志与管理端列表响应统一使用，避免明文 PII 外泄。
 * 身份证/银行卡见 {@link SensitiveMask}。
 */
public final class PhoneMask {

    private PhoneMask() {
    }

    /**
     * 例：13900000001 → 139****0001；过短返回 ****（与前端 phone-mask.ts 同口径）。
     * 与前端 phone-mask.ts 同口径：{@code +86}/{@code 86} 前缀与空格/连字符先剥。
     * 幂等只认确切掩码形态（前 3 + {@code ****} + 后 4）：原先「含 {@code *} 即原样」
     * 会让 {@code 13800138000*} 这类自带星号的原文整串透传。非确切掩码先剥 {@code *} 再脱敏。
     */
    public static String mask(String phone) {
        if (phone == null || phone.isBlank()) {
            return phone;
        }
        String normalized = phone.trim();
        if (normalized.matches(".{3}\\*{4}.{4}") || "****".equals(normalized)) {
            return normalized;
        }
        normalized = normalized.replace("*", "");
        String digits = normalized.replaceAll("[\\s-]", "")
                .replaceFirst("^\\+?86(?=1\\d{10}$)", "");
        if (digits.length() < 7) {
            return "****";
        }
        return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
    }
}

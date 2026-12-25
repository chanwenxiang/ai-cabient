package com.aicabinet.trade.support;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.regex.Pattern;

/**
 * 柜级告警联系人（device_info.alert_contact_name / alert_contact_phone）归一与校验。
 * 运营 PATCH 与商户 PATCH 共用同一口径，避免一端能写进另一端读不懂的脏电话。
 *
 * <p>语义：入参 {@code null} 由调用方判「不改」；本类只处理非 null 值，
 * 空白串归一为 {@code null} 表示清除（落库须调用方 wrapper 显式 set null，
 * MyBatis-Plus updateById 默认跳过 null 字段）。
 */
public final class AlertContactSupport {

    /** 姓名上限：防超长串打到 DB 列长才报错（500），入口先 400。 */
    static final int MAX_NAME_LENGTH = 64;

    /** 11 位手机号（与 PhoneBindRequest 同口径 ^1\d{10}$）或带区号座机（区号后连字符可有可无）。 */
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("^(1\\d{10}|0\\d{2,3}-?\\d{7,8})$");

    private AlertContactSupport() {
    }

    /** @return trim 后的姓名；空白串返回 null（清除） */
    public static String normalizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String name = raw.trim();
        if (name.length() > MAX_NAME_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "告警联系人姓名过长（最多 " + MAX_NAME_LENGTH + " 字）");
        }
        return name;
    }

    /** @return trim 后的电话；空白串返回 null（清除）；格式非法抛 400 */
    public static String normalizePhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String phone = raw.trim();
        if (!PHONE_PATTERN.matcher(phone).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "告警联系电话格式不正确（请填写 11 位手机号或带区号座机）");
        }
        return phone;
    }
}

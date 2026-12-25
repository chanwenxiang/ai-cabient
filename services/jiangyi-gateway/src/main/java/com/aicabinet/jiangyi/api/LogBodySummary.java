package com.aicabinet.jiangyi.api;

import java.util.Collection;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 设备上报 body 的日志摘要（P3 日志脱敏）：固件 body 是不可信输入，此前多处
 * {@code log.info("... body={}", body)} 全量落日志——SIM 卡号（cardNo）、设备 SN、
 * 带签名 query 的 URL、手机号都可能原样进日志文件，且超大 body 能刷爆磁盘。
 *
 * <p>口径：只保留排障所需的键名与短值；敏感键值整体遮蔽，普通值截断，
 * 手机号/长 token 串/URL query 二次遮蔽，总长封顶。完整报文不再进 info 日志，
 * 需要时靠 deviceId + 时间窗去设备侧日志对。</p>
 */
final class LogBodySummary {

    /** 单值保留长度。 */
    private static final int MAX_VALUE_LEN = 64;
    /** 摘要总长封顶。 */
    private static final int MAX_TOTAL_LEN = 512;
    /** Map 最多展开的键数，超出只报总数。 */
    private static final int MAX_KEYS = 16;

    /** 敏感键（小写包含匹配）：值整体遮蔽，只留长度。 */
    private static final String[] SENSITIVE_KEY_PARTS = {
            "token", "secret", "password", "passwd", "credential",
            "phone", "mobile", "cardno", "iccid", "imei", "imsi",
            "devicesn", "serialno", "sn"
    };

    private static final Pattern PHONE = Pattern.compile("1[3-9]\\d{9}");
    private static final Pattern URL_QUERY = Pattern.compile("(https?://[^?\\s]+)\\?\\S+");
    private static final Pattern LONG_TOKEN = Pattern.compile("[A-Za-z0-9_\\-]{32,}");

    private LogBodySummary() {
    }

    /** body 摘要：Map 按键展开，其余走 toString 后遮蔽截断。 */
    static String summarize(Object body) {
        if (body == null) {
            return "null";
        }
        if (body instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder("{");
            int shown = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (shown >= MAX_KEYS) {
                    sb.append(", …(+" ).append(map.size() - shown).append(" keys)");
                    break;
                }
                if (shown > 0) {
                    sb.append(", ");
                }
                String key = String.valueOf(e.getKey());
                sb.append(key).append('=');
                sb.append(isSensitiveKey(key) ? masked(e.getValue()) : valueSummary(e.getValue()));
                shown++;
            }
            return truncate(sb.append('}').toString(), MAX_TOTAL_LEN);
        }
        return truncate(maskText(String.valueOf(body)), MAX_TOTAL_LEN);
    }

    /** 标识类字段（SN 等）日志遮蔽：只留后 4 位便于对单。 */
    static String maskId(String id) {
        if (id == null || id.isBlank()) {
            return String.valueOf(id);
        }
        String trimmed = id.trim();
        if (trimmed.length() <= 4) {
            return "***";
        }
        return "***" + trimmed.substring(trimmed.length() - 4);
    }

    /** URL 日志遮蔽：去掉可能带签名的 query 串。 */
    static String maskUrl(Object url) {
        if (url == null) {
            return "null";
        }
        return truncate(URL_QUERY.matcher(String.valueOf(url)).replaceAll("$1?<masked>"), MAX_VALUE_LEN * 2);
    }

    private static boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase();
        for (String part : SENSITIVE_KEY_PARTS) {
            if (lower.equals(part) || lower.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static String masked(Object value) {
        if (value == null) {
            return "null";
        }
        return "<masked len=" + String.valueOf(value).length() + ">";
    }

    private static String valueSummary(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Map<?, ?> nested) {
            return "{keys=" + nested.size() + "}";
        }
        if (value instanceof Collection<?> coll) {
            return "[size=" + coll.size() + "]";
        }
        return truncate(maskText(String.valueOf(value)), MAX_VALUE_LEN);
    }

    private static String maskText(String text) {
        String masked = URL_QUERY.matcher(text).replaceAll("$1?<masked>");
        masked = PHONE.matcher(masked).replaceAll(m -> {
            String p = m.group();
            return p.substring(0, 3) + "****" + p.substring(7);
        });
        masked = LONG_TOKEN.matcher(masked).replaceAll(m ->
                m.group().substring(0, 4) + "…<len=" + m.group().length() + ">");
        return masked;
    }

    private static String truncate(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "…<truncated len=" + text.length() + ">";
    }
}

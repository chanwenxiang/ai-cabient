package com.aicabinet.device.util;

import java.util.regex.Pattern;

/**
 * MQTT 报文进日志前的摘要（P3 日志脱敏）：处理失败时此前把整条 body 原样打进
 * error 日志（上限 64KB），报文里的手机号、token、带签名 URL 都会落盘，
 * 且失败重投会重复刷。口径与 jiangyi-gateway 的 LogBodySummary 一致：
 * 敏感 JSON 键值遮蔽、手机号/长 token/URL query 遮蔽、总长封顶 512。
 */
public final class LogBodySummary {

    private static final int MAX_TOTAL_LEN = 512;

    /** "key":"value" 形态的敏感键值整体遮蔽。 */
    private static final Pattern SENSITIVE_JSON_VALUE = Pattern.compile(
            "(?i)(\"[^\"]*(?:token|secret|password|passwd|credential|phone|mobile|cardNo|iccid|imei|deviceSn)[^\"]*\"\\s*:\\s*)\"[^\"]*\"");
    private static final Pattern PHONE = Pattern.compile("1[3-9]\\d{9}");
    private static final Pattern URL_QUERY = Pattern.compile("(https?://[^?\\s\"]+)\\?[^\\s\"]+");
    private static final Pattern LONG_TOKEN = Pattern.compile("[A-Za-z0-9_\\-]{32,}");

    private LogBodySummary() {
    }

    public static String summarize(String body) {
        if (body == null) {
            return "null";
        }
        String masked = SENSITIVE_JSON_VALUE.matcher(body).replaceAll("$1\"<masked>\"");
        masked = URL_QUERY.matcher(masked).replaceAll("$1?<masked>");
        masked = PHONE.matcher(masked).replaceAll(m -> {
            String p = m.group();
            return p.substring(0, 3) + "****" + p.substring(7);
        });
        masked = LONG_TOKEN.matcher(masked).replaceAll(m ->
                m.group().substring(0, 4) + "…<len=" + m.group().length() + ">");
        if (masked.length() > MAX_TOTAL_LEN) {
            return masked.substring(0, MAX_TOTAL_LEN) + "…<truncated len=" + body.length() + ">";
        }
        return masked;
    }
}

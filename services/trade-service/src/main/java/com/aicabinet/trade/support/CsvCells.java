package com.aicabinet.trade.support;

import java.util.regex.Pattern;

/**
 * CSV 单元格统一转义：分隔符/引号/换行按 RFC 包裹，另做公式注入中和——
 * 以 {@code = + - @ TAB CR} 开头的单元格在 Excel/WPS 中会被当公式执行
 *（OWASP CSV Injection），统一前缀 {@code '} 强制按文本处理。
 *
 * <p>第19轮C面：Excel/WPS 会忽略公式前的空白/控制字符（空格、TAB、CR、LF、
 * FF、VT、NBSP、BOM）再判公式，原实现只看首字符且 {@code matches(".*")}
 * 不跨行，{@code " =cmd"}、{@code "=\ncmd"} 均可绕过；改为剥前导空白后判定。
 * 纯十进制负数（如 {@code -500.00} 元列）不是公式，与前端 csv.ts 同口径豁免，
 * 否则金额列被当文本无法求和。
 */
public final class CsvCells {
    private CsvCells() {}

    private static final Pattern PLAIN_DECIMAL = Pattern.compile("^-?\\d+(\\.\\d+)?$");

    public static String escape(String value) {
        if (value == null || "null".equals(value)) {
            return "";
        }
        String stripped = stripLeadingBlank(value);
        if (!stripped.isEmpty()
                && "=+-@".indexOf(stripped.charAt(0)) >= 0
                && !PLAIN_DECIMAL.matcher(stripped).matches()) {
            value = "'" + value;
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static String stripLeadingBlank(String value) {
        int i = 0;
        while (i < value.length()) {
            char c = value.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == 0x0B
                    || c == 0x00A0 || c == 0xFEFF) {
                i++;
            } else {
                break;
            }
        }
        return value.substring(i);
    }
}

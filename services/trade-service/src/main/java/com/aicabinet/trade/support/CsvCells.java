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
 * 否则金额列被当文本无法求和。带正号的金额（{@code +500.00}）同理豁免；
 * 无小数点的正号长整数（{@code +8613800000000} 手机号形态）仍中和。
 */
public final class CsvCells {
    private CsvCells() {}

    private static final Pattern PLAIN_DECIMAL =
            Pattern.compile("^(?:-?\\d+(?:\\.\\d+)?|\\+\\d+\\.\\d+)$");

    /** 统一社会信用代码/税号形态：18 位、首位数字、含字母（纯数字 18 位已按身份证脱敏）。
     *  字符集排除 I/O/S/V/Z（GB 32100）；两侧须非字母数字，避免误伤更长的编码串。
     *  自由文本里手写小写税号同样是税号，大小写一并判（此前小写整段漏检）。 */
    private static final Pattern TAX_NO = Pattern.compile(
            "(?<![0-9A-Za-z])(?=[0-9A-HJ-NPQRTUWXYa-hj-npqrtuwxy]*[A-HJ-NPQRTUWXYa-hj-npqrtuwxy])"
                    + "[0-9][0-9A-HJ-NPQRTUWXYa-hj-npqrtuwxy]{17}(?![0-9A-Za-z])");

    /** 自由文本里的 URL（证照/下载/webhook 地址含 fileId 或签名令牌）：整段抹掉，
     *  与 SensitiveMask.freeText 同口径。此前备注/原因列嵌 URL 原样落盘。 */
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s\"'<>]+");

    /** 自由文本里的密钥类 key=value（token/secret/api_key 等）：值整抹。 */
    private static final Pattern SECRET_KV = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_])(secret|token|access_token|password|passwd|api[_-]?key|access[_-]?key"
                    + "|private[_-]?key|webhook[_-]?url|download_url|bill_download_url|authorization|signature)"
                    + "(\"?\\s*[:=]\\s*\"?)[^\\s,;\"']+");

    /**
     * 自由文本单元格（备注/原因/名称/地址/标题等）：先脱敏文本中嵌入的 PII
     *（手机号/邮箱/身份证/长账号经 {@link AuditPiiMask#maskText}，税号/统一社会
     * 信用代码经 {@link #TAX_NO}），再做公式注入中和与 RFC 包裹。
     *
     * <p>只用于自由文本列——订单号/条码/批次号等勾稽标识列走 {@link #escape}，
     * 否则长数字标识会被当账号脱敏、导出文件无法对账。名称列本身（商户名等）
     * 是导出意图，只抹其中嵌入的联系方式/证件号，不抹名称。
     */
    public static String escapeFreeText(String value) {
        return escape(maskFreeText(value));
    }

    /**
     * 自由文本脱敏（不做 CSV 转义）：供 XLSX 等非 CSV 导出复用同一口径——
     * POI 字符串单元格不执行公式，但仓名/商品名里嵌的联系方式/URL 同样不能明文落盘。
     * null/"null" 归空串（未知不导假值）。
     */
    public static String maskFreeText(String value) {
        if (value == null || "null".equals(value)) {
            return "";
        }
        String masked = AuditPiiMask.maskText(value);
        masked = URL.matcher(masked).replaceAll("***");
        masked = SECRET_KV.matcher(masked).replaceAll("$1$2***");
        masked = TAX_NO.matcher(masked).replaceAll(
                m -> java.util.regex.Matcher.quoteReplacement(
                        com.aicabinet.common.util.SensitiveMask.taxNo(m.group())));
        return masked;
    }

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

package com.aicabinet.common.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感字段脱敏（身份证、银行卡等），与 {@link PhoneMask} 互补。
 * 日志与对外响应统一走此工具，新增敏感字段默认应脱敏。
 */
public final class SensitiveMask {

    private SensitiveMask() {
    }

    // ---- freeText 形态判据（对账账单原文 / 错误摘要等自由文本出口） ----
    private static final Pattern FT_URL = Pattern.compile("(?i)https?://[^\\s\"'<>]+");
    private static final Pattern FT_SECRET_KV = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_])(secret|token|access_token|password|passwd|api[_-]?key|access[_-]?key"
                    + "|private[_-]?key|webhook[_-]?url|download_url|bill_download_url|authorization|signature)"
                    + "(\"?\\s*[:=]\\s*\"?)[^\\s,;\"']+");
    private static final Pattern FT_EMAIL =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern FT_ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?![\\dXx])");
    private static final Pattern FT_PHONE = Pattern.compile(
            "(?<!\\d)(?:\\+?86[ -]?)?1[3-9]\\d(?:[ -]?\\d{4}){2}(?!\\d)");
    /** 长数字串：银行卡 / 平台流水号 / 商户号等账号类，只留后 4。金额与日期不在此列（位数不足）。 */
    private static final Pattern FT_LONG_DIGITS = Pattern.compile("(?<!\\d)\\d{12,}(?!\\d)");
    /**
     * 长标识：openid / appid / 税号 / 收款账号等。16 位以上字母+数字混合，或 20 位以上
     * 纯字母串（openid 可不含数字）一律掩；短英文词/状态码不误伤。
     */
    private static final Pattern FT_LONG_TOKEN = Pattern.compile(
            "(?<![A-Za-z0-9_-])(?:(?=[A-Za-z0-9_-]*[A-Za-z])(?=[A-Za-z0-9_-]*\\d)[A-Za-z0-9_-]{16,}"
                    + "|[A-Za-z][A-Za-z0-9_-]{19,})(?![A-Za-z0-9_-])");

    /**
     * 身份证：保留前 3 后 4，中间 *。
     * 例：110101199001011234 → 110***********1234
     */
    public static String idCard(String idCard) {
        if (idCard == null || idCard.isBlank()) {
            return idCard;
        }
        String normalized = idCard.trim();
        if (normalized.length() < 8) {
            return "***";
        }
        int stars = normalized.length() - 7;
        return normalized.substring(0, 3) + "*".repeat(Math.max(stars, 4))
                + normalized.substring(normalized.length() - 4);
    }

    /**
     * 姓名（法人/联系人）：保留首字，其余 *。例：张三丰 → 张**；单字 → *。
     */
    public static String name(String name) {
        if (name == null || name.isBlank()) {
            return name;
        }
        String normalized = name.trim();
        if (normalized.length() == 1) {
            return "*";
        }
        return normalized.charAt(0) + "*".repeat(normalized.length() - 1);
    }

    /**
     * 账号类标识（微信 receiverId 等）：保留前 3 后 4，与 {@link PhoneMask} 同口径。
     */
    public static String identifier(String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        String normalized = value.trim();
        if (normalized.length() < 8) {
            return "***";
        }
        return normalized.substring(0, 3) + "****" + normalized.substring(normalized.length() - 4);
    }

    /**
     * 邮箱：保留首字符与域名。例：zhangsan@example.com → z***@example.com；
     * 无 @ 或本地部分为空时整值抹掉，避免把自由文本当邮箱透传。
     */
    public static String email(String email) {
        if (email == null || email.isBlank()) {
            return email;
        }
        String normalized = email.trim();
        // 幂等只认确切掩码形态 z***@域名；含星号的原文先剥星号再脱敏，防整串透传。
        if (normalized.matches(".\\*{3}@[^@]+") || "***".equals(normalized)) {
            return normalized;
        }
        normalized = normalized.replace("*", "");
        int at = normalized.indexOf('@');
        if (at <= 0 || at == normalized.length() - 1) {
            return "***";
        }
        return normalized.charAt(0) + "***" + normalized.substring(at);
    }

    /**
     * 税号：保留前 4 后 4，与前端 maskTaxNoDisplay 同口径；确切掩码形态幂等，过短整抹。
     * 含星号的原文先剥星号再脱敏，防整串透传。
     */
    public static String taxNo(String taxNo) {
        if (taxNo == null || taxNo.isBlank()) {
            return taxNo;
        }
        String normalized = taxNo.trim();
        if (normalized.matches(".{4}\\*{4}.{4}") || "****".equals(normalized)) {
            return normalized;
        }
        normalized = normalized.replace("*", "");
        if (normalized.length() < 9) {
            return "****";
        }
        return normalized.substring(0, 4) + "****"
                + normalized.substring(normalized.length() - 4);
    }

    /**
     * 资质文件 URL（营业执照等）：列表只示「已上传」，不暴露可直达的地址；详情按权限看全。
     */
    public static String url(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }
        return "***";
    }

    /**
     * 银行卡：保留后 4 位。
     * 例：6222021234567890 → ****7890
     */
    public static String bankCard(String bankCard) {
        if (bankCard == null || bankCard.isBlank()) {
            return bankCard;
        }
        String normalized = bankCard.replaceAll("\\s+", "");
        if (normalized.length() < 4) {
            return "****";
        }
        return "****" + normalized.substring(normalized.length() - 4);
    }

    /**
     * 自由文本脱敏：渠道账单原文行、错误摘要、备注等<b>整段下发</b>的文本出口统一走这里。
     *
     * <p>账单原文一列里混着用户标识（openid）、公众账号/商户号、对方账户（可为手机号/邮箱）、
     * 商品名与商户数据包/备注等自由文本——按列脱敏无从下手，只能按值形态扫描：URL（下载/
     * webhook 地址含签名）整抹、密钥类 {@code key=value} 整抹、邮箱/身份证/手机号走各自口径、
     * 长数字串（卡号/流水号）只留后 4、长字母数字标识（openid/appid/税号）只留首 3 后 4。
     * 金额、日期、状态、中文商品名等对账比对要看的内容原样保留；单号另有结构化列下发，
     * 原文里掩掉不影响勾稽。已脱敏值（含 {@code *}）不再命中，幂等。null/空白原样返回。
     */
    public static String freeText(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }
        String out = replaceAll(text, FT_URL, m -> "***");
        out = replaceAll(out, FT_SECRET_KV, m -> m.group(1) + m.group(2) + "***");
        out = replaceAll(out, FT_EMAIL, m -> email(m.group()));
        out = replaceAll(out, FT_ID_CARD, m -> idCard(m.group()));
        out = replaceAll(out, FT_PHONE, m -> PhoneMask.mask(m.group()));
        out = replaceAll(out, FT_LONG_DIGITS, m -> bankCard(m.group()));
        out = replaceAll(out, FT_LONG_TOKEN, m -> identifier(m.group()));
        return out;
    }

    private static String replaceAll(String text, Pattern pattern,
                                     java.util.function.Function<Matcher, String> replacer) {
        Matcher m = pattern.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(replacer.apply(m)));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}

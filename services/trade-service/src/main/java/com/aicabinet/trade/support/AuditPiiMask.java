package com.aicabinet.trade.support;

import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.common.util.SensitiveMask;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 审计 detail / DB 错误日志的 PII 脱敏（安全修复路1，2026-12-24）。
 *
 * <p>背景：通用数据通道的 DATA_UPDATE / DATA_DELETE 审计此前把列值原样拼进
 * {@code admin_audit_log.detail}（删除甚至是整行 before，含凭据列），电话 / 证件 /
 * 账号明文长期留存且可被审计查询页读出；PG duplicate key 的 Detail
 * （{@code Key (phone_number)=(138...) already exists}）也原样进错误日志。
 * 本工具是两处的共同脱敏口：按**列名**判敏感（{@link #maskColumnValue}）+
 * 按**值形态**兜底扫描自由文本（{@link #maskText}）。
 *
 * <p>口径：脱敏后仍保留可对账的尾号（手机前3后4、账号后4、邮箱域名），
 * 但凭据类（密码/密钥/token/openid/验证码）一律整值 {@code ***}，不留尾号。
 */
public final class AuditPiiMask {

    private AuditPiiMask() {}

    /** 整值抹掉的列名子串：凭据与身份标识，尾号也不留。 */
    private static final java.util.List<String> SECRET_COLUMN_PATTERNS = java.util.List.of(
            "password", "passwd", "secret", "token", "credential", "salt", "pepper",
            "open_id", "openid", "union_id", "cipher",
            // 脱敏车道：与 SystemConfigService.isSensitiveKey / AdminDataManageService
            // 凭据列判据对齐——webhook 地址本身含签名令牌、api_key 等此前会明文进审计。
            "webhook", "api_key", "apikey", "access_key", "private_key",
            "authorization", "cookie", "jwt", "totp", "signing", "receiver_id");

    private static final Set<String> SECRET_COLUMNS = Set.of(
            "code", "verification_code", "sms_code", "session_key",
            "alipay_user_id", "alipay_agreement_id", "payscore_contract_id");

    /** 姓名类列：只留首字（法人/联系人/户名是自然人 PII；商户名/仓库名等业务名不在此列）。 */
    private static final Set<String> NAME_COLUMNS = Set.of(
            "legal_person", "contact_name", "alert_contact_name", "account_name",
            "payee_name", "real_name", "holder_name",
            // 第19轮A面：user_info.name/nickname 此前不在列名判据内，整行审计时明文进 detail
            "name", "nickname");

    /** 第19轮A面：整值抹掉的直连标识列（反馈联系方式自由文本、头像 URL 可含标识）。 */
    private static final Set<String> WIPE_COLUMNS = Set.of("contact_info", "avatar_url");

    private static final Pattern DB_KEY_VALUE =
            Pattern.compile("Key \\(([^)]*)\\)=\\(([^)]*)\\)");
    // (?!\() 排除 DB Detail 的 Key (col)=(value) 形态——那已由 DB_KEY_VALUE 先行脱敏，
    // 再被 key=value 规则加工会把 (138****5678) 误当电话二次截断。
    private static final Pattern SENSITIVE_ASSIGNMENT = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_])(phone_number|contact_phone|alert_contact_phone|phone|mobile|"
                    + "open_id|wx_open_id|wx_merchant_open_id|wx_official_open_id|union_id|"
                    + "account_no|bank_account|tax_no|id_card|email|contact_email|alert_contact_email|"
                    + "contact_info|nickname|avatar_url|contact_name|alert_contact_name|legal_person|"
                    + "business_license_no|food_business_license_no|license_image_url|business_license_url|"
                    + "webhook|webhook_url|callback_url|notify_url|wechat_receiver_id|receiver_id|"
                    + "password|passwd|secret|token|access_token|api_key|apikey|access_key|private_key|"
                    + "authorization|cookie|jwt|totp_secret|signing_key|code)\\s*=\\s*(?!\\()([^\\s,;\\]]+)");
    // 手机号变体：+86/86 前缀、空格/连字符分组（138 0000 0001）此前整段漏检，
    // 与 SensitiveMask.freeText / PhoneMask 同口径；纯 11 位仍命中。
    private static final Pattern PHONE = Pattern.compile(
            "(?<!\\d)(?:\\+?86[ -]?)?1[3-9]\\d(?:[ -]?\\d{4}){2}(?!\\d)");
    /** 座机：区号+分隔符+7/8 位（要求分隔符，避免误伤日期/编号串）。 */
    private static final Pattern LANDLINE = Pattern.compile(
            "(?<!\\d)(0\\d{2,3})[- ](\\d{7,8})(?!\\d)");
    /** 分组银行卡：4-4-4-4（空格/连字符）此前按纯数字长串判据整段漏检。 */
    private static final Pattern GROUPED_CARD = Pattern.compile(
            "(?<!\\d)(?:\\d{4}[ -]){3}\\d{4}(?:[ -]\\d{1,3})?(?!\\d)");
    private static final Pattern ID_CARD = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?![\\dXx])");
    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern LONG_DIGITS = Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)");

    /** 该列值进审计时是否必须脱敏（列名判据；值形态兜底见 {@link #maskText}）。 */
    public static boolean isSensitiveColumn(String column) {
        if (column == null) {
            return true;
        }
        String c = column.toLowerCase(Locale.ROOT);
        return SECRET_COLUMNS.contains(c)
                || NAME_COLUMNS.contains(c)
                || c.endsWith("_hash")
                || SECRET_COLUMN_PATTERNS.stream().anyMatch(c::contains)
                || c.contains("phone") || c.contains("mobile")
                || c.contains("account_no") || c.contains("bank_account")
                || c.contains("tax_no") || c.contains("id_card")
                || WIPE_COLUMNS.contains(c)
                // 第19轮A面：alert_contact_email 等 *_email 此前漏判（只认 email/contact_email 精确名）
                || c.equals("email") || c.endsWith("_email")
                || c.equals("address") || c.equals("contact_address")
                || c.equals("business_license_url") || c.equals("license_image_url")
                || c.equals("business_license_no") || c.equals("food_business_license_no")
                || c.equals("callback_url") || c.equals("notify_url")
                // 对账账单原文整行（含用户标识/对方账户/备注 PII）进审计必须按形态脱敏
                || c.equals("raw_detail");
    }

    /** 单列值脱敏：先按列名分级，非敏感列再按值形态兜底扫描。null 原样返回。 */
    public static String maskColumnValue(String column, Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value);
        if (s.isEmpty() || "null".equals(s)) {
            return s;
        }
        String c = column == null ? "" : column.toLowerCase(Locale.ROOT);
        if (SECRET_COLUMNS.contains(c) || c.endsWith("_hash")
                || SECRET_COLUMN_PATTERNS.stream().anyMatch(c::contains)) {
            return "***";
        }
        if (c.contains("phone") || c.contains("mobile")) {
            return PhoneMask.mask(s);
        }
        if (c.contains("id_card")) {
            return SensitiveMask.idCard(s);
        }
        if (c.contains("account_no") || c.contains("bank_account") || c.contains("tax_no")) {
            return SensitiveMask.bankCard(s);
        }
        if (WIPE_COLUMNS.contains(c)) {
            return "***";
        }
        if (c.equals("email") || c.endsWith("_email")) {
            return maskEmail(s);
        }
        if (NAME_COLUMNS.contains(c)) {
            return s.substring(0, 1) + "*";
        }
        if (c.equals("address") || c.equals("contact_address")) {
            return s.length() <= 6 ? "***" : s.substring(0, 6) + "***";
        }
        if (c.equals("business_license_url")) {
            // 执照图 URL 含自增 fileId，是枚举入口，审计里只记形态不记编号
            return "***/business-licenses/***";
        }
        if (c.equals("license_image_url") || c.equals("callback_url") || c.equals("notify_url")) {
            // 证照图/回调地址可能含 fileId 或签名令牌，整值抹掉
            return "***";
        }
        if (c.equals("business_license_no") || c.equals("food_business_license_no")) {
            return SensitiveMask.identifier(s);
        }
        if (c.equals("raw_detail")) {
            return SensitiveMask.freeText(s);
        }
        return maskText(s);
    }

    /**
     * 自由文本脱敏：DB duplicate key / 外键 Detail 的列值、敏感 {@code key=value}、
     * 以及裸露的手机号 / 身份证 / 邮箱 / 长账号数字串。非 PII 文本原样返回。
     */
    public static String maskText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = maskDbKeyValues(text);
        out = replaceAll(out, SENSITIVE_ASSIGNMENT,
                m -> m.group(1) + "=" + maskAssignmentValue(m.group(1), m.group(2)));
        out = replaceAll(out, ID_CARD, m -> SensitiveMask.idCard(m.group()));
        out = replaceAll(out, GROUPED_CARD, m -> {
            String digits = m.group().replaceAll("\\D", "");
            return "****" + digits.substring(digits.length() - 4);
        });
        out = replaceAll(out, LANDLINE,
                m -> m.group(1) + "-****" + m.group(2).substring(m.group(2).length() - 4));
        out = replaceAll(out, PHONE, m -> PhoneMask.mask(m.group()));
        out = replaceAll(out, EMAIL, m -> maskEmail(m.group()));
        out = replaceAll(out, LONG_DIGITS, m -> SensitiveMask.bankCard(m.group()));
        return out;
    }

    /** PG Detail 形态 {@code Key (col1, col2)=(v1, v2)}：列名保留（排障要），列值逐个脱敏。 */
    private static String maskDbKeyValues(String text) {
        return replaceAll(text, DB_KEY_VALUE, m -> {
            String[] values = m.group(2).split(", ", -1);
            StringBuilder masked = new StringBuilder();
            for (int i = 0; i < values.length; i++) {
                if (i > 0) {
                    masked.append(", ");
                }
                masked.append(maskLooseValue(values[i]));
            }
            return "Key (" + m.group(1) + ")=(" + masked + ")";
        });
    }

    private static String maskAssignmentValue(String key, String value) {
        // 审计 detail 的 col=old->new 形态：两侧分别脱敏，避免把箭头当值的一部分
        int arrow = value.indexOf("->");
        if (arrow >= 0) {
            return maskColumnValue(key, value.substring(0, arrow))
                    + "->" + maskColumnValue(key, value.substring(arrow + 2));
        }
        return maskColumnValue(key, value);
    }

    /** 无列名上下文的值：形态命中走对应脱敏，否则只留尾 4 位（短值整抹）。 */
    private static String maskLooseValue(String value) {
        if (value == null || value.isEmpty() || "null".equals(value)) {
            return value;
        }
        if (PHONE.matcher(value).matches()) {
            return PhoneMask.mask(value);
        }
        if (ID_CARD.matcher(value).matches()) {
            return SensitiveMask.idCard(value);
        }
        if (EMAIL.matcher(value).matches()) {
            return maskEmail(value);
        }
        String masked = maskText(value);
        if (!masked.equals(value)) {
            return masked;
        }
        return value.length() <= 4 ? "***" : "****" + value.substring(value.length() - 4);
    }

    private static String maskEmail(String email) {
        return SensitiveMask.email(email);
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

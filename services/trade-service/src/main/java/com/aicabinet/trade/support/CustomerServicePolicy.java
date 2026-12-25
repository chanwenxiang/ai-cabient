package com.aicabinet.trade.support;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * 第六轮【售后客服】统一口径（单一真值源）：
 * 争议优先级 P0-P3 与 SLA 分档、反馈 SLA/分流、客服动钱额度判定。
 *
 * <p>此前 SLA 三处不一致：{@code dispute.sla.hours} 配置（默认 48）、
 * {@code DisputeSlaProperties.hours}（application.yml 默认 48）与各入口散落的
 * 「统一 N 小时」假设。现统一为按优先级分档：P0 4h / P1 24h / P2 48h / P3 72h，
 * 旧配置键仅作未知优先级的兜底，不再决定新建工单的 sla_due_at。</p>
 *
 * <p>金额一律整数分。</p>
 */
public final class CustomerServicePolicy {

    private CustomerServicePolicy() {
    }

    // ── 争议优先级 / SLA ─────────────────────────────────────────────

    /** 历史优先级值归一到 P0-P3（URGENT→P0，HIGH→P1，NORMAL→P2，LOW→P3）。 */
    public static String normalizePriority(String raw) {
        if (raw == null || raw.isBlank()) {
            return "P2";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "P0", "URGENT", "CRITICAL" -> "P0";
            case "P1", "HIGH" -> "P1";
            case "P2", "NORMAL", "MEDIUM" -> "P2";
            case "P3", "LOW" -> "P3";
            default -> "P2";
        };
    }

    /** 排序权重：P0 最小（最优先）。 */
    public static int priorityRank(String priority) {
        return switch (normalizePriority(priority)) {
            case "P0" -> 0;
            case "P1" -> 1;
            case "P2" -> 2;
            default -> 3;
        };
    }

    /** SLA 分档（小时）：P0 4 / P1 24 / P2 48 / P3 72。 */
    public static int slaHours(String priority) {
        return switch (normalizePriority(priority)) {
            case "P0" -> 4;
            case "P1" -> 24;
            case "P2" -> 48;
            default -> 72;
        };
    }

    public static Instant slaDueAt(String priority, Instant from) {
        Instant base = from == null ? Instant.now() : from;
        return base.plus(Duration.ofHours(slaHours(priority)));
    }

    /**
     * 按金额/类型计算初始优先级（落库值）：
     * 金额 ≥¥500→P0，≥¥200→P1，≥¥50→P2，否则 P3；
     * 支付类（PAYMENT）与无录像（VIDEO_MISSING）各升一级（证据/资金风险更高）；
     * 识别类空结果（reviewCode=EMPTY/UNMAPPED）至少 P1（用户可能被错扣/漏扣）。
     */
    public static String computePriority(Integer amountCents, String category, String reviewCode) {
        int amount = amountCents == null ? 0 : Math.max(0, amountCents);
        int rank;
        if (amount >= 50_000) {
            rank = 0;
        } else if (amount >= 20_000) {
            rank = 1;
        } else if (amount >= 5_000) {
            rank = 2;
        } else {
            rank = 3;
        }
        String cat = category == null ? "" : category.trim().toUpperCase(Locale.ROOT);
        if ("PAYMENT".equals(cat) || "VIDEO_MISSING".equals(cat)) {
            rank = Math.max(0, rank - 1);
        }
        String code = reviewCode == null ? "" : reviewCode.trim().toUpperCase(Locale.ROOT);
        if ("EMPTY".equals(code) || "UNMAPPED".equals(code)) {
            rank = Math.min(rank, 1);
        }
        return "P" + rank;
    }

    /**
     * 等待时长升级：开单后等待 ≥24h 至少 P1，≥48h 升 P0。
     * 只升不降；返回升级后的优先级（未升级返回原值归一结果）。
     */
    public static String escalateByWaiting(String priority, Instant createdAt, Instant now) {
        String current = normalizePriority(priority);
        if (createdAt == null || now == null || !now.isAfter(createdAt)) {
            return current;
        }
        long waitedHours = Duration.between(createdAt, now).toHours();
        int rank = priorityRank(current);
        if (waitedHours >= 48) {
            rank = 0;
        } else if (waitedHours >= 24) {
            rank = Math.min(rank, 1);
        }
        return "P" + rank;
    }

    /** admin 列表默认排序比较器（超时优先 &gt; priority &gt; 创建时间升序），与 Mapper SQL 同口径。 */
    public static int compareForAdminList(boolean aOverdue, String aPriority, Instant aCreated,
                                          boolean bOverdue, String bPriority, Instant bCreated) {
        if (aOverdue != bOverdue) {
            return aOverdue ? -1 : 1;
        }
        int byPriority = Integer.compare(priorityRank(aPriority), priorityRank(bPriority));
        if (byPriority != 0) {
            return byPriority;
        }
        Instant ac = aCreated == null ? Instant.MAX : aCreated;
        Instant bc = bCreated == null ? Instant.MAX : bCreated;
        return ac.compareTo(bc);
    }

    // ── 反馈 SLA / 分流 ──────────────────────────────────────────────

    /** 反馈 SLA（小时）：投诉 24 / 故障 48 / 建议 72 / 表扬 72。 */
    public static int feedbackSlaHours(String feedbackType) {
        String type = feedbackType == null ? "" : feedbackType.trim().toUpperCase(Locale.ROOT);
        return switch (type) {
            case "COMPLAINT" -> 24;
            case "BUG" -> 48;
            default -> 72;
        };
    }

    /** 反馈分类分流：按内容关键词归类，决定 routeTo（处理队列）。 */
    public static String feedbackTriageCategory(String feedbackType, String content) {
        String text = content == null ? "" : content;
        if (containsAny(text, "退款", "扣款", "多扣", "收费", "支付", "余额", "优惠券", "券")) {
            return "PAYMENT";
        }
        if (containsAny(text, "开门", "柜门", "扫码", "识别", "录像", "摄像头", "离线", "故障", "打不开")) {
            return "DEVICE";
        }
        if (containsAny(text, "过期", "变质", "破损", "缺货", "商品", "食品", "饮料")) {
            return "PRODUCT";
        }
        if (containsAny(text, "客服", "态度", "回复", "电话", "投诉")) {
            return "SERVICE";
        }
        String type = feedbackType == null ? "" : feedbackType.trim().toUpperCase(Locale.ROOT);
        return "BUG".equals(type) ? "DEVICE" : "GENERAL";
    }

    /** 分流队列：支付/服务/综合→平台客服，设备→运维，商品→商户运营。 */
    public static String feedbackRouteTo(String triageCategory) {
        String cat = triageCategory == null ? "" : triageCategory.trim().toUpperCase(Locale.ROOT);
        return switch (cat) {
            case "DEVICE" -> "OPS_DEVICE";
            case "PRODUCT" -> "MERCHANT_OPS";
            default -> "CUSTOMER_SERVICE";
        };
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    // ── 客服动钱额度 ─────────────────────────────────────────────────

    /** 单笔免审批额度默认 10000 分 = ¥100（V637 由 ¥50 放宽，配置 cs.money.single_limit_cents）。 */
    public static final int DEFAULT_SINGLE_LIMIT_CENTS = 10_000;
    /** 单日累计免审批额度默认 100000 分 = ¥1000（V637 由 ¥500 放宽，配置 cs.money.daily_limit_cents）。 */
    public static final int DEFAULT_DAILY_LIMIT_CENTS = 100_000;
    /**
     * 平台担责小额免审上限默认 3000 分 = ¥30（配置 cs.money.platform_exempt_max_cents，V637 种子）。
     * ≤ 此额的 PLATFORM 动钱免审批但仍记台账（CsMoneyGuardService RESERVED→EXECUTED）；
     * 单笔/日累计额度仍照常约束，防拆单绕日限。
     */
    public static final int DEFAULT_PLATFORM_EXEMPT_MAX_CENTS = 3_000;
    public static final String KEY_PLATFORM_EXEMPT_MAX_CENTS = "cs.money.platform_exempt_max_cents";

    /**
     * 是否需要审批：单笔 &gt; 单笔额度，或当日累计（含本笔）&gt; 日额度，
     * 或责任方 = PLATFORM 且金额 &gt; 平台小额免审上限（≤¥30 免审记台账）。
     * 运营管理员（ops:admin）不受额度限，调用方先行豁免，不进本判定。
     */
    public static boolean requiresApproval(long amountCents, long dailyUsedCents,
                                           String responsibilityParty,
                                           int singleLimitCents, int dailyLimitCents,
                                           int platformExemptMaxCents) {
        long amount = Math.max(0L, amountCents);
        if (responsibilityParty != null
                && "PLATFORM".equalsIgnoreCase(responsibilityParty.trim())
                && amount > Math.max(0, platformExemptMaxCents)) {
            return true;
        }
        if (amount > Math.max(0, singleLimitCents)) {
            return true;
        }
        return dailyUsedCents + amount > Math.max(0, dailyLimitCents);
    }

    /** 兼容旧签名：平台免审上限取默认 ¥30。 */
    public static boolean requiresApproval(long amountCents, long dailyUsedCents,
                                           String responsibilityParty,
                                           int singleLimitCents, int dailyLimitCents) {
        return requiresApproval(amountCents, dailyUsedCents, responsibilityParty,
                singleLimitCents, dailyLimitCents, DEFAULT_PLATFORM_EXEMPT_MAX_CENTS);
    }

    /** 驳回/拒绝类裁决理由校验：必填且至少 4 字（具体理由，不能只写「驳回」）。 */
    public static boolean isValidRejectReason(String reason) {
        return reason != null && reason.trim().length() >= 4;
    }

    /** 满意度评分校验：1-5 整数。 */
    public static boolean isValidRating(Integer rating) {
        return rating != null && rating >= 1 && rating <= 5;
    }
}

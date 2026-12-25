package com.aicabinet.common.constants;

import java.util.Locale;
import java.util.Set;

/**
 * 促销成本承担方（2026-12-24 业务审查拍板）：活动 / 券让利由谁承担。
 *
 * <ul>
 *   <li>{@link #MERCHANT}（默认）：商户承担——与历史口径一致，存量活动/券迁移后即此值，
 *       让利已体现在券后实付与分账里，月结单只展示不另扣。</li>
 *   <li>{@link #PLATFORM}：平台承担——只允许投自营柜机（{@code device_info.coop_mode='SELF'}），
 *       创建/编辑/启用时由 {@code PromotionCostBearerGuard} 校验投放范围不含非自营柜；
 *       月结单按承担方拆分展示让利行，平台份额不转嫁商户。</li>
 * </ul>
 *
 * <p>null / 空白一律归一为 {@link #MERCHANT}（老客户端不传字段、存量行未回填时不改变既有口径）；
 * 非空非法值抛 {@link IllegalArgumentException}，写入侧转 400，不静默降级。</p>
 */
public final class PromotionCostBearer {

    public static final String PLATFORM = "PLATFORM";
    public static final String MERCHANT = "MERCHANT";

    public static final Set<String> ALLOWED = Set.of(PLATFORM, MERCHANT);

    private PromotionCostBearer() {
    }

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return MERCHANT;
        }
        String v = raw.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED.contains(v)) {
            throw new IllegalArgumentException(
                    "costBearer 必须是 PLATFORM/MERCHANT 之一，实际: " + raw);
        }
        return v;
    }

    public static boolean isPlatform(String raw) {
        return PLATFORM.equals(normalize(raw));
    }
}

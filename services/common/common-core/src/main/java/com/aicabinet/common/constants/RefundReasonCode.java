package com.aicabinet.common.constants;

import java.util.Locale;
import java.util.Optional;

/**
 * 退款原因代码（第四轮 C15，2026-12-24）：是否回库由本枚举的映射表决定，
 * 不再靠原因文案关键词推断（复合文案如「没拿破损的那件」必然误判）。
 *
 * <p>映射口径（食品安全优先）：
 * <ul>
 *   <li>回库=true：货仍在柜内/从未离柜（未拿、误识别、多扣）——回库只是账面恢复。</li>
 *   <li>回库=false：货已离柜或已不可再售（破损、过期、变质、质量、异物、已拿走仅退款）。
 *       其中 {@link #neverRestore()} 的破损/过期/变质/异物为强制不回库，
 *       请求显式 {@code restoreInventory=true} 也不能覆盖（见 RefundInventoryPolicy）。</li>
 *   <li>{@link #OTHER}：无映射结论，回落调用方默认（运营默认不回库、消费者自助默认回库）。</li>
 * </ul>
 *
 * <p>前端须在退款/争议结案时传 {@code reasonCode}（本枚举名）；未传时服务端不猜文案，
 * 只用显式 restoreInventory 或角色默认——存量客户端兼容，但运营端应尽快接入下拉选择。
 */
public enum RefundReasonCode {
    /** 未拿走/空拿：货在柜内。 */
    NOT_TAKEN(true, false),
    /** 识别有误（多识别/错识别）：货在柜内。 */
    MISRECOGNITION(true, false),
    /** 多扣/重复扣款：账面恢复。 */
    OVERCHARGE(true, false),
    /** 已拿走、仅退款不退货。 */
    KEPT_GOODS(false, false),
    /** 破损/损坏：强制不回库。 */
    DAMAGED(false, true),
    /** 过期/临期已不可售：强制不回库。 */
    EXPIRED(false, true),
    /** 变质/质量问题：强制不回库。 */
    SPOILED(false, true),
    /** 异物：强制不回库。 */
    FOREIGN_OBJECT(false, true),
    /** 其他：无映射结论。 */
    OTHER(null, false);

    private final Boolean restoreInventory;
    private final boolean neverRestore;

    RefundReasonCode(Boolean restoreInventory, boolean neverRestore) {
        this.restoreInventory = restoreInventory;
        this.neverRestore = neverRestore;
    }

    /** 映射结论；OTHER 为 null（回落默认）。 */
    public Boolean restoreInventory() {
        return restoreInventory;
    }

    /** 破损/过期/变质/异物：显式参数不能覆盖为回库。 */
    public boolean neverRestore() {
        return neverRestore;
    }

    /** 解析请求传入的代码；空/未知返回 empty（调用方决定 400 还是回落，见 Policy.requireValid）。 */
    public static Optional<RefundReasonCode> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (RefundReasonCode code : values()) {
            if (code.name().equals(normalized)) {
                return Optional.of(code);
            }
        }
        return Optional.empty();
    }

    public static boolean isKnown(String raw) {
        return raw == null || raw.isBlank() || parse(raw).isPresent();
    }
}

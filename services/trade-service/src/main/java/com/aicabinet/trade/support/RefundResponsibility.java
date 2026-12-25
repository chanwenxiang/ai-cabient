package com.aicabinet.trade.support;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.Set;

/**
 * 退款 / 免单责任方（V605，2026-12-24 商户治理拍板）。
 *
 * <ul>
 *   <li>{@code PLATFORM} / {@code VENDOR}：平台或识别厂商责任（如误识别）——不冲商户钱包、
 *       不发起微信分账回退，商户应得份额由平台成本台账
 *       （{@code platform_refund_cost_ledger}）承担；</li>
 *   <li>{@code MERCHANT}：存量默认，维持原冲正行为；</li>
 *   <li>{@code CONSUMER}：消费者责任的归因记录（如维持原账单 KEEP）。若运营仍决定退款，
 *       本期按存量口径冲商户——「消费者责任仍退款时由谁出钱」未拍板，禁止在此猜测改钱向，
 *       需业务确认后再扩 {@link #isPlatformBorne(String)}。</li>
 * </ul>
 *
 * <p>责任方只能由运营裁决 / 运营退款入口传入；消费者自助退款与商户自助结案在入口处
 * 强制 {@code MERCHANT}，防止受益方自行把成本转嫁平台。</p>
 */
public final class RefundResponsibility {

    public static final String PLATFORM = "PLATFORM";
    public static final String MERCHANT = "MERCHANT";
    public static final String VENDOR = "VENDOR";
    public static final String CONSUMER = "CONSUMER";

    private static final Set<String> ALL = Set.of(PLATFORM, MERCHANT, VENDOR, CONSUMER);

    private RefundResponsibility() {}

    /** 空值回落存量默认 MERCHANT；非法值 400（不静默吞掉运营的裁决输入）。 */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return MERCHANT;
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (!ALL.contains(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "不支持的退款责任方: " + raw + "（PLATFORM/MERCHANT/VENDOR/CONSUMER）");
        }
        return value;
    }

    /** 平台 / 厂商责任：不冲商户钱包，进平台成本台账。 */
    public static boolean isPlatformBorne(String party) {
        return PLATFORM.equals(party) || VENDOR.equals(party);
    }
}

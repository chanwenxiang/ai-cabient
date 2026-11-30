package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MA-397：充值退款 reason 必须保住「尾部 #orderId」供对账查单器反解。 */
class PaymentServiceReasonSuffixTest {

    @Test
    void longReason_keepsOrderIdSuffixWithinLimit() {
        String base = "x".repeat(200);

        String out = PaymentService.rechargeRefundReasonWithOrderId(base, "R20260101001", 128);

        assertTrue(out.length() <= 128, "reason 不得超过 128：" + out.length());
        assertTrue(out.endsWith(" #R20260101001"), "尾缀被截掉，告警 SQL 永远 JOIN 不上：" + out);
    }

    @Test
    void reasonAlreadyContainingOrderId_unchanged() {
        String base = "已有 #R20260101001 的说明";

        assertEquals(base, PaymentService.rechargeRefundReasonWithOrderId(base, "R20260101001", 128));
    }

    @Test
    void reasonContainingOrderIdBeyondWindow_stillResolvable() {
        // WA-031：单号出现在截断窗口之外时，旧行为直接返回截断结果 ⇒ 反解得 null ⇒ 查单静默跳过。
        // 新行为：截断结果不含完整单号时兜底补尾缀，保证契约「截断结果可反解出单号」恒成立。
        String base = "x".repeat(120) + "订单 #R20260101001 已发起";

        String out = PaymentService.rechargeRefundReasonWithOrderId(base, "R20260101001", 128);

        assertTrue(out.length() <= 128, "reason 不得超过 128：" + out.length());
        assertTrue(out.contains("R20260101001"), "单号必须可反解：" + out);
    }

    @Test
    void reasonContainingOrderIdOnlyAtFront_stillGetsParseableSuffix() {
        String base = "R20260101001 " + "x".repeat(200);

        String out = PaymentService.rechargeRefundReasonWithOrderId(base, "R20260101001", 128);

        assertTrue(out.length() <= 128);
        assertTrue(out.endsWith(" #R20260101001"), "单号只在句首时对账器无法从尾部反解：" + out);
    }

    @Test
    void emojiBoundary_notSplit() {
        String base = "🍎".repeat(100);

        String out = PaymentService.rechargeRefundReasonWithOrderId(base, "R20260101001", 128);

        assertTrue(out.endsWith(" #R20260101001"));
        String suffix = " #R20260101001";
        char lastBody = out.charAt(out.length() - suffix.length() - 1);
        assertFalse(Character.isHighSurrogate(lastBody), "截断不得留下孤代理（emoji 被切半）");
    }
}
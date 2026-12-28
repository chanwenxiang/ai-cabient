package com.aicabinet.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SensitiveMaskTest {

    @Test
    void phoneMask_masksMiddleAndShortNumbers() {
        assertEquals("139****0001", PhoneMask.mask("13900000001"));
        assertEquals("139****0001", PhoneMask.mask(" 13900000001 "));
        assertEquals("****", PhoneMask.mask("123456"));
    }

    @Test
    void phoneMask_blankOrNullPreserved() {
        assertEquals(null, PhoneMask.mask(null));
        assertEquals("", PhoneMask.mask(""));
        assertEquals("   ", PhoneMask.mask("   "));
    }

    @Test
    void starInRawValue_doesNotBypassMasking() {
        // 自带星号的原文不得整串透传：幂等只认确切掩码形态。
        assertEquals("138****8000", PhoneMask.mask("13800138000*"));
        assertEquals("138****8000", PhoneMask.mask("138****8000"));
        assertEquals("z***@example.com", SensitiveMask.email("zhangsan*@example.com"));
        assertEquals("9131****000X", SensitiveMask.taxNo("91310000MA1FL0000X*"));
    }

    @Test
    void idCard_masksAllMiddleDigitsOf18DigitId() {
        String masked = SensitiveMask.idCard("110101199001011234");
        assertEquals("110***********1234", masked);
        assertFalse(masked.contains("19900101"), "生日段不得外露");
        assertEquals("***", SensitiveMask.idCard("1234567"), "少于 8 位必须全掩，不能留首尾");
        assertEquals(null, SensitiveMask.idCard(null));
        assertEquals("", SensitiveMask.idCard(""));
    }

    @Test
    void bankCard_keepsOnlyLast4AndStripsSpaces() {
        assertEquals("****7890", SensitiveMask.bankCard("6222021234567890"));
        assertEquals("****7890", SensitiveMask.bankCard("6222 0212 3456 7890"));
        assertEquals("****", SensitiveMask.bankCard("123"));
        assertEquals(null, SensitiveMask.bankCard(null));
        assertEquals("  ", SensitiveMask.bankCard("  "));
    }

    @Test
    void name_keepsOnlyFirstChar() {
        assertEquals("张**", SensitiveMask.name("张三丰"));
        assertEquals("张*", SensitiveMask.name("张三"));
        assertEquals("*", SensitiveMask.name("张"));
        assertEquals(null, SensitiveMask.name(null));
    }

    @Test
    void identifier_sameShapeAsPhoneMask() {
        assertEquals("rec****3456", SensitiveMask.identifier("receiver-123456"));
        assertEquals("***", SensitiveMask.identifier("short"));
        assertEquals(null, SensitiveMask.identifier(null));
    }

    @Test
    void email_keepsFirstCharAndDomainOnly() {
        assertEquals("z***@example.com", SensitiveMask.email("zhangsan@example.com"));
        assertEquals("***", SensitiveMask.email("not-an-email"));
        assertEquals(null, SensitiveMask.email(null));
        assertEquals("", SensitiveMask.email(""));
    }

    @Test
    void taxNo_keepsFirst4Last4AndIsIdempotent() {
        assertEquals("9131****000X", SensitiveMask.taxNo("91310000MA1FL0000X"));
        assertEquals("9131****000X", SensitiveMask.taxNo("9131****000X"));
        assertEquals("****", SensitiveMask.taxNo("12345"));
        assertEquals(null, SensitiveMask.taxNo(null));
        assertEquals("", SensitiveMask.taxNo(""));
        assertEquals("z***@example.com", SensitiveMask.email("z***@example.com"));
    }

    @Test
    void url_hidesWholeAddressButSignalsPresence() {
        assertEquals("***", SensitiveMask.url("https://example.com/license/secret.png"));
        assertEquals(null, SensitiveMask.url(null));
        assertEquals("", SensitiveMask.url(""));
    }

    @Test
    void freeText_billRawLine_masksIdentifiersKeepsAmountAndStatus() {
        // 合成账单行：时间/金额/状态保留，用户标识/流水号/对方账户/备注里的 PII 全掩
        String raw = "`2026-12-26 10:00:00`,`wx1234567890abcdef`,`oAbCdEfGhIjKlMnOpQrStUv`,"
                + "`4200001234202612261234567890`,`SUCCESS`,`3.50`,`备注 13800138000 zhangsan@example.com`";
        String masked = SensitiveMask.freeText(raw);
        assertFalse(masked.contains("wx1234567890abcdef"), masked);
        assertFalse(masked.contains("oAbCdEfGhIjKlMnOpQrStUv"), masked);
        assertFalse(masked.contains("4200001234202612261234567890"), masked);
        assertFalse(masked.contains("13800138000"), masked);
        assertFalse(masked.contains("zhangsan@example.com"), masked);
        assertTrue(masked.contains("138****8000"), masked);
        assertTrue(masked.contains("z***@example.com"), masked);
        assertTrue(masked.contains("2026-12-26 10:00:00"), masked);
        assertTrue(masked.contains("SUCCESS"), masked);
        assertTrue(masked.contains("3.50"), masked);
        // 幂等：已脱敏再过一遍不变
        assertEquals(masked, SensitiveMask.freeText(masked));
    }

    @Test
    void freeText_secretKvUrlIdCardTaxNoMasked() {
        String masked = SensitiveMask.freeText(
                "download_url=https://example.com/bill?sign=abc123 token=sk-live-123456 "
                        + "证件 110101199001011234 税号 91310000MA1FL0000X 卡 6222021234567890");
        assertFalse(masked.contains("example.com/bill"), masked);
        assertFalse(masked.contains("sk-live-123456"), masked);
        assertFalse(masked.contains("110101199001011234"), masked);
        assertFalse(masked.contains("91310000MA1FL0000X"), masked);
        assertFalse(masked.contains("6222021234567890"), masked);
        assertEquals(null, SensitiveMask.freeText(null));
        assertEquals("", SensitiveMask.freeText(""));
        assertEquals("status=OPEN 金额 3.50", SensitiveMask.freeText("status=OPEN 金额 3.50"));
    }
}

package com.aicabinet.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SensitiveMaskTest {

    @Test
    void phoneMask_masksMiddleAndShortNumbers() {
        assertEquals("139****0001", PhoneMask.mask("13900000001"));
        assertEquals("139****0001", PhoneMask.mask(" 13900000001 "));
        assertEquals("***", PhoneMask.mask("123456"));
    }

    @Test
    void phoneMask_blankOrNullPreserved() {
        assertEquals(null, PhoneMask.mask(null));
        assertEquals("", PhoneMask.mask(""));
        assertEquals("   ", PhoneMask.mask("   "));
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
}

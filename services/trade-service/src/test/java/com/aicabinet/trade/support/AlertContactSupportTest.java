package com.aicabinet.trade.support;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AlertContactSupportTest {

    @Test
    void normalizePhone_acceptsMobileAndLandline() {
        assertEquals("13800138000", AlertContactSupport.normalizePhone(" 13800138000 "));
        assertEquals("0755-12345678", AlertContactSupport.normalizePhone("0755-12345678"));
        assertEquals("01012345678", AlertContactSupport.normalizePhone("01012345678"));
    }

    @Test
    void normalizePhone_blankMeansClear() {
        assertNull(AlertContactSupport.normalizePhone(null));
        assertNull(AlertContactSupport.normalizePhone(""));
        assertNull(AlertContactSupport.normalizePhone("   "));
    }

    @Test
    void normalizePhone_rejectsGarbage() {
        for (String bad : new String[]{"12345", "23800138000", "1380013800", "138001380000", "电话138"}) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> AlertContactSupport.normalizePhone(bad), bad);
            assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        }
    }

    @Test
    void normalizeName_trimsBlankClearsAndCapsLength() {
        assertEquals("张三", AlertContactSupport.normalizeName(" 张三 "));
        assertNull(AlertContactSupport.normalizeName("  "));
        assertThrows(ResponseStatusException.class,
                () -> AlertContactSupport.normalizeName("名".repeat(65)));
    }
}

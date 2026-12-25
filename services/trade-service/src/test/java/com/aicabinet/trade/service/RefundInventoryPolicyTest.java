package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** C15：回库由原因代码映射决定，不靠文案关键词；破损/过期强制不回库。 */
class RefundInventoryPolicyTest {

    @Test
    void damagedOrExpired_neverRestore_evenWhenExplicitTrue() {
        assertFalse(RefundInventoryPolicy.resolve(true, "DAMAGED", true));
        assertFalse(RefundInventoryPolicy.resolve(true, "EXPIRED", true));
        assertFalse(RefundInventoryPolicy.resolve(true, "SPOILED", true));
        assertFalse(RefundInventoryPolicy.resolve(true, "FOREIGN_OBJECT", true));
        assertTrue(RefundInventoryPolicy.neverRestore("damaged"));
    }

    @Test
    void reasonCodeMappingWinsOverExplicit() {
        assertTrue(RefundInventoryPolicy.resolve(false, "NOT_TAKEN", false));
        assertTrue(RefundInventoryPolicy.resolve(null, "MISRECOGNITION", false));
        assertTrue(RefundInventoryPolicy.resolve(null, "OVERCHARGE", false));
        assertFalse(RefundInventoryPolicy.resolve(true, "KEPT_GOODS", true));
    }

    @Test
    void noCode_fallsBackToExplicitThenDefault_noKeywordGuessing() {
        assertTrue(RefundInventoryPolicy.resolve(true, null, false));
        assertFalse(RefundInventoryPolicy.resolve(false, null, true));
        assertTrue(RefundInventoryPolicy.resolve(null, null, true));
        assertFalse(RefundInventoryPolicy.resolve(null, "OTHER", false));
        assertTrue(RefundInventoryPolicy.resolve(null, "OTHER", true));
    }

    @Test
    void unknownCode_rejected400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> RefundInventoryPolicy.resolve(true, "BROKEN", true));
        assertEquals(400, ex.getStatusCode().value());
    }
}

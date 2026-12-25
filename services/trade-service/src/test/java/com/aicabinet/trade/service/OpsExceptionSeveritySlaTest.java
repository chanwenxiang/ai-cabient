package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aicabinet.trade.domain.OpsException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** V620 路B：severity 枚举化、CRITICAL SLA 短于 HIGH、SLA 扫描判定。 */
class OpsExceptionSeveritySlaTest {

    @Test
    void normalize_illegalBecomesMediumNotLow() {
        assertEquals(OpsExceptionSeverity.MEDIUM, OpsExceptionSeverity.normalize("URGENT"));
        assertEquals(OpsExceptionSeverity.MEDIUM, OpsExceptionSeverity.normalize(null));
        assertEquals(OpsExceptionSeverity.MEDIUM, OpsExceptionSeverity.normalize(""));
        assertNull(OpsExceptionSeverity.parse("URGENT"));
        assertEquals(OpsExceptionSeverity.HIGH, OpsExceptionSeverity.normalize(" high "));
    }

    @Test
    void criticalSlaShorterThanHigh() {
        Instant from = Instant.parse("2026-12-24T00:00:00Z");
        assertTrue(OpsExceptionSeverity.CRITICAL.slaDueFrom(from)
                .isBefore(OpsExceptionSeverity.HIGH.slaDueFrom(from)));
        assertEquals(1, OpsExceptionSeverity.CRITICAL.slaHours());
        assertEquals(4, OpsExceptionSeverity.HIGH.slaHours());
    }

    @Test
    void escalated_bumpsOneLevelAndCapsAtCritical() {
        assertEquals(OpsExceptionSeverity.MEDIUM, OpsExceptionSeverity.LOW.escalated());
        assertEquals(OpsExceptionSeverity.CRITICAL, OpsExceptionSeverity.HIGH.escalated());
        assertEquals(OpsExceptionSeverity.CRITICAL, OpsExceptionSeverity.CRITICAL.escalated());
    }

    @Test
    void decide_remindEscalateChase() {
        Instant now = Instant.parse("2026-12-24T12:00:00Z");
        OpsException item = new OpsException();
        item.setSlaDueAt(now.plusSeconds(1800));
        var d1 = OpsExceptionSlaScheduler.decide(item, now, 60, 4);
        assertTrue(d1.remind());
        assertFalse(d1.escalate());

        item.setSlaReminderAt(now);
        assertFalse(OpsExceptionSlaScheduler.decide(item, now, 60, 4).remind());

        item.setSlaDueAt(now.minusSeconds(60));
        var d2 = OpsExceptionSlaScheduler.decide(item, now, 60, 4);
        assertTrue(d2.escalate());
        assertFalse(d2.chase());

        item.setSlaEscalatedAt(now.minusSeconds(3600));
        item.setLastRemindedAt(now.minusSeconds(3600));
        assertFalse(OpsExceptionSlaScheduler.decide(item, now, 60, 4).chase());
        item.setLastRemindedAt(now.minusSeconds(5 * 3600));
        assertTrue(OpsExceptionSlaScheduler.decide(item, now, 60, 4).chase());
    }
}

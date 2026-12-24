package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.aicabinet.trade.service.support.MetricsDictionary;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** V620 路B 指标字典：真 7 天窗口、客单价同源、Asia/Shanghai。 */
class MetricsDictionaryTest {

    @Test
    void windowStart_trueSevenDaysIncludingToday() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        // 真 7 天：12-18 00:00 Asia/Shanghai = 12-17T16:00Z（此前 minusDays(7) 为 12-17 起共 8 天）
        assertEquals(Instant.parse("2026-12-17T16:00:00Z"),
                MetricsDictionary.windowStart(7, today));
        assertEquals(Instant.parse("2026-12-10T16:00:00Z"),
                MetricsDictionary.windowStart(14, today));
        assertEquals(Instant.parse("2026-12-23T16:00:00Z"),
                MetricsDictionary.windowStart(1, today));
    }

    @Test
    void avgOrder_sameSourceAndZeroDenominator() {
        assertEquals(250, MetricsDictionary.avgOrderCents(1000, 4));
        assertEquals(0, MetricsDictionary.avgOrderCents(1000, 0));
    }

    @Test
    void zoneIsShanghai() {
        assertEquals("Asia/Shanghai", MetricsDictionary.ZONE.getId());
    }
}

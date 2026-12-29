package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.aicabinet.common.dto.UpsertSiteRentSplitRulesRequest.Rule;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** 租金分账生效期分段校验：两期各 100% 可存，任一段子集 ≠100% 拒存。 */
class SiteRentSplitEffectiveSegmentsTest {

    private static Rule rule(String party, int bps, LocalDate from, LocalDate to) {
        return new Rule(null, party, null, bps, 0, "ACTIVE", from, to);
    }

    @Test
    void twoPeriodsEachFullShareAccepted() {
        List<Rule> rules = List.of(
                rule("LANDLORD", 6000, null, LocalDate.of(2026, 12, 31)),
                rule("PLATFORM", 4000, null, LocalDate.of(2026, 12, 31)),
                rule("LANDLORD", 5000, LocalDate.of(2027, 1, 1), null),
                rule("PLATFORM", 5000, LocalDate.of(2027, 1, 1), null));
        assertDoesNotThrow(() -> SiteRentSplitService.validateEffectiveSegments(rules, 100_000L));
    }

    @Test
    void subsetNotFullShareRejected() {
        // 全部合计 100% 但每期子集只有 60%/40%，出账必失败，保存时就应拒
        List<Rule> rules = List.of(
                rule("LANDLORD", 6000, null, LocalDate.of(2026, 12, 31)),
                rule("PLATFORM", 4000, LocalDate.of(2027, 1, 1), null));
        assertThrows(ResponseStatusException.class,
                () -> SiteRentSplitService.validateEffectiveSegments(rules, 100_000L));
    }

    @Test
    void overlappingPeriodsDoubleCountRejected() {
        List<Rule> rules = List.of(
                rule("LANDLORD", 10000, null, null),
                rule("PLATFORM", 10000, LocalDate.of(2027, 1, 1), null));
        assertThrows(ResponseStatusException.class,
                () -> SiteRentSplitService.validateEffectiveSegments(rules, 100_000L));
    }
}

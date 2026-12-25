package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** V621：召回对照组哈希分流——稳定同组、约 10% 对照。 */
class RecallExperimentServiceTest {

    @Test
    void controlAssignment_stableForSameUser() {
        for (long userId = 1; userId <= 100; userId++) {
            assertEquals(RecallExperimentService.isControl(userId),
                    RecallExperimentService.isControl(userId));
        }
    }

    @Test
    void controlShare_aboutTenPercent() {
        int control = 0;
        int total = 10000;
        for (long userId = 1; userId <= total; userId++) {
            if (RecallExperimentService.isControl(userId)) {
                control++;
            }
        }
        double share = (double) control / total;
        assertTrue(share > 0.07 && share < 0.13, "control share=" + share);
    }
}

package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** V621：积分待扣纯计算——追回不足记待扣、得积分先抵、冻结券抵偿封顶。 */
class PointsClawbackMathTest {

    @Test
    void clawback_insufficientAvailable_shortfallPending() {
        var plan = PointsClawbackMath.planClawback(100, 30);
        assertEquals(30, plan.actualDeduct());
        assertEquals(70, plan.shortfall());
    }

    @Test
    void clawback_zeroAvailable_allShortfall() {
        var plan = PointsClawbackMath.planClawback(100, 0);
        assertEquals(0, plan.actualDeduct());
        assertEquals(100, plan.shortfall());
    }

    @Test
    void earn_offsetsPendingFirst() {
        assertEquals(40, PointsClawbackMath.offsetOnEarn(70, 40));
        assertEquals(70, PointsClawbackMath.offsetOnEarn(70, 200));
        assertEquals(0, PointsClawbackMath.offsetOnEarn(0, 200));
    }

    @Test
    void freezeCredit_cappedAtShortfall_noDoublePenalty() {
        assertEquals(20, PointsClawbackMath.pendingAfterFreezeCredit(70, 50));
        assertEquals(0, PointsClawbackMath.pendingAfterFreezeCredit(70, 100));
        assertEquals(70, PointsClawbackMath.pendingAfterFreezeCredit(70, 0));
    }
}

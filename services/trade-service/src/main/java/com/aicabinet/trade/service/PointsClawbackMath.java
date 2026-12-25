package com.aicabinet.trade.service;

/**
 * V621：积分待扣纯计算（单测可钉，不依赖 DB）。
 *
 * <p>口径：available 永不为负。退款追回先扣 available，不足记 pending 待扣；
 * 后续得积分先抵 pending，剩余才进 available。恒等式 total=available+used+expired
 * 由调用方按「抵扣量归 used」维护（与退款扣回归 used 同口径）。
 */
final class PointsClawbackMath {

    private PointsClawbackMath() {}

    record ClawbackPlan(int actualDeduct, int shortfall) {}

    /** 追回计划：actual=min(应追回, available)，shortfall=应追回-actual（记待扣前先扣冻结券抵偿）。 */
    static ClawbackPlan planClawback(int clawback, int available) {
        int due = Math.max(0, clawback);
        int actual = Math.min(due, Math.max(0, available));
        return new ClawbackPlan(actual, due - actual);
    }

    /** 得积分抵扣量：min(pending, 本次获得)。 */
    static int offsetOnEarn(int pending, int earned) {
        return Math.min(Math.max(0, pending), Math.max(0, earned));
    }

    /** 冻结券抵偿后的新增待扣：shortfall - min(shortfall, 冻结券积分成本合计)。 */
    static int pendingAfterFreezeCredit(int shortfall, int freezeCreditPoints) {
        return Math.max(0, shortfall) - Math.min(Math.max(0, shortfall), Math.max(0, freezeCreditPoints));
    }
}

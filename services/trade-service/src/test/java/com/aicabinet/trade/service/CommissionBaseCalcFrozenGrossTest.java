package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-9（CB-057）：佣金基数改读**收款时冻结的毛额**，不再用会被回写的 {@code totalAmountCents}。
 *
 * <p>病灶：{@code total_amount_cents} 有三条就地回写路径（按行部分退摊薄、争议改单、结算改单），
 * 而旧口径 {@code total − refunded} 把退款**扣了两遍**——原 1000 退 700 的单，
 * total 已是 300、refunded 又记 700 ⇒ 净 GMV 算成 0（应为 300）。
 * 修前 1/2/3 号用例必红。
 */
class CommissionBaseCalcFrozenGrossTest {

    private CabinetOrder order(String status, int paidAmountCents, int totalAmountCents, int refundedCents) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-F9");
        order.setStatus(status);
        order.setPaidAmountCents(paidAmountCents);
        order.setTotalAmountCents(totalAmountCents);
        order.setRefundedCents(refundedCents);
        return order;
    }

    @Test
    void partialRefundDilutedTotal_usesFrozenGross() {
        // 原 1000，按行部分退 700：total 被摊薄成 300，refunded 记 700
        CabinetOrder order = order("PARTIAL_REFUNDED", 1000, 300, 700);

        assertEquals(1000, CommissionBaseCalc.grossCents(order), "毛额取冻结值，不是被摊薄的 total");
        assertEquals(300, CommissionBaseCalc.netGmv(List.of(order)),
                "退款只能扣一遍：修前用 total(300)−700 会算成 0");
    }

    @Test
    void disputeRepricedDown_usesFrozenGross() {
        // 争议改单降价 1000→800：改单回写 total，负差额又走 refundOrder 累加 refunded
        CabinetOrder order = order("PAID", 1000, 800, 200);

        assertEquals(800, CommissionBaseCalc.netGmv(List.of(order)),
                "改单降价后净额仍应收敛到实退后的 800，而非 total−refunded=600");
    }

    @Test
    void disputeRepricedUpThenRefunded_keepsAdjustedGross() {
        // 补扣涨价到 1300（CHARGE 1000 + ADJUST_CHARGE 300 已冻结），随后部分退 200
        CabinetOrder order = order("PARTIAL_REFUNDED", 1300, 1100, 200);

        assertEquals(1100, CommissionBaseCalc.netGmv(List.of(order)));
    }

    @Test
    void legacyOrderWithoutFrozenAmount_fallsBackToTotal() {
        // V384 之前、且流水里查不到收入行的历史单：冻结值 0 ⇒ 回落 total（Z 口径：0=没收过）
        CabinetOrder order = order("PAID", 0, 1000, 200);

        assertEquals(1000, CommissionBaseCalc.grossCents(order), "冻结值为 0 时回落 total，不能让历史单 GMV 归零");
        assertEquals(800, CommissionBaseCalc.netGmv(List.of(order)));
    }

    @Test
    void refundedOrder_isNotCounted() {
        CabinetOrder order = order("REFUNDED", 1000, 1000, 1000);

        assertEquals(0, CommissionBaseCalc.netGmv(List.of(order)), "全额退款单不进佣金基数（状态口径未变）");
    }

    // ── 变异测试补强（2026-12-23）：直接断言状态口径，不靠聚合数字间接证明 ──

    /**
     * {@code countable} 必须直接断言真假：只断言 netGmv 会假绿——REFUNDED 用例里
     * refunded==paid 使「漏排除」与「排除」都等于 0。这里特意用 refunded(900) < paid(1000)
     * 的全额退款单（退款带手续费/改单降价后再退），漏排除时净额 100 会进基数 → 超额发佣。
     */
    @Test
    void countable_onlyPaidCompletedAndPartialRefunded() {
        assertTrue(CommissionBaseCalc.countable(order("PAID", 1000, 1000, 0)));
        assertTrue(CommissionBaseCalc.countable(order("COMPLETED", 1000, 1000, 0)));
        assertTrue(CommissionBaseCalc.countable(order("PARTIAL_REFUNDED", 1000, 300, 700)));

        assertFalse(CommissionBaseCalc.countable(order("REFUNDED", 1000, 1000, 900)),
                "REFUNDED 必须排除，哪怕实退 < 实付");
        assertFalse(CommissionBaseCalc.countable(order("CREATED", 1000, 1000, 0)));
        assertFalse(CommissionBaseCalc.countable(order("CLOSED", 1000, 1000, 0)));
        assertFalse(CommissionBaseCalc.countable(order("FAILED", 1000, 1000, 0)));
        assertFalse(CommissionBaseCalc.countable(order(null, 1000, 1000, 0)), "状态为空不计");
        assertTrue(CommissionBaseCalc.countable(order("paid", 1000, 1000, 0)), "历史小写状态按大写归一化");
    }

    /** 全额退款单即使实退 < 实付（手续费/改单降价），对净 GMV 贡献也必须是 0。 */
    @Test
    void refundedOrder_refundedLessThanPaid_contributesZeroGmv() {
        CabinetOrder order = order("REFUNDED", 1000, 1000, 900);

        assertEquals(0, CommissionBaseCalc.netGmv(List.of(order)),
                "REFUNDED 不进佣金基数，哪怕 netCents=100 也不得计入");
    }

    /** 发佣单数（LineCommissionJob 固定佣金 × count / CommissionClawbackService 冲正）仅计 3 类可计状态。 */
    @Test
    void countableCount_countsOnlyCountableStatuses() {
        List<CabinetOrder> orders = List.of(
                order("PAID", 1000, 1000, 0),
                order("COMPLETED", 500, 500, 0),
                order("PARTIAL_REFUNDED", 1000, 300, 700),
                order("REFUNDED", 1000, 1000, 900),
                order("CREATED", 1000, 1000, 0),
                order("CLOSED", 1000, 1000, 0));

        assertEquals(3, CommissionBaseCalc.countableCount(orders),
                "只计 PAID/COMPLETED/PARTIAL_REFUNDED 三类，REFUNDED 即使净额>0 也不计单数");
    }
}

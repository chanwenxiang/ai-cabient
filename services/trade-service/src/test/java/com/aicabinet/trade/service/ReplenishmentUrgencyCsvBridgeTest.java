package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aicabinet.trade.service.support.ProfitBridge;
import com.aicabinet.trade.service.support.ReconciliationCsv;
import com.aicabinet.trade.service.support.ReplenishmentUrgency;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 第六轮路C：紧急度排序/覆盖建议/分配短缺 + 对账中文化 + 利润勾稽桥。 */
class ReplenishmentUrgencyCsvBridgeTest {

    private static final Instant NOW = Instant.parse("2026-12-24T08:00:00Z");

    @Test
    void urgencyOrder_soldOutCriticalOverdueHighNormalDone() {
        assertEquals(0, ReplenishmentUrgency.assessLine(0, 2, 1, null, null, "PENDING", NOW).rank());
        assertEquals("售空", ReplenishmentUrgency.assessLine(0, 2, 1, null, null, "PENDING", NOW).label());
        // 覆盖 1 天 < 2 天临界（即使未到低库存阈值）
        assertEquals(1, ReplenishmentUrgency.assessLine(3, 1, 3, null, null, "PENDING", NOW).rank());
        // 账面≤阈值临界
        assertEquals(1, ReplenishmentUrgency.assessLine(2, 2, 0, null, null, "PENDING", NOW).rank());
        Instant past = NOW.minusSeconds(3600);
        assertEquals(2, ReplenishmentUrgency.assessLine(10, 2, 1, past, "NORMAL", "PENDING", NOW).rank());
        assertEquals(3, ReplenishmentUrgency.assessLine(10, 2, 1, null, "HIGH", "PENDING", NOW).rank());
        assertEquals(4, ReplenishmentUrgency.assessLine(10, 2, 1, null, "NORMAL", "PENDING", NOW).rank());
        assertEquals(9, ReplenishmentUrgency.assessLine(0, 2, 1, past, "HIGH", "COMPLETED", NOW).rank());
        // 售空且逾期仍是售空档，标签带逾期
        var both = ReplenishmentUrgency.assessLine(0, 2, 1, past, "HIGH", "PENDING", NOW);
        assertEquals(0, both.rank());
        assertEquals("售空·已逾期", both.label());
        assertTrue(both.overdue());
    }

    @Test
    void taskUrgency_highIsSoldOutTier() {
        assertEquals(0, ReplenishmentUrgency.assessTask("HIGH", null, "PENDING", NOW).rank());
        assertEquals(2, ReplenishmentUrgency.assessTask("NORMAL", NOW.minusSeconds(1), "PENDING", NOW).rank());
        assertEquals(4, ReplenishmentUrgency.assessTask(null, null, "PENDING", NOW).rank());
    }

    @Test
    void coverageDays_noVelocityIsNull() {
        assertEquals(2.5, ReplenishmentUrgency.coverageDays(5, 2));
        assertEquals(0.0, ReplenishmentUrgency.coverageDays(0, 2));
        assertNull(ReplenishmentUrgency.coverageDays(5, 0));
    }

    @Test
    void suggestQty_slowMoverNotFilledToCapacity_fastMoverCapped() {
        // 日均 1、目标 7 天：目标库存 7，账面 2 在途 1 → 建议 4（容量缺口 18 不补满）
        assertEquals(4, ReplenishmentUrgency.suggestQtyByCoverage(2, 1, 1, 7, 18));
        // 日均 10：目标 70，账面 0 → 被容量缺口 12 钳制
        assertEquals(12, ReplenishmentUrgency.suggestQtyByCoverage(0, 0, 10, 7, 12));
        // 账面已超目标覆盖 → 0
        assertEquals(0, ReplenishmentUrgency.suggestQtyByCoverage(20, 0, 1, 7, 5));
        // 无动销回落容量缺口
        assertEquals(6, ReplenishmentUrgency.suggestQtyByCoverage(2, 0, 0, 7, 6));
    }

    @Test
    void allocateInOrder_urgentFirstShortfallOnLater() {
        var demands = List.of(
                new ReplenishmentUrgency.Demand("devA|sku1", "sku1", 8),
                new ReplenishmentUrgency.Demand("devB|sku1", "sku1", 8),
                new ReplenishmentUrgency.Demand("devB|sku2", "sku2", 3));
        var out = ReplenishmentUrgency.allocateInOrder(demands, Map.of("sku1", 10, "sku2", 0));
        assertEquals(8, out.get(0).allocatedQty());
        assertEquals(0, out.get(0).shortfallQty());
        assertEquals(2, out.get(1).allocatedQty());
        assertEquals(6, out.get(1).shortfallQty());
        assertEquals(3, out.get(2).shortfallQty());
    }

    @Test
    void csvYuanAndLabelsAndTruncation() {
        assertEquals("12.34", ReconciliationCsv.yuan(1234));
        assertEquals("-0.05", ReconciliationCsv.yuan(-5));
        assertEquals("0.00", ReconciliationCsv.yuan(0));
        assertEquals("1000.00", ReconciliationCsv.yuan(100000));
        assertEquals("已支付", ReconciliationCsv.orderStatusLabel("PAID"));
        assertEquals("部分退款", ReconciliationCsv.orderStatusLabel("PARTIAL_REFUNDED"));
        assertEquals("已结算", ReconciliationCsv.splitStatusLabel("SUCCESS"));
        assertEquals("仅记账（已入钱包）", ReconciliationCsv.splitStatusLabel("LEDGER_ONLY"));
        assertEquals("", ReconciliationCsv.truncationNote(100, 100, 5000));
        String note = ReconciliationCsv.truncationNote(8000, 5000, 5000);
        assertTrue(note.contains("已截断") && note.contains("8000") && note.contains("5000"));
    }

    @Test
    void profitBridge_monthlyDoesNotDoubleSubtractRefund() {
        // 销售额剩余行 10000（已净退款），成本 6000，流量费 300，券成本 200 → 利润 3500
        assertEquals(3500, ProfitBridge.monthlyProfitCents(10000, 6000, 300, 200));
        var lines = ProfitBridge.monthlyBillBridge(10000, 6000, 300, 200, 1500, false);
        long sum = lines.stream()
                .filter(l -> !l.label().startsWith("（展示）") && !l.label().equals("利润额"))
                .mapToLong(ProfitBridge.Line::cents).sum();
        assertEquals(3500, sum);
        // 经营毛利=净额−成本
        assertEquals(4000, ProfitBridge.marginCents(10000, 6000));
        assertEquals(4, ProfitBridge.pageDifferenceNotes().size());
    }
}

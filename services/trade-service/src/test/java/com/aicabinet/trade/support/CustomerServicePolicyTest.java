package com.aicabinet.trade.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 第六轮售后客服：优先级/SLA 分档、额度判定、排序、反馈分流纯逻辑。 */
class CustomerServicePolicyTest {

    @Test
    void priorityNormalizeAndSlaBands() {
        assertEquals("P0", CustomerServicePolicy.normalizePriority("URGENT"));
        assertEquals("P1", CustomerServicePolicy.normalizePriority("HIGH"));
        assertEquals("P2", CustomerServicePolicy.normalizePriority("NORMAL"));
        assertEquals("P3", CustomerServicePolicy.normalizePriority("LOW"));
        assertEquals("P2", CustomerServicePolicy.normalizePriority(null));
        assertEquals(4, CustomerServicePolicy.slaHours("P0"));
        assertEquals(24, CustomerServicePolicy.slaHours("P1"));
        assertEquals(48, CustomerServicePolicy.slaHours("P2"));
        assertEquals(72, CustomerServicePolicy.slaHours("P3"));
    }

    @Test
    void computePriorityByAmountAndType() {
        assertEquals("P0", CustomerServicePolicy.computePriority(50_000, "USER_APPEAL", null));
        assertEquals("P1", CustomerServicePolicy.computePriority(20_000, "USER_APPEAL", null));
        assertEquals("P2", CustomerServicePolicy.computePriority(5_000, "USER_APPEAL", null));
        assertEquals("P3", CustomerServicePolicy.computePriority(100, "USER_APPEAL", null));
        // 支付类升一级；识别空结果至少 P1
        assertEquals("P2", CustomerServicePolicy.computePriority(100, "PAYMENT", null));
        assertEquals("P1", CustomerServicePolicy.computePriority(100, "RECOGNITION", "EMPTY"));
    }

    @Test
    void escalateByWaitingOnlyUp() {
        Instant created = Instant.parse("2026-12-20T00:00:00Z");
        assertEquals("P3", CustomerServicePolicy.escalateByWaiting(
                "P3", created, created.plusSeconds(3600)));
        assertEquals("P1", CustomerServicePolicy.escalateByWaiting(
                "P3", created, created.plusSeconds(25 * 3600)));
        assertEquals("P0", CustomerServicePolicy.escalateByWaiting(
                "P2", created, created.plusSeconds(49 * 3600)));
        assertEquals("P0", CustomerServicePolicy.escalateByWaiting(
                "P0", created, created.plusSeconds(3600)));
    }

    @Test
    void adminListOrderOverdueThenPriorityThenCreatedAsc() {
        Instant t0 = Instant.parse("2026-12-24T00:00:00Z");
        record Row(String id, boolean overdue, String priority, Instant created) {
        }
        List<Row> rows = new ArrayList<>(List.of(
                new Row("p0-fresh", false, "P0", t0),
                new Row("p3-overdue", true, "P3", t0.plusSeconds(7200)),
                new Row("p1-old", false, "P1", t0.minusSeconds(3600)),
                new Row("p0-old", false, "P0", t0.minusSeconds(7200))));
        rows.sort((a, b) -> CustomerServicePolicy.compareForAdminList(
                a.overdue(), a.priority(), a.created(), b.overdue(), b.priority(), b.created()));
        assertEquals(List.of("p3-overdue", "p0-old", "p0-fresh", "p1-old"),
                rows.stream().map(Row::id).toList());
    }

    @Test
    void moneyApprovalThresholds() {
        // 单笔 >¥100
        assertTrue(CustomerServicePolicy.requiresApproval(10_001, 0, "MERCHANT", 10_000, 100_000));
        assertFalse(CustomerServicePolicy.requiresApproval(10_000, 0, "MERCHANT", 10_000, 100_000));
        // 单日累计 >¥1000（含本笔）
        assertTrue(CustomerServicePolicy.requiresApproval(1_000, 99_001, "MERCHANT", 10_000, 100_000));
        assertFalse(CustomerServicePolicy.requiresApproval(1_000, 99_000, "MERCHANT", 10_000, 100_000));
        // 责任方 PLATFORM ≤¥30 免审，>¥30 须审批；日累计仍约束小额平台单防拆
        assertFalse(CustomerServicePolicy.requiresApproval(3_000, 0, "PLATFORM", 10_000, 100_000));
        assertTrue(CustomerServicePolicy.requiresApproval(3_001, 0, "PLATFORM", 10_000, 100_000));
        assertTrue(CustomerServicePolicy.requiresApproval(3_000, 98_000, "PLATFORM", 10_000, 100_000));
        assertFalse(CustomerServicePolicy.requiresApproval(100, 0, "VENDOR", 10_000, 100_000));
        // 默认值与 V637 种子对齐
        assertEquals(10_000, CustomerServicePolicy.DEFAULT_SINGLE_LIMIT_CENTS);
        assertEquals(100_000, CustomerServicePolicy.DEFAULT_DAILY_LIMIT_CENTS);
        assertEquals(3_000, CustomerServicePolicy.DEFAULT_PLATFORM_EXEMPT_MAX_CENTS);
    }

    @Test
    void feedbackSlaAndTriage() {
        assertEquals(24, CustomerServicePolicy.feedbackSlaHours("COMPLAINT"));
        assertEquals(72, CustomerServicePolicy.feedbackSlaHours("SUGGESTION"));
        assertEquals("PAYMENT", CustomerServicePolicy.feedbackTriageCategory(
                "COMPLAINT", "多扣款了要求退款"));
        assertEquals("DEVICE", CustomerServicePolicy.feedbackTriageCategory(
                "BUG", "扫码打不开柜门"));
        assertEquals("OPS_DEVICE", CustomerServicePolicy.feedbackRouteTo("DEVICE"));
        assertEquals("CUSTOMER_SERVICE", CustomerServicePolicy.feedbackRouteTo("PAYMENT"));
    }

    @Test
    void rejectReasonAndRatingValidation() {
        assertFalse(CustomerServicePolicy.isValidRejectReason(null));
        assertFalse(CustomerServicePolicy.isValidRejectReason("驳回"));
        assertTrue(CustomerServicePolicy.isValidRejectReason("录像显示已取货"));
        assertTrue(CustomerServicePolicy.isValidRating(5));
        assertFalse(CustomerServicePolicy.isValidRating(0));
        assertFalse(CustomerServicePolicy.isValidRating(6));
        assertFalse(CustomerServicePolicy.isValidRating(null));
    }
}

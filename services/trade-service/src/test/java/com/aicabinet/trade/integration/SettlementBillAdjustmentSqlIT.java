package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.service.MerchantSettlementBillAdjustmentService;
import com.aicabinet.trade.service.SplitReversalReplayScheduler;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.*;

/** MA-487：真实 PostgreSQL 验证不可变触发器、幂等唯一键与审批后汇总。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class SettlementBillAdjustmentSqlIT {
    @Container @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test").withUsername("test").withPassword("test");
    @Container @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "24");
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(redis.getMappedPort(6379)));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MerchantSettlementBillAdjustmentService adjustmentService;
    @Autowired SplitReversalReplayScheduler splitReversalReplayScheduler;
    private String billNo;

    @BeforeEach
    void seedConfirmedBill() {
        billNo = "SB-IT-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO merchant_settlement_bill
                    (merchant_id, period_month, bill_no, status, gross_cents, platform_cents, merchant_cents)
                VALUES (?, '2026-09-01', ?, 'CONFIRMED', 1000, 100, 900)
                """, billNo, billNo);
    }

    private long insertAdjustment(String status) {
        return jdbc.queryForObject("""
                INSERT INTO merchant_settlement_bill_adjustment
                    (bill_no, merchant_id, period_month, adjustment_no, idempotency_key,
                     source_type, source_id, gross_delta_cents, platform_delta_cents,
                     merchant_delta_cents, reason, status, reviewed_by, reviewed_at)
                VALUES (?, ?, '2026-09-01', ?, ?, 'REFUND', 'O-IT', -1000, -100, -900,
                        '跨月退款冲正', ?, 1, CASE WHEN ? = 'APPROVED' THEN now() ELSE NULL END)
                RETURNING adjustment_id
                """, new Object[] {billNo, billNo, billNo + "-A", billNo, status, status}, Long.class);
    }

    @Test
    @DisplayName("调整业务字段与删除均被数据库拒绝，审批终态可写一次")
    void businessFieldsAndDeleteAreImmutable() {
        long id = insertAdjustment("PENDING");
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE merchant_settlement_bill_adjustment SET reason='篡改' WHERE adjustment_id=?", id));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "DELETE FROM merchant_settlement_bill_adjustment WHERE adjustment_id=?", id));
        jdbc.update("""
                UPDATE merchant_settlement_bill_adjustment
                SET status='APPROVED', reviewed_by=1, reviewed_at=now() WHERE adjustment_id=?
                """, id);
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE merchant_settlement_bill_adjustment SET status='REJECTED' WHERE adjustment_id=?", id));
        assertEquals("APPROVED", jdbc.queryForObject(
                "SELECT status FROM merchant_settlement_bill_adjustment WHERE adjustment_id=?", String.class, id));
    }

    @Test
    @DisplayName("同商户同幂等键唯一；仅 APPROVED 调整进入原月结汇总")
    void idempotencyIsUniqueAndOnlyApprovedChangesNet() {
        long pendingId = insertAdjustment("PENDING");
        assertThrows(DataAccessException.class, () -> insertAdjustment("PENDING"));
        long netBefore = jdbc.queryForObject("""
                SELECT b.merchant_cents + COALESCE(sum(a.merchant_delta_cents), 0)
                FROM merchant_settlement_bill b
                LEFT JOIN merchant_settlement_bill_adjustment a
                  ON a.bill_no=b.bill_no AND a.status='APPROVED'
                WHERE b.bill_no=? GROUP BY b.merchant_cents
                """, Long.class, billNo);
        assertEquals(900L, netBefore);
        jdbc.update("UPDATE merchant_settlement_bill_adjustment SET status='APPROVED', reviewed_by=1, reviewed_at=now() WHERE adjustment_id=?", pendingId);
        long netAfter = jdbc.queryForObject("""
                SELECT b.merchant_cents + COALESCE(sum(a.merchant_delta_cents), 0)
                FROM merchant_settlement_bill b
                JOIN merchant_settlement_bill_adjustment a ON a.bill_no=b.bill_no AND a.status='APPROVED'
                WHERE b.bill_no=? GROUP BY b.merchant_cents
                """, Long.class, billNo);
        assertEquals(0L, netAfter);
        assertEquals(900L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, billNo));
    }

    @Test
    @DisplayName("三审 P1 真库钉：同订单净额回到历史值时按 source_id=orderId 递增 seq，不撞唯一键；金额未变跳过")
    void recordOrderChange_returnsToHistoricalGross_doesNotCollideInRealDb() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String merchantId = "M-SBA-" + suffix;
        String deviceId = "DEV-SBA-" + suffix;
        String sessionId = "SES-SBA-" + suffix;
        String orderId = "ORD-SBA-" + suffix;
        String splitId = "SPL-SBA-" + suffix;
        String realBillNo = "SB202609-" + merchantId;

        jdbc.update("INSERT INTO merchant (merchant_id, merchant_name, remark) VALUES (?, ?, 'SqlIT')",
                merchantId, "调整单真库商户-" + suffix);
        jdbc.update("INSERT INTO device_info (device_id, device_type, online_status) VALUES (?, 'AI_CABINET_V1', 'OFFLINE')",
                deviceId);
        jdbc.update("INSERT INTO user_info (user_id, phone_number) VALUES (772001, '77200000001') ON CONFLICT (user_id) DO NOTHING");
        jdbc.update("INSERT INTO shopping_session (session_id, user_id, device_id, state, open_time, close_time) "
                + "VALUES (?, 772001, ?, 'SETTLED', now(), now())", sessionId, deviceId);
        jdbc.update("INSERT INTO cabinet_order (order_id, session_id, user_id, device_id, total_amount_cents, status, pay_channel, created_at) "
                + "VALUES (?, ?, 772001, ?, 1000, 'PAID', 'BALANCE', '2026-09-15T04:00:00Z'::timestamptz)",
                orderId, sessionId, deviceId);
        jdbc.update("""
                INSERT INTO merchant_settlement_bill
                    (merchant_id, period_month, bill_no, status, gross_cents, platform_cents, merchant_cents)
                VALUES (?, '2026-09-01', ?, 'CONFIRMED', 1000, 100, 900)
                """, merchantId, realBillNo);

        OrderRevenueSplit split = new OrderRevenueSplit();
        split.setSplitId(splitId);
        split.setMerchantId(merchantId);
        split.setOrderId(orderId);
        split.setGrossCents(1000);
        split.setPlatformCents(100);
        split.setMerchantCents(900);

        // ① 1000 -> 800（seq=0）
        var first = adjustmentService.recordOrderChange(orderId, split, 800, 80, 720, false);
        assertNotNull(first);
        assertEquals(splitId + ":g800:0", first.idempotencyKey());
        split.setGrossCents(800);
        split.setPlatformCents(80);
        split.setMerchantCents(720);

        // ② 800 -> 1000（争议调增，seq=1）
        var second = adjustmentService.recordOrderChange(orderId, split, 1000, 100, 900, false);
        assertNotNull(second);
        assertEquals(splitId + ":g1000:1", second.idempotencyKey());
        split.setGrossCents(1000);
        split.setPlatformCents(100);
        split.setMerchantCents(900);

        // ③ 1000 -> 800（回到历史毛额 800；若按 splitId 查 source_id 会误得 seq=0 撞唯一键）
        var third = adjustmentService.recordOrderChange(orderId, split, 800, 80, 720, false);
        assertNotNull(third);
        assertEquals(splitId + ":g800:2", third.idempotencyKey());
        split.setGrossCents(800);
        split.setPlatformCents(80);
        split.setMerchantCents(720);

        // ④ 金额未变（重试场景）直接跳过返回 null
        assertNull(adjustmentService.recordOrderChange(orderId, split, 800, 80, 720, false));
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM merchant_settlement_bill_adjustment WHERE bill_no = ? AND source_id = ?",
                Integer.class, realBillNo, orderId);
        assertEquals(3, count);
    }

    @Test
    @DisplayName("二审 P0 真库钉：分账欠账重放扣款并置 0L 满足 V537 NOT NULL，且二轮跳过不重复扣款")
    void splitReversalReplay_clearsPendingToZeroWithoutViolatingNotNull() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String merchantId = "M-RPL-" + suffix;
        String deviceId = "DEV-RPL-" + suffix;
        String sessionId = "SES-RPL-" + suffix;
        String orderId = "ORD-RPL-" + suffix;
        String splitId = "SPL-RPL-" + suffix;

        jdbc.update("INSERT INTO merchant (merchant_id, merchant_name, remark) VALUES (?, ?, 'SqlIT')",
                merchantId, "欠账重放真库商户-" + suffix);
        jdbc.update("INSERT INTO device_info (device_id, device_type, online_status) VALUES (?, 'AI_CABINET_V1', 'OFFLINE')",
                deviceId);
        jdbc.update("INSERT INTO user_info (user_id, phone_number) VALUES (772002, '77200000002') ON CONFLICT (user_id) DO NOTHING");
        jdbc.update("INSERT INTO shopping_session (session_id, user_id, device_id, state, open_time, close_time) "
                + "VALUES (?, 772002, ?, 'SETTLED', now(), now())", sessionId, deviceId);
        jdbc.update("INSERT INTO cabinet_order (order_id, session_id, user_id, device_id, total_amount_cents, status, pay_channel) "
                + "VALUES (?, ?, 772002, ?, 1000, 'PAID', 'BALANCE')", orderId, sessionId, deviceId);
        jdbc.update("INSERT INTO wallet_account (domain, owner_id, balance_cents, frozen_cents) VALUES ('MERCHANT', ?, 1000, 0)",
                merchantId);
        jdbc.update("""
                INSERT INTO order_revenue_split
                    (split_id, order_id, merchant_id, device_id, gross_cents, platform_cents, merchant_cents,
                     status, wallet_reversal_pending_cents, failure_reason)
                VALUES (?, ?, ?, ?, 1000, 100, 650, 'LEDGER_ONLY', 250, '冲正撞冻结待重放')
                """, splitId, orderId, merchantId, deviceId);

        // 首轮：真实扣款 + 清零 0L（若误写 set(null) 会在真实 PG 炸 NOT NULL 约束）
        assertEquals("REPLAYED", splitReversalReplayScheduler.replayOne(splitId, "20261202120000"));
        assertEquals(750L, jdbc.queryForObject(
                "SELECT balance_cents FROM wallet_account WHERE domain = 'MERCHANT' AND owner_id = ?",
                Long.class, merchantId));
        assertEquals(0L, jdbc.queryForObject(
                "SELECT wallet_reversal_pending_cents FROM order_revenue_split WHERE split_id = ?",
                Long.class, splitId));
        assertNull(jdbc.queryForObject(
                "SELECT failure_reason FROM order_revenue_split WHERE split_id = ?",
                String.class, splitId));

        // 二轮（换新 roundStamp）：欠账已清零 ⇒ SKIP，绝不二次扣款
        assertEquals("SKIP", splitReversalReplayScheduler.replayOne(splitId, "20261202123000"));
        assertEquals(750L, jdbc.queryForObject(
                "SELECT balance_cents FROM wallet_account WHERE domain = 'MERCHANT' AND owner_id = ?",
                Long.class, merchantId));
    }
}

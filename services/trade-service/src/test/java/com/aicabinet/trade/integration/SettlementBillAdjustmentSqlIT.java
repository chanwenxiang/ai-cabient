package com.aicabinet.trade.integration;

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
}

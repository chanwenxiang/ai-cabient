package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 欠款单超时关单持久化轮转（V574）真库回归。
 *
 * <p>背景（2026-12-15 技术债）：扫集原先靠进程内 {@code AtomicReference} 游标按 order_id
 * 轮转，重启后回到队首；现改为落库 {@code cancel_attempt_at}，扫集按
 * {@code COALESCE(cancel_attempt_at, created_at)} 升序取批，取批后批量写尝试时刻把本批推到队尾。
 * 这些排序/更新语义在单测里是 mock mapper，从未被 PostgreSQL 执行过 ⇒ 本 IT 用真 PG 钉住：
 * 未尝试按 created_at 最旧优先、打标后该行排到队尾、打标不刷新 updated_at。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class CancelRotationSqlIT {

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(redis.getMappedPort(6379)));
    }

    @Autowired
    private CabinetOrderMapper orderRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final String DEVICE_ID = "IT-CAN-DEV";
    private static final Long USER_ID = 990002L;

    @BeforeEach
    void seedParents() {
        jdbcTemplate.update("INSERT INTO device_info (device_id) VALUES (?) ON CONFLICT DO NOTHING", DEVICE_ID);
        jdbcTemplate.update("INSERT INTO user_info (user_id, phone_number) VALUES (?, ?) ON CONFLICT DO NOTHING",
                USER_ID, "13800000002");
        jdbcTemplate.update("DELETE FROM cabinet_order WHERE order_id LIKE 'IT-CAN-%'");
        jdbcTemplate.update("DELETE FROM shopping_session WHERE session_id LIKE 'IT-CAN-SES-%'");
    }

    private void insertCabinetOrder(String orderId, Instant createdAt) {
        String sessionId = "IT-CAN-SES-" + orderId;
        jdbcTemplate.update(
                "INSERT INTO shopping_session (session_id, user_id, device_id, state) VALUES (?, ?, ?, ?)"
                        + " ON CONFLICT DO NOTHING",
                sessionId, USER_ID, DEVICE_ID, "COMPLETED");
        jdbcTemplate.update(
                "INSERT INTO cabinet_order (order_id, session_id, user_id, device_id, total_amount_cents,"
                        + " status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                orderId, sessionId, USER_ID, DEVICE_ID, 0, "PENDING", Timestamp.from(createdAt));
    }

    private List<String> orderedCabinetIds(List<CabinetOrder> rows) {
        return rows.stream().map(CabinetOrder::getOrderId).toList();
    }

    @Test
    void cabinetOrder_rotatesByCoalescedAttemptAt_andKeepsUpdatedAt() {
        Instant now = Instant.now();
        Instant cutoff = now.minus(48, ChronoUnit.HOURS);
        insertCabinetOrder("IT-CAN-1", now.minus(72, ChronoUnit.HOURS));
        insertCabinetOrder("IT-CAN-2", now.minus(60, ChronoUnit.HOURS));

        assertEquals(List.of("IT-CAN-1", "IT-CAN-2"),
                orderedCabinetIds(orderRepository.findExpiredPendingForCancel(cutoff, 500)),
                "未尝试的行按 created_at 最旧优先");

        Timestamp updatedBefore = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM cabinet_order WHERE order_id = ?", Timestamp.class, "IT-CAN-1");
        assertEquals(1, orderRepository.markCancelAttemptBatch(
                List.of("IT-CAN-1"), now.plus(1, ChronoUnit.MINUTES)));
        Timestamp updatedAfter = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM cabinet_order WHERE order_id = ?", Timestamp.class, "IT-CAN-1");
        assertEquals(updatedBefore, updatedAfter, "打尝试时刻不得刷新 updated_at");

        assertEquals(List.of("IT-CAN-2", "IT-CAN-1"),
                orderedCabinetIds(orderRepository.findExpiredPendingForCancel(cutoff, 500)),
                "已尝试的行按 COALESCE(attempt_at, created_at) 排到队尾（持久化轮转）");
    }
}

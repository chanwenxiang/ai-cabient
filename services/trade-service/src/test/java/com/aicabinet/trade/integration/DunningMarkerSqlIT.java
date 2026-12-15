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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 催缴标记列（V572）真库回归：钉住「是否处理过」的 SQL 语义。
 *
 * <p>背景（2026-12-15 第六轮复核后的落地方案）：催缴两档原先靠进程内游标去重，重启即整带回放、
 * 多实例各扫一遍，且推进时机一旦放在取数阶段就会把「进了切片但动作失败」的单永久漏掉。
 * 现在改成落库标记：查询带 {@code dun_sms_at / call_todo_at IS NULL}，动作成功才 CAS 打标。
 * 这两条语义单测里是 mock 掉的 mapper，**从未被任何数据库执行过** ⇒ 本 IT 用真 PG 钉住：
 * 标记后不再被扫到、重复打标返回 0（多实例幂等）、两档互不干扰、窗口是左闭右开且只认 PENDING。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class DunningMarkerSqlIT {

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

    private static final String DEVICE_ID = "IT-DUN-DEV";
    private static final Long USER_ID = 990001L;

    private Instant from;
    private Instant to;

    @BeforeEach
    void seedParents() {
        from = Instant.now().minus(13, ChronoUnit.HOURS);
        to = Instant.now().minus(12, ChronoUnit.HOURS);
        jdbcTemplate.update("INSERT INTO device_info (device_id) VALUES (?) ON CONFLICT DO NOTHING", DEVICE_ID);
        jdbcTemplate.update("INSERT INTO user_info (user_id, phone_number) VALUES (?, ?) ON CONFLICT DO NOTHING",
                USER_ID, "13800000000");
        jdbcTemplate.update("DELETE FROM cabinet_order WHERE order_id LIKE 'IT-DUN-%'");
    }

    private void insertOrder(String orderId, Instant createdAt, String status) {
        // cabinet_order 有 uk_cabinet_order_session（一会话一单）⇒ 每张单各配一个会话
        String sessionId = "IT-DUN-SES-" + orderId;
        jdbcTemplate.update(
                "INSERT INTO shopping_session (session_id, user_id, device_id, state) VALUES (?, ?, ?, ?)"
                        + " ON CONFLICT DO NOTHING",
                sessionId, USER_ID, DEVICE_ID, "COMPLETED");
        jdbcTemplate.update(
                "INSERT INTO cabinet_order (order_id, session_id, user_id, device_id, total_amount_cents,"
                        + " status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                orderId, sessionId, USER_ID, DEVICE_ID, 5000, status, Timestamp.from(createdAt));
    }

    private List<String> ids(List<CabinetOrder> rows) {
        return rows.stream().map(CabinetOrder::getOrderId).sorted().toList();
    }

    @Test
    void markedOrderDropsOutOfSmsBand_andSecondMarkIsNoOp() {
        insertOrder("IT-DUN-1", Instant.now().minus(12, ChronoUnit.HOURS).minus(30, ChronoUnit.MINUTES), "PENDING");
        insertOrder("IT-DUN-2", Instant.now().minus(12, ChronoUnit.HOURS).minus(20, ChronoUnit.MINUTES), "PENDING");

        assertEquals(List.of("IT-DUN-1", "IT-DUN-2"),
                ids(orderRepository.findPendingForSmsDunning(from, to, null, 200)));

        assertEquals(1, orderRepository.markSmsDunned("IT-DUN-1", Instant.now()));
        // 多实例并发：第二个实例再打标返回 0，不得覆盖
        assertEquals(0, orderRepository.markSmsDunned("IT-DUN-1", Instant.now()));

        assertEquals(List.of("IT-DUN-2"),
                ids(orderRepository.findPendingForSmsDunning(from, to, null, 200)),
                "已打标的单必须被 IS NULL 过滤掉，否则每轮都会重复处理");
        // 两档互不干扰：短信标记不影响电话待办档
        assertEquals(List.of("IT-DUN-1", "IT-DUN-2"),
                ids(orderRepository.findPendingForCallTodo(from, to, null, 200)));
    }

    @Test
    void callTodoMarkDropsOutOfCallBand_only() {
        insertOrder("IT-DUN-3", Instant.now().minus(12, ChronoUnit.HOURS).minus(30, ChronoUnit.MINUTES), "PENDING");

        assertEquals(1, orderRepository.markCallTodoCreated("IT-DUN-3", Instant.now()));
        assertEquals(List.of(), ids(orderRepository.findPendingForCallTodo(from, to, null, 200)));
        assertEquals(List.of("IT-DUN-3"),
                ids(orderRepository.findPendingForSmsDunning(from, to, null, 200)),
                "电话待办标记不能把短信档的单一起过滤掉");
    }

    @Test
    void bandIsHalfOpen_andOnlyPendingIsScanned() {
        insertOrder("IT-DUN-AT-FROM", from, "PENDING");
        insertOrder("IT-DUN-AT-TO", to, "PENDING");
        insertOrder("IT-DUN-PAID", Instant.now().minus(12, ChronoUnit.HOURS).minus(30, ChronoUnit.MINUTES), "PAID");

        List<String> rows = ids(orderRepository.findPendingForSmsDunning(from, to, null, 200));
        assertTrue(rows.contains("IT-DUN-AT-FROM"), "窗口左闭：created_at == from 必须扫到");
        assertTrue(!rows.contains("IT-DUN-AT-TO"), "窗口右开：created_at == to 不得扫到");
        assertTrue(!rows.contains("IT-DUN-PAID"), "只扫 PENDING");
    }
}

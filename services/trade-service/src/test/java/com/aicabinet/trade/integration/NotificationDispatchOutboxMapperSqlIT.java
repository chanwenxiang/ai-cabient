package com.aicabinet.trade.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.aicabinet.trade.mapper.NotificationDispatchOutboxMapper;
import java.time.Instant;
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

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class NotificationDispatchOutboxMapperSqlIT {

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(redis.getMappedPort(6379)));
        registry.add("aicabinet.device-service.url", () -> "http://127.0.0.1:1");
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private NotificationDispatchOutboxMapper mapper;

    @Test
    void dltRequeueDuringSend_preventsLateMarkSentFromOverwritingFailure() {
        String key = "outbox-race-" + System.nanoTime();
        Long id = jdbc.queryForObject("""
                INSERT INTO notification_dispatch_outbox
                    (idempotency_key, payload_json, status, retry_count, next_retry_at)
                VALUES (?, '{}', 'FAILED', 3, NOW())
                RETURNING id
                """, Long.class, key);

        assertEquals(1, mapper.requeueFromDlt(id, Instant.now().plusSeconds(30), "DLT", 10));
        assertEquals(0, mapper.markSent(id, "FAILED", 3));
        assertEquals("FAILED", jdbc.queryForObject(
                "SELECT status FROM notification_dispatch_outbox WHERE id = ?", String.class, id));
        assertEquals(4, jdbc.queryForObject(
                "SELECT retry_count FROM notification_dispatch_outbox WHERE id = ?", Integer.class, id));

        jdbc.update("DELETE FROM notification_dispatch_outbox WHERE id = ?", id);
    }
}

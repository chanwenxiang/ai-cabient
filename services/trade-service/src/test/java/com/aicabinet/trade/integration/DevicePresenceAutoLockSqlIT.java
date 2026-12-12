package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-12（MA-534/MA-535 同源收口）：离线停售与离线补报的<b>候选 SQL</b> 必须与
 * {@code DevicePresenceService} 的 Java 判据逐字同源。
 *
 * <p>原缺陷：Java 侧已放宽为「心跳与 WS 离线证据皆空才跳过」，但
 * {@code DeviceInfoMapper} 的候选查询仍要求 {@code last_heartbeat_at IS NOT NULL}
 * ⇒ 走 WS 通道、无 MQTT 心跳的将邑柜永远进不了候选集（生产 EG858564255060 离线 2 天
 * 仍 {@code sales_locked=false}，device-presence 每分钟「自动锁机 0 台 / 补报离线 0 台」）。
 * 单测把 mapper mock 掉了，抓不到这类「SQL 谓词与 Java 判据不同源」，只有真库能证。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class DevicePresenceAutoLockSqlIT {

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
    private JdbcTemplate jdbc;

    @Autowired
    private DeviceInfoMapper deviceMapper;

    @BeforeEach
    void resetRows() {
        jdbc.update("DELETE FROM device_info WHERE device_id LIKE ?", "IT-PRES-%");
    }

    @Test
    @DisplayName("自动停售候选：WS-only 将邑柜（无心跳、有 last_offline_at）必须入选；幽灵柜/刚离线/已锁柜不得入选")
    void autoLockCandidates_includeWsOnlyOfflineDevice_excludeGhostRecentLocked() {
        Instant now = Instant.now();
        Instant cutoff = now.minus(10, ChronoUnit.MINUTES);
        // 将邑柜：WS 通道，无 MQTT 心跳；ws-offline 清了 online_since 但写了 last_offline_at
        insert("IT-PRES-WS", null, now.minus(2, ChronoUnit.HOURS), now.minus(2, ChronoUnit.HOURS), false);
        // 普通心跳柜
        insert("IT-PRES-HB", now.minus(2, ChronoUnit.HOURS), null, now.minus(2, ChronoUnit.HOURS), false);
        // 从未在线的幽灵柜（V263/BUG-004 初衷：不得误锁）
        insert("IT-PRES-GHOST", null, null, now.minus(2, ChronoUnit.HOURS), false);
        // 刚离线、未超阈值
        insert("IT-PRES-RECENT", null, now.minus(1, ChronoUnit.MINUTES), now.minus(1, ChronoUnit.MINUTES), false);
        // 已锁柜不重复锁
        insert("IT-PRES-LOCKED", null, now.minus(2, ChronoUnit.HOURS), now.minus(2, ChronoUnit.HOURS), true);

        List<DeviceInfo> candidates = deviceMapper
                .findByOnlineStatusAndUpdatedAtBeforeAndSalesLockedFalse("OFFLINE", cutoff);
        Set<String> ids = candidates.stream().map(DeviceInfo::getDeviceId).collect(Collectors.toSet());

        assertTrue(ids.contains("IT-PRES-WS"),
                "WS-only 将邑柜必须进候选——修前 last_heartbeat_at IS NOT NULL 把它挡在外面");
        assertTrue(ids.contains("IT-PRES-HB"), "心跳柜照旧入选");
        assertFalse(ids.contains("IT-PRES-GHOST"), "从未在线的幽灵柜不得被锁");
        assertFalse(ids.contains("IT-PRES-RECENT"), "未超阈值的柜不得被锁");
        assertFalse(ids.contains("IT-PRES-LOCKED"), "已锁柜不重复锁");
    }

    @Test
    @DisplayName("持续离线补报候选：WS-only 柜必须入选（MA-535），幽灵柜不得入选")
    void persistentOfflineCandidates_includeWsOnlyDevice_excludeGhost() {
        Instant now = Instant.now();
        Instant cutoff = now.minus(2, ChronoUnit.MINUTES);
        insert("IT-PRES-WS2", null, now.minus(2, ChronoUnit.HOURS), now.minus(2, ChronoUnit.HOURS), false);
        insert("IT-PRES-GHOST2", null, null, now.minus(2, ChronoUnit.HOURS), false);

        List<DeviceInfo> candidates = deviceMapper.findOfflineUpdatedBefore(cutoff);
        Set<String> ids = candidates.stream().map(DeviceInfo::getDeviceId).collect(Collectors.toSet());

        assertTrue(ids.contains("IT-PRES-WS2"),
                "WS-only 柜必须进补报候选——修前只认 online_since/心跳，运维侧永远看不到离线告警");
        assertFalse(ids.contains("IT-PRES-GHOST2"), "从未在线的幽灵柜不得补报");
    }

    private void insert(String deviceId, Instant lastHeartbeatAt, Instant lastOfflineAt,
                        Instant updatedAt, boolean salesLocked) {
        jdbc.update("INSERT INTO device_info (device_id, online_status, last_heartbeat_at, last_offline_at, "
                        + "updated_at, sales_locked) VALUES (?, 'OFFLINE', ?, ?, ?, ?)",
                deviceId,
                lastHeartbeatAt == null ? null : Timestamp.from(lastHeartbeatAt),
                lastOfflineAt == null ? null : Timestamp.from(lastOfflineAt),
                Timestamp.from(updatedAt),
                salesLocked);
    }
}

package com.aicabinet.trade.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V642 存量回填：快照卡死 FROZEN、但 hold 已终态（钱已终结）的会话对齐终态；
 * hold 仍 FROZEN / 无 hold / 串户 / 快照非 FROZEN 的行一律不动，且零资金移动。
 */
@Testcontainers(disabledWithoutDocker = true)
class PreauthStaleFrozenBackfillMigrationSqlIT {

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Test
    void staleFrozenSnapshot_alignsToHoldTerminalOnly() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE shopping_session (
                        session_id VARCHAR(64) PRIMARY KEY,
                        user_id BIGINT,
                        state VARCHAR(32) NOT NULL,
                        preauth_cents INT NOT NULL DEFAULT 0,
                        preauth_status VARCHAR(16) NOT NULL DEFAULT 'NONE',
                        updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                    )
                    """);
            statement.execute("""
                    CREATE TABLE consumer_preauth_hold (
                        session_id VARCHAR(64) PRIMARY KEY,
                        user_id BIGINT NOT NULL,
                        hold_cents INT NOT NULL CHECK (hold_cents >= 0),
                        status VARCHAR(16) NOT NULL,
                        created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                        updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                    )
                    """);
            statement.execute("""
                    CREATE TABLE user_account (
                        user_id BIGINT PRIMARY KEY,
                        balance_cents INT NOT NULL DEFAULT 0,
                        frozen_cents INT NOT NULL DEFAULT 0
                    )
                    """);
            statement.execute("""
                    INSERT INTO shopping_session
                        (session_id, user_id, state, preauth_cents, preauth_status) VALUES
                        ('captured-completed', 20, 'COMPLETED', 10, 'FROZEN'),
                        ('captured-disputed', 20, 'DISPUTED', 10, 'FROZEN'),
                        ('released-cancelled', 20, 'CANCELLED', 10, 'FROZEN'),
                        ('still-frozen', 20, 'COMPLETED', 10, 'FROZEN'),
                        ('no-hold', 20, 'COMPLETED', 10, 'FROZEN'),
                        ('cross-user', 20, 'COMPLETED', 10, 'FROZEN'),
                        ('already-terminal', 20, 'COMPLETED', 10, 'CAPTURED'),
                        ('none-snapshot', 20, 'COMPLETED', 0, 'NONE'),
                        ('lowercase', 20, 'COMPLETED', 10, 'frozen')
                    """);
            // released-cancelled 的 hold_cents=0：clearSessionPreauth 释放时清零，
            // 回填不得锚金额相等，否则漏掉这类卡死行。
            statement.execute("""
                    INSERT INTO consumer_preauth_hold (session_id, user_id, hold_cents, status) VALUES
                        ('captured-completed', 20, 10, 'CAPTURED'),
                        ('captured-disputed', 20, 10, 'CAPTURED'),
                        ('released-cancelled', 20, 0, 'RELEASED'),
                        ('still-frozen', 20, 10, 'FROZEN'),
                        ('cross-user', 99, 10, 'CAPTURED'),
                        ('already-terminal', 20, 10, 'RELEASED'),
                        ('none-snapshot', 20, 10, 'CAPTURED'),
                        ('lowercase', 20, 10, 'captured')
                    """);
            statement.execute(
                    "INSERT INTO user_account VALUES (20, 300, 10), (99, 300, 0)");

            String migration;
            try (var input = getClass().getResourceAsStream(
                    "/db/migration/V642__preauth_stale_frozen_snapshot_backfill.sql")) {
                migration = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
            statement.execute(migration);
            // 锚定旧值 FROZEN ⇒ 重放幂等，第二遍不得再翻任何行。
            statement.execute(migration);

            assertEquals("CAPTURED", preauthStatus(connection, "captured-completed"));
            assertEquals("CAPTURED", preauthStatus(connection, "captured-disputed"),
                    "锚 hold 终态而非 session.state，COMPLETED 后转 DISPUTED 同样对齐");
            assertEquals("RELEASED", preauthStatus(connection, "released-cancelled"));
            assertEquals("CAPTURED", preauthStatus(connection, "lowercase"));
            assertEquals("FROZEN", preauthStatus(connection, "still-frozen"),
                    "hold 仍 FROZEN = 钱真冻结，迁移不得翻状态掩盖");
            assertEquals("FROZEN", preauthStatus(connection, "no-hold"),
                    "无 hold 行无资金终局证据，不动");
            assertEquals("FROZEN", preauthStatus(connection, "cross-user"),
                    "hold 与会话 user_id 不一致不得对齐");
            assertEquals("CAPTURED", preauthStatus(connection, "already-terminal"),
                    "快照已终态不被 hold 的另一终态覆盖");
            assertEquals("NONE", preauthStatus(connection, "none-snapshot"));
            assertEquals(10, preauthCents(connection, "captured-completed"),
                    "preauth_cents 保留原冻结额作审计");
            assertEquals(10, frozenCents(connection, 20), "回填零资金移动：账户冻结不变");
            assertEquals(300, balanceCents(connection, 20), "回填零资金移动：账户余额不变");
        }
    }

    private static String preauthStatus(Connection connection, String sessionId) throws Exception {
        try (var statement = connection.prepareStatement(
                "SELECT preauth_status FROM shopping_session WHERE session_id = ?")) {
            statement.setString(1, sessionId);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getString(1);
            }
        }
    }

    private static int preauthCents(Connection connection, String sessionId) throws Exception {
        try (var statement = connection.prepareStatement(
                "SELECT preauth_cents FROM shopping_session WHERE session_id = ?")) {
            statement.setString(1, sessionId);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }

    private static int frozenCents(Connection connection, long userId) throws Exception {
        return accountCents(connection, userId, "frozen_cents");
    }

    private static int balanceCents(Connection connection, long userId) throws Exception {
        return accountCents(connection, userId, "balance_cents");
    }

    private static int accountCents(Connection connection, long userId, String column)
            throws Exception {
        try (var statement = connection.prepareStatement(
                "SELECT " + column + " FROM user_account WHERE user_id = ?")) {
            statement.setLong(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }
}

package com.aicabinet.trade.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V647（H-03/H-04）：warehouse_transfer_order.status 与 system_config_change_request.status
 * 此前 VARCHAR(16)，代码已在写的 PARTIALLY_RECEIVED（18 字符）/ BREAK_GLASS_PENDING（19 字符）
 * 写不进、事务回滚。在旧 schema 上执行真迁移文件，断言长状态可写、非法值仍被 CHECK 拒绝、
 * 列宽扩到 32 且重放幂等。
 */
@Testcontainers(disabledWithoutDocker = true)
class StatusColumnWidthMigrationSqlIT {

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Test
    void v647_longStatusesWritable_bogusStillRejected() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            // V193 旧形态：VARCHAR(16) + 四态 CHECK（无 PARTIALLY_RECEIVED）
            statement.execute("""
                    CREATE TABLE warehouse_transfer_order (
                        transfer_id BIGSERIAL PRIMARY KEY,
                        status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
                        CONSTRAINT chk_wh_transfer_status
                            CHECK (status IN ('DRAFT', 'SHIPPED', 'RECEIVED', 'CANCELLED'))
                    )
                    """);
            // V620+V639 旧形态：VARCHAR(16)，CHECK 已含 19 字符 BREAK_GLASS_PENDING
            statement.execute("""
                    CREATE TABLE system_config_change_request (
                        request_id BIGSERIAL PRIMARY KEY,
                        status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                        CONSTRAINT ck_sys_cfg_change_status CHECK (status IN (
                            'PENDING', 'APPROVED', 'REJECTED', 'EXPIRED',
                            'WITHDRAWN', 'BREAK_GLASS_PENDING'))
                    )
                    """);
            statement.execute(
                    "INSERT INTO warehouse_transfer_order (status) VALUES ('SHIPPED')");
            statement.execute(
                    "INSERT INTO system_config_change_request (status) VALUES ('PENDING')");

            String migration;
            try (var input = getClass().getResourceAsStream(
                    "/db/migration/V647__transfer_and_config_change_status_width.sql")) {
                migration = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
            statement.execute(migration);
            // DROP/ADD 同名约束 + 放宽列宽，重放必须幂等（部署重试不炸）
            statement.execute(migration);

            // H-03：部分收货状态可落库（此前超列宽 + 越 CHECK，收货事务回滚）
            statement.execute("UPDATE warehouse_transfer_order SET status = 'PARTIALLY_RECEIVED'");
            assertEquals("PARTIALLY_RECEIVED",
                    singleValue(connection, "SELECT status FROM warehouse_transfer_order"));
            // H-04：破窗待生效状态可落库（此前 CHECK 允许但列宽写不进）
            statement.execute(
                    "UPDATE system_config_change_request SET status = 'BREAK_GLASS_PENDING'");
            assertEquals("BREAK_GLASS_PENDING",
                    singleValue(connection, "SELECT status FROM system_config_change_request"));

            // 值域外状态仍被 CHECK 拒绝（NOT VALID 只跳过存量校验，新写入照常受约束）
            assertThrows(SQLException.class, () -> statement.execute(
                    "INSERT INTO warehouse_transfer_order (status) VALUES ('BOGUS')"));
            assertThrows(SQLException.class, () -> statement.execute(
                    "INSERT INTO system_config_change_request (status) VALUES ('BOGUS')"));

            // 列宽确已扩到 32，DDL DEFAULT 仍在值域内可默认插入
            assertEquals("32", columnWidth(connection, "warehouse_transfer_order"));
            assertEquals("32", columnWidth(connection, "system_config_change_request"));
            statement.execute("INSERT INTO warehouse_transfer_order DEFAULT VALUES");
            statement.execute("INSERT INTO system_config_change_request DEFAULT VALUES");
        }
    }

    private static String singleValue(Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static String columnWidth(Connection connection, String table) throws Exception {
        try (var statement = connection.prepareStatement("""
                SELECT character_maximum_length FROM information_schema.columns
                WHERE table_name = ? AND column_name = 'status'
                """)) {
            statement.setString(1, table);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getString(1);
            }
        }
    }
}

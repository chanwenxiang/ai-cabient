package com.aicabinet.trade.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * V648：inventory_adjustment 待审批唯一索引 NULL 盲区。V589 旧索引建在 (device_id, sku_id)
 * 上，V637 后仓库单 device_id=NULL 不被去重，同仓同 SKU 可落多张待审批单。在旧 schema
 * 上执行真迁移文件，断言表达式唯一索引 (COALESCE(device_id,''), COALESCE(warehouse_id,''),
 * sku_id) WHERE status='PENDING' 对设备单/仓库单同口径去重、终态单不阻塞、旧索引已删、
 * 重放幂等；存量已有重复时前置检查明确失败且不处置任何业务单，人工清理后可重跑成功。
 */
@Testcontainers(disabledWithoutDocker = true)
class InventoryAdjustmentPendingUniqueIndexMigrationSqlIT {

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Test
    void v648_warehouseAndDevicePendingDeduped_terminalRowsUnaffected() throws Exception {
        try (Connection connection = connect();
                Statement statement = connection.createStatement()) {
            createLegacySchema(statement);
            // 迁移前存量：仓库待审批、设备待审批、同仓同 SKU 已批准终态单、异仓/异 SKU 待审批
            insert(statement, "DOC-WH-PENDING", null, "WH-1", "SKU-1", "PENDING");
            insert(statement, "DOC-DEV-PENDING", "DEV-1", null, "SKU-1", "PENDING");
            insert(statement, "DOC-WH-APPROVED", null, "WH-1", "SKU-1", "APPROVED");
            insert(statement, "DOC-WH2-PENDING", null, "WH-2", "SKU-1", "PENDING");
            insert(statement, "DOC-WH-SKU2", null, "WH-1", "SKU-2", "PENDING");

            String migration = migrationSql();
            statement.execute(migration);
            // CREATE IF NOT EXISTS + DROP IF EXISTS + 前置检查，重放必须幂等（部署重试不炸）
            statement.execute(migration);

            // 核心盲区：同仓同 SKU 第二张待审批单被 DB 拒绝（此前 device_id=NULL 不去重）
            SQLException warehouseDup = assertThrows(SQLException.class, () ->
                    insert(statement, "DOC-WH-DUP", null, "WH-1", "SKU-1", "PENDING"));
            assertEquals("23505", warehouseDup.getSQLState());
            // 设备侧原语义不回退：同柜同 SKU 第二张待审批单仍被拒绝
            assertThrows(SQLException.class, () ->
                    insert(statement, "DOC-DEV-DUP", "DEV-1", null, "SKU-1", "PENDING"));

            // 终态单不占位：同仓同 SKU 再落已批准/已驳回行不受部分索引约束
            insert(statement, "DOC-WH-APPROVED-2", null, "WH-1", "SKU-1", "APPROVED");
            insert(statement, "DOC-WH-REJECTED", null, "WH-1", "SKU-1", "REJECTED");
            // 异 SKU / 异设备待审批照常落单
            insert(statement, "DOC-WH-SKU3", null, "WH-1", "SKU-3", "PENDING");
            insert(statement, "DOC-DEV2-PENDING", "DEV-2", null, "SKU-1", "PENDING");

            // 二轮：原待审批单审批完成释放占位后，同仓同 SKU 可再提交新待审批单
            statement.execute("UPDATE inventory_adjustment SET status = 'APPROVED'"
                    + " WHERE doc_no = 'DOC-WH-PENDING'");
            insert(statement, "DOC-WH-PENDING-2", null, "WH-1", "SKU-1", "PENDING");

            // 新索引在、旧冗余索引已删，且新索引确为 COALESCE 表达式 + PENDING 部分谓词
            assertEquals("0", singleValue(connection,
                    "SELECT count(*) FROM pg_indexes WHERE indexname"
                            + " = 'uk_inventory_adjustment_pending_sku'"));
            String indexDef = singleValue(connection,
                    "SELECT indexdef FROM pg_indexes WHERE indexname"
                            + " = 'uk_inventory_adjustment_pending_location_sku'")
                    .toLowerCase();
            assertTrue(indexDef.contains("coalesce(device_id"), indexDef);
            assertTrue(indexDef.contains("coalesce(warehouse_id"), indexDef);
            // pg_indexes 谓词渲染带 ::text 转换（如 (status)::text = 'pending'::text），只锚定值
            assertTrue(indexDef.contains("where") && indexDef.contains("'pending'"), indexDef);
        }
    }

    @Test
    void v648_existingDuplicatePending_failsClearlyAndKeepsBusinessDocs() throws Exception {
        try (Connection connection = connect();
                Statement statement = connection.createStatement()) {
            createLegacySchema(statement);
            // 盲区实证：迁移前同仓同 SKU 两张待审批单都能落库（旧索引对 NULL 不去重）
            insert(statement, "DOC-DUP-OLD", null, "WH-1", "SKU-1", "PENDING");
            insert(statement, "DOC-DUP-NEW", null, "WH-1", "SKU-1", "PENDING");

            SQLException failure = assertThrows(SQLException.class,
                    () -> statement.execute(migrationSql()));
            // 错误信息须可定位：点名迁移、重复单号，指导人工清理而非裸唯一键冲突
            assertTrue(failure.getMessage().contains("V648"), failure.getMessage());
            assertTrue(failure.getMessage().contains("DOC-DUP-OLD"), failure.getMessage());
            assertTrue(failure.getMessage().contains("DOC-DUP-NEW"), failure.getMessage());

            // fail-closed 且零处置：业务单一张不少、状态未改，新索引未建、旧索引原样保留
            assertEquals("2", singleValue(connection,
                    "SELECT count(*) FROM inventory_adjustment WHERE status = 'PENDING'"));
            assertEquals("0", singleValue(connection,
                    "SELECT count(*) FROM pg_indexes WHERE indexname"
                            + " = 'uk_inventory_adjustment_pending_location_sku'"));
            assertEquals("1", singleValue(connection,
                    "SELECT count(*) FROM pg_indexes WHERE indexname"
                            + " = 'uk_inventory_adjustment_pending_sku'"));

            // 人工清理路径：多余单撤回至终态（此处模拟人工处置）后重跑迁移成功并开始去重
            statement.execute("UPDATE inventory_adjustment SET status = 'REJECTED'"
                    + " WHERE doc_no = 'DOC-DUP-OLD'");
            statement.execute(migrationSql());
            assertThrows(SQLException.class, () ->
                    insert(statement, "DOC-DUP-AGAIN", null, "WH-1", "SKU-1", "PENDING"));
        }
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    /** V589 建表 + V637 放宽 device_id/新增 warehouse_id/位置约束后的旧形态（节选相关列）。 */
    private static void createLegacySchema(Statement statement) throws Exception {
        statement.execute("DROP TABLE IF EXISTS inventory_adjustment");
        statement.execute("""
                CREATE TABLE inventory_adjustment (
                    adjustment_id BIGSERIAL PRIMARY KEY,
                    doc_no VARCHAR(64) NOT NULL,
                    device_id VARCHAR(64),
                    warehouse_id VARCHAR(64),
                    sku_id VARCHAR(64) NOT NULL,
                    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                    CONSTRAINT ck_inventory_adjustment_location
                        CHECK ((device_id IS NOT NULL) <> (warehouse_id IS NOT NULL))
                )
                """);
        statement.execute("""
                CREATE UNIQUE INDEX uk_inventory_adjustment_pending_sku
                    ON inventory_adjustment (device_id, sku_id)
                    WHERE status = 'PENDING'
                """);
    }

    private static void insert(Statement statement, String docNo, String deviceId,
            String warehouseId, String skuId, String status) throws Exception {
        statement.execute("INSERT INTO inventory_adjustment"
                + " (doc_no, device_id, warehouse_id, sku_id, status) VALUES ('"
                + docNo + "', " + quoted(deviceId) + ", " + quoted(warehouseId)
                + ", '" + skuId + "', '" + status + "')");
    }

    private static String quoted(String value) {
        return value == null ? "NULL" : "'" + value + "'";
    }

    private static String migrationSql() throws Exception {
        try (var input = InventoryAdjustmentPendingUniqueIndexMigrationSqlIT.class
                .getResourceAsStream(
                        "/db/migration/V648__inventory_adjustment_pending_location_unique.sql")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String singleValue(Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }
}

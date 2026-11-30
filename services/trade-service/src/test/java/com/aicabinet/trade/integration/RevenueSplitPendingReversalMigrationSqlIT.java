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

@Testcontainers(disabledWithoutDocker = true)
class RevenueSplitPendingReversalMigrationSqlIT {

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Test
    void historicalDeferredReversals_areRebuiltFromWalletLedgerNotReasonText() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE order_revenue_split (
                        split_id VARCHAR(64) PRIMARY KEY,
                        merchant_id VARCHAR(64) NOT NULL,
                        status VARCHAR(32) NOT NULL,
                        merchant_cents BIGINT NOT NULL,
                        failure_reason TEXT
                    )
                    """);
            statement.execute("""
                    CREATE TABLE wallet_ledger (
                        domain VARCHAR(16) NOT NULL,
                        owner_id VARCHAR(64) NOT NULL,
                        entry_type VARCHAR(32) NOT NULL,
                        amount_cents BIGINT NOT NULL,
                        ref_type VARCHAR(32),
                        ref_id VARCHAR(64)
                    )
                    """);
            statement.execute("""
                    INSERT INTO order_revenue_split VALUES
                        ('partial-deferred', 'M-1', 'LEDGER_ONLY', 500, '待冲回=1000分'),
                        ('full-deferred', 'M-1', 'VOIDED', 1000, '待冲回=1000分'),
                        ('full-applied', 'M-1', 'VOIDED', 1000, '待冲回=1000分'),
                        ('partial-applied-after-defer', 'M-1', 'LEDGER_ONLY', 200, '待冲回=1000分')
                    """);
            statement.execute("""
                    INSERT INTO wallet_ledger VALUES
                        ('MERCHANT', 'M-1', 'SPLIT_CREDIT', 1000, 'SPLIT', 'partial-deferred'),
                        ('MERCHANT', 'M-1', 'SPLIT_CREDIT', 1000, 'SPLIT', 'full-deferred'),
                        ('MERCHANT', 'M-1', 'SPLIT_CREDIT', 1000, 'SPLIT', 'full-applied'),
                        ('MERCHANT', 'M-1', 'SPLIT_REVERSE', -1000, 'SPLIT', 'full-applied'),
                        ('MERCHANT', 'M-1', 'SPLIT_CREDIT', 1000, 'SPLIT', 'partial-applied-after-defer'),
                        ('MERCHANT', 'M-1', 'SPLIT_PARTIAL_REVERSE', -300, 'SPLIT_PARTIAL_REV',
                            'partial-applied-after-defer:g200')
                    """);

            String migration;
            try (var input = getClass().getResourceAsStream(
                    "/db/migration/V537__order_split_pending_wallet_reversal.sql")) {
                migration = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
            statement.execute(migration);

            assertEquals(500, pendingCents(connection, "partial-deferred"));
            assertEquals(1000, pendingCents(connection, "full-deferred"));
            assertEquals(0, pendingCents(connection, "full-applied"));
            assertEquals(500, pendingCents(connection, "partial-applied-after-defer"));
        }
    }

    private static long pendingCents(Connection connection, String splitId) throws Exception {
        try (var statement = connection.prepareStatement(
                "SELECT wallet_reversal_pending_cents FROM order_revenue_split WHERE split_id = ?")) {
            statement.setString(1, splitId);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }
}

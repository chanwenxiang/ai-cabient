package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.PlatformFundFlow;
import com.aicabinet.trade.service.PlatformFundService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class PlatformFundPayoutIdempotencySqlIT {

    private static final String CHANNEL = "微信";
    private static final String SECOND_CHANNEL = "支付宝";
    private static final String REF_TYPE = "MERCHANT_WITHDRAW";
    private static final String REF_PREFIX = "IT-FUND-";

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
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "24");
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(redis.getMappedPort(6379)));
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformFundService fundService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetAccount() {
        jdbc.update("DELETE FROM platform_fund_flow WHERE ref_id LIKE ? OR ref_id = '7301'", REF_PREFIX + "%");
        // 5-6：手动资金登记与幂等回放写 admin_audit_log（operator_id 外键指向 user_info），
        // 夹具须先备好操作人账号，否则 5 个并发/回放用例会撞 admin_audit_log_operator_id_fkey
        jdbc.update("""
                INSERT INTO user_info (user_id, phone_number, name)
                VALUES (1, '19900009999', '资金 IT 操作人')
                ON CONFLICT DO NOTHING
                """);
        jdbc.update("""
                INSERT INTO platform_fund_account
                    (channel, account_name, balance_cents, status, created_at, updated_at)
                VALUES (?, '隔离测试资金账户', 10000, 'ACTIVE', now(), now())
                ON CONFLICT (channel) DO UPDATE
                SET balance_cents = 10000, status = 'ACTIVE', updated_at = now()
                """, CHANNEL);
        jdbc.update("""
                INSERT INTO platform_fund_account
                    (channel, account_name, balance_cents, status, created_at, updated_at)
                VALUES (?, '隔离测试资金账户2', 10000, 'ACTIVE', now(), now())
                ON CONFLICT (channel) DO UPDATE
                SET balance_cents = 10000, status = 'ACTIVE', updated_at = now()
                """, SECOND_CHANNEL);
    }

    @Test
    @DisplayName("V509/V578 唯一索引：提现与资金账单按引用去重，手动流水按 requestNo 去重")
    void uniqueIndexRejectsDuplicatePayoutAndManualRequestNo() {
        Integer indexCount = jdbc.queryForObject("""
                SELECT count(*) FROM pg_indexes
                WHERE schemaname = current_schema()
                  AND tablename = 'platform_fund_flow'
                  AND indexname IN ('uq_platform_fund_payout_ref', 'uq_platform_fund_bill_ref',
                                    'uq_platform_fund_manual_ref')
                """, Integer.class);
        assertEquals(3, indexCount);

        insertPayout(REF_PREFIX + "DIRECT");
        assertThrows(DataIntegrityViolationException.class,
                () -> insertPayout(REF_PREFIX + "DIRECT"));
        insertFundBill(REF_PREFIX + "BILL");
        assertThrows(DataIntegrityViolationException.class,
                () -> insertFundBill(REF_PREFIX + "BILL"));

        // 2026-12-15 审查 P1-1：手动流水此前无幂等键，超时重试即第二笔真实记账。
        // 同键同额 ⇒ 回放（只落一条）；换键 ⇒ 才是新的一笔。
        fundService.recharge(accountId(), 100L, 1L, "隔离测试充值", REF_PREFIX + "MANUAL-1");
        fundService.recharge(accountId(), 100L, 1L, "隔离测试充值", REF_PREFIX + "MANUAL-1");
        assertEquals(1, countFlows(PlatformFundFlow.TYPE_RECHARGE));
        assertEquals(10100, balanceCents());

        fundService.recharge(accountId(), 100L, 1L, "隔离测试充值", REF_PREFIX + "MANUAL-2");
        assertEquals(2, countFlows(PlatformFundFlow.TYPE_RECHARGE));
        assertEquals(10200, balanceCents());
    }

    @Test
    @DisplayName("手动资金动作同键异额必须 409，不得静默回放旧金额")
    void manualFlowSameKeyDifferentAmountConflicts() {
        fundService.recharge(accountId(), 100L, 1L, "隔离测试充值", REF_PREFIX + "MANUAL-CONFLICT");
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> fundService.recharge(accountId(), 200L, 1L, "改额重提", REF_PREFIX + "MANUAL-CONFLICT"));
        assertEquals(1, countFlows(PlatformFundFlow.TYPE_RECHARGE));
        assertEquals(10100, balanceCents());
    }

    /** 对照：同账户并发但 key 不同时两笔都必须成功（确认账户行锁不会误吞合法新记账）。 */
    @Test
    @DisplayName("同账户并发不同键：两笔都成功")
    void concurrentDifferentKeysOnSameAccount_bothSucceed() throws Exception {
        long accountId = accountId();
        List<String> outcomes = runConcurrently(
                () -> fundService.recharge(accountId, 100L, 1L, "并发充值A", REF_PREFIX + "RACE-SAME-A"),
                () -> fundService.recharge(accountId, 200L, 1L, "并发充值B", REF_PREFIX + "RACE-SAME-B"));

        // 两笔使用不同键——先确认不同键并发时两笔都成功，避免把「锁串行」误判为幂等
        assertEquals(List.of("OK", "OK"), outcomes);
        assertEquals(2, countFlows(PlatformFundFlow.TYPE_RECHARGE));
        assertEquals(10300, balanceCents());
    }

    @Test
    @DisplayName("同账户并发同键异额：后到者 409 而非静默 200")
    void concurrentSameKeyDifferentAmountOnSameAccount_secondConflicts() throws Exception {
        long accountId = accountId();
        String key = REF_PREFIX + "RACE-CONFLICT";
        List<String> outcomes = runConcurrently(
                () -> fundService.recharge(accountId, 100L, 1L, "并发充值A", key),
                () -> fundService.recharge(accountId, 200L, 1L, "并发充值B", key));

        assertEquals(1, outcomes.stream().filter("OK"::equals).count(), "outcomes=" + outcomes);
        assertEquals(1, outcomes.stream().filter(o -> o.startsWith("409:")).count(), "outcomes=" + outcomes);
        assertEquals(1, countFlows(PlatformFundFlow.TYPE_RECHARGE));
        long balance = balanceCents();
        assertTrue(balance == 10100 || balance == 10200, "balance=" + balance);
    }

    /**
     * 2026-12-16 审查 P2-2：不同账户并发同键撞 uq_platform_fund_manual_ref。
     * 旧实现抛 DuplicateKeyException → 泛化 409；修复后返回指向 requestNo 的具体 409，
     * 且失败方的 adjustBalance 随事务回滚，余额保持不变。
     */
    @Test
    @DisplayName("不同账户并发同键：一笔成功、一笔具体 409，失败方余额回滚")
    void concurrentSameKeyOnDifferentAccounts_specificConflictAndRollback() throws Exception {
        long firstId = accountId();
        long secondId = jdbc.queryForObject(
                "SELECT account_id FROM platform_fund_account WHERE channel = ?", Long.class, SECOND_CHANNEL);
        String key = REF_PREFIX + "RACE-ACCT";
        List<String> outcomes = runConcurrently(
                () -> fundService.recharge(firstId, 100L, 1L, "账户1充值", key),
                () -> fundService.recharge(secondId, 100L, 1L, "账户2充值", key));

        assertEquals(1, outcomes.stream().filter("OK"::equals).count(), "outcomes=" + outcomes);
        assertEquals(1, outcomes.stream().filter(o -> o.startsWith("409:") && o.contains("requestNo")).count(),
                "outcomes=" + outcomes);
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM platform_fund_flow WHERE ref_type = ? AND ref_id = ?",
                Integer.class, PlatformFundService.FLOW_REF_OPS_MANUAL, key));

        long firstBalance = balanceOf(CHANNEL);
        long secondBalance = balanceOf(SECOND_CHANNEL);
        assertEquals(20100, firstBalance + secondBalance);
        assertTrue((firstBalance == 10100 && secondBalance == 10000)
                        || (firstBalance == 10000 && secondBalance == 10100),
                "first=" + firstBalance + ", second=" + secondBalance);
    }

    /** 两线程对齐起跑，收集每个线程结果：成功记 OK，ResponseStatusException 记 409:<reason>。 */
    private List<String> runConcurrently(Runnable first, Runnable second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        try {
            for (Runnable action : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    try {
                        action.run();
                        return "OK";
                    } catch (org.springframework.web.server.ResponseStatusException e) {
                        return e.getStatusCode().value() + ":" + e.getReason();
                    }
                }));
            }
            start.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<String> future : futures) {
                // CI 集成作业高负载下 30s 曾超时（本地 <1s）；放宽到 60s 仍能暴露真死锁
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    @DisplayName("八副本带外层事务登记同一提现只扣一次，内层冲突不污染外层提交")
    void concurrentDuplicatePayoutWritesBalanceAndFlowAtomically() throws Exception {
        int replicas = 8;
        ExecutorService executor = Executors.newFixedThreadPool(replicas);
        TransactionTemplate outerTransaction = new TransactionTemplate(transactionManager);
        CountDownLatch ready = new CountDownLatch(replicas);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try (Connection accountLock = jdbc.getDataSource().getConnection()) {
            accountLock.setAutoCommit(false);
            try (PreparedStatement statement = accountLock.prepareStatement(
                    "SELECT account_id FROM platform_fund_account WHERE channel = ? FOR UPDATE")) {
                statement.setString(1, CHANNEL);
                statement.execute();
            }
            for (int i = 0; i < replicas; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    outerTransaction.executeWithoutResult(status -> {
                        fundService.recordPayoutQuietly(CHANNEL, 500L, 7301L);
                        jdbc.update("UPDATE platform_fund_account SET remark = ? WHERE channel = ?",
                                "outer committed", CHANNEL);
                    });
                    return null;
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            await().atMost(10, TimeUnit.SECONDS).until(() -> blockedAccountLocks() == replicas);
            accountLock.rollback();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertEquals(1, countFlows(PlatformFundFlow.TYPE_PAYOUT));
        assertEquals(9500, balanceCents());
        assertEquals(1, countFlowsByRef("7301"));
        assertEquals("outer committed", jdbc.queryForObject(
                "SELECT remark FROM platform_fund_account WHERE channel = ?", String.class, CHANNEL));
    }

    private int blockedAccountLocks() {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM pg_stat_activity
                WHERE datname = current_database()
                  AND wait_event_type = 'Lock'
                  AND (query LIKE 'SELECT%FROM platform_fund_account%FOR UPDATE%'
                       OR query LIKE 'UPDATE platform_fund_account SET balance_cents%')
                """, Integer.class);
        return count == null ? 0 : count;
    }

    private void insertPayout(String refId) {
        jdbc.update("""
                INSERT INTO platform_fund_flow
                    (account_id, flow_type, amount_cents, balance_after_cents,
                     ref_type, ref_id, created_at)
                VALUES (?, 'PAYOUT', -500, 9500, ?, ?, now())
                """, accountId(), REF_TYPE, refId);
    }

    private void insertFundBill(String refId) {
        jdbc.update("""
                INSERT INTO platform_fund_flow
                    (account_id, flow_type, amount_cents, balance_after_cents,
                     ref_type, ref_id, created_at)
                VALUES (?, 'ADJUST', 1, 1, 'WECHAT_FUND_BILL', ?, now())
                """, accountId(), refId);
    }

    private long accountId() {
        return jdbc.queryForObject("SELECT account_id FROM platform_fund_account WHERE channel = ?",
                Long.class, CHANNEL);
    }

    private long balanceCents() {
        return balanceOf(CHANNEL);
    }

    private long balanceOf(String channel) {
        return jdbc.queryForObject("SELECT balance_cents FROM platform_fund_account WHERE channel = ?",
                Long.class, channel);
    }

    private int countFlows(String flowType) {
        return jdbc.queryForObject("SELECT count(*) FROM platform_fund_flow WHERE account_id = ? AND flow_type = ?",
                Integer.class, accountId(), flowType);
    }

    private int countFlowsByRef(String refId) {
        return jdbc.queryForObject("SELECT count(*) FROM platform_fund_flow WHERE ref_type = ? AND ref_id = ?",
                Integer.class, REF_TYPE, refId);
    }

}

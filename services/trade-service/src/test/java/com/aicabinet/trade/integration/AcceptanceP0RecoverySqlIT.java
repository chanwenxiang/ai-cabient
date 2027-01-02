package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.service.OrderPaymentLedgerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 复审 P1-9 / P1-10 / P1-11 + 第四轮 H·I 真库回归：恢复脚本
 * {@code scripts/sql/p0_acceptance_recovery_20261231.sql} 的行为。
 *
 * <p>H：**直接执行脚本文件**（按 [A-1]/[A-3]/[A-4]/[B-1]/[B-3] 标记切段，建表语句取自脚本本体，
 * 不在测试里复制定义）；[A] 与 [B] 各自独立可执行。</p>
 *
 * <p>钉住：① 10 个 primitive 列逐列核对（任一列不一致即中止、不改数据）；② DO 内复算真值；
 * ③ 审计幂等 + 回滚后重试；④ 回滚段脚本化 CAS + 审计；⑤ §A 调整单 0 / confirmed_at /
 * 期望恰 1 行；⑥ §B 付足/未退款/同 session 精确 token/既有流水防双算/base 不得 0 绕过/
 * 分账 platform+状态集/标记行全字段一致/审计幂等键含 operator+detail。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class AcceptanceP0RecoverySqlIT {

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
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(redis.getMappedPort(6379)));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txManager;
    @Autowired OrderPaymentLedgerService ledger;
    @Autowired CabinetOrderMapper cabinetOrderMapper;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final YearMonth PERIOD = YearMonth.of(2026, 11);
    private static final long OPERATOR = 100000999L;
    private static final String SCRIPT = "p0_acceptance_recovery_20261231.sql";

    /** 脚本切段：全部取自脚本文件本体（不复制建表定义）。 */
    private String sectionACreate;
    private String sectionADo;
    private String sectionARollback;
    private String sectionBCreate;
    private String sectionBDo;

    @BeforeEach
    void loadScript() throws Exception {
        Path p = Path.of("scripts", "sql", SCRIPT);
        if (!Files.exists(p)) {
            p = Path.of("..", "..", "scripts", "sql", SCRIPT);
        }
        String sql = Files.readString(p);
        int a1 = sql.indexOf("-- [A-1]");
        int a3 = sql.indexOf("-- [A-3]");
        int a4 = sql.indexOf("-- [A-4]");
        int b1 = sql.indexOf("-- [B-1]");
        int b3 = sql.indexOf("-- [B-3]");
        if (a1 < 0 || a3 < 0 || a4 < 0 || b1 < 0 || b3 < 0) {
            throw new IllegalStateException("恢复脚本缺少 [A-1]/[A-3]/[A-4]/[B-1]/[B-3] 段标记");
        }
        sectionACreate = sql.substring(a1, a3);
        sectionADo = sql.substring(a3, a4);
        sectionARollback = sql.substring(a4, b1);
        sectionBCreate = sql.substring(b1, b3);
        sectionBDo = sql.substring(b3);
        if (!sectionACreate.contains("CREATE TEMP TABLE") || !sectionBCreate.contains("CREATE TEMP TABLE")) {
            throw new IllegalStateException("脚本段内应含 CREATE TEMP TABLE（建表定义取自脚本本体）");
        }
        // 顺序约束（按**绝对偏移**比，不能拿两个切片的相对下标互比）：
        // 段内 CREATE TEMP 必须在 [X-2] INSERT 模板之前、也在 [X-3] DO 之前；
        // 且 DO 块确实落在段内（§A / §B 各自独立可执行）。
        int aCreate = sql.indexOf("CREATE TEMP TABLE", a1);
        int aInsert = sql.indexOf("INSERT INTO p0_recovery_expect", a1);
        int bCreate = sql.indexOf("CREATE TEMP TABLE", b1);
        int bInsert = sql.indexOf("INSERT INTO p0_order_recovery_expect", b1);
        assertTrue(aCreate > a1 && aCreate < a3, "§A CREATE TEMP 必须在 [A-3] DO 之前");
        assertTrue(aInsert > aCreate && aInsert < a3, "§A CREATE TEMP 必须在 [A-2] INSERT 模板之前");
        assertTrue(sectionADo.contains("DO $$"), "§A 段内必须含 DO 块");
        assertTrue(bCreate > b1 && bCreate < b3, "§B CREATE TEMP 必须在 [B-3] DO 之前");
        assertTrue(bInsert > bCreate && bInsert < b3, "§B CREATE TEMP 必须在 [B-2] INSERT 模板之前");
        assertTrue(sectionBDo.contains("DO $$"), "§B 段内必须含 DO 块");
        // admin_audit_log.operator_id 有 user_info 外键
        jdbc.update("INSERT INTO user_info (user_id, phone_number, name) "
                + "VALUES (?, '19900000999', 'P0-RECOVERY-OPERATOR') ON CONFLICT (user_id) DO NOTHING",
                OPERATOR);
    }

    private String newMerchant() {
        String merchantId = "M-REC-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO merchant (merchant_id, merchant_name) VALUES (?, ?)",
                merchantId, "P0 恢复测试商户 " + merchantId);
        return merchantId;
    }

    private void seedOrder(String merchantId, String suffix, int gross, int platform, int merchant,
                           String splitStatus, int activityDiscount, int couponDiscount, Long promoId) {
        seedOrder(merchantId, suffix, gross, platform, merchant, splitStatus, activityDiscount,
                couponDiscount, promoId, null);
    }

    private void seedOrder(String merchantId, String suffix, int gross, int platform, int merchant,
                           String splitStatus, int activityDiscount, int couponDiscount, Long promoId,
                           Long couponId) {
        String sessionId = "S-" + suffix;
        String orderId = "O-" + suffix;
        Timestamp inMonth = Timestamp.from(PERIOD.atDay(10).atStartOfDay(ZONE).toInstant());
        jdbc.update("INSERT INTO device_info (device_id, device_name, device_type) "
                + "VALUES ('CAB-001', 'P0 恢复测试柜', 'AI_CABINET_V1') ON CONFLICT (device_id) DO NOTHING");
        jdbc.update("INSERT INTO shopping_session (session_id, user_id, device_id, state) "
                + "VALUES (?, 10001, 'CAB-001', 'COMPLETED') ON CONFLICT (session_id) DO NOTHING", sessionId);
        jdbc.update("""
                INSERT INTO cabinet_order (order_id, session_id, user_id, device_id, merchant_id,
                    total_amount_cents, status, pay_channel, created_at, updated_at,
                    activity_discount_cents, coupon_discount_cents, promotion_id, coupon_id,
                    gross_amount_cents)
                VALUES (?, ?, 10001, 'CAB-001', ?, ?, 'PAID', 'BALANCE', ?, ?, ?, ?, ?, ?, ?)
                """, orderId, sessionId, merchantId, gross + activityDiscount + couponDiscount,
                inMonth, inMonth, activityDiscount, couponDiscount, promoId, couponId,
                gross + activityDiscount + couponDiscount);
        jdbc.update("""
                INSERT INTO order_revenue_split (split_id, order_id, merchant_id, device_id,
                    gross_cents, platform_cents, merchant_cents, status, created_at)
                VALUES (?, ?, ?, 'CAB-001', ?, ?, ?, ?, ?)
                """, "SP-" + suffix, orderId, merchantId, gross, platform, merchant, splitStatus, inMonth);
    }

    private long[] insertCouponDef(String bearer, int discount) {
        Long defId = jdbc.queryForObject("""
                INSERT INTO coupon_definition (coupon_name, coupon_type, denomination_cents, cost_bearer,
                    status)
                VALUES ('P0-REC-COUPON', 'CASH', ?, ?, 'ACTIVE')
                RETURNING coupon_def_id
                """, Long.class, discount, bearer);
        Long couponId = jdbc.queryForObject("""
                INSERT INTO user_coupon (user_id, coupon_def_id, coupon_code, status, expire_at)
                VALUES (10001, ?, ?, 'USED', NOW() + INTERVAL '30 days')
                RETURNING coupon_id
                """, Long.class, defId, "P0REC-" + UUID.randomUUID().toString().substring(0, 8));
        return new long[]{couponId};
    }

    /**
     * 造：2 单分账（A=SUCCESS：gross 1000/platform 100/merchant 900；B=ACCRUED：gross 300/platform 50/
     * merchant 250）+ 活动优惠 120（PLATFORM 承担）+ 券抵扣 80（MERCHANT 承担）。
     * 真值 10 列 = 2 / 1300 / 150 / 1150 / 900 / 250 / 0 / 200 / 120 / 80。
     */
    private String[] seedScenario(boolean zeroed) {
        String merchantId = newMerchant();
        Long promoId = jdbc.queryForObject("""
                INSERT INTO promotion_activity (activity_name, activity_type, start_time, end_time, cost_bearer)
                VALUES ('P0-REC-PROMO', 'DISCOUNT', NOW(), NOW() + INTERVAL '1 day', 'PLATFORM')
                RETURNING activity_id
                """, Long.class);
        seedOrder(merchantId, "A-" + merchantId, 1000, 100, 900, "SUCCESS", 120, 80, promoId);
        seedOrder(merchantId, "B-" + merchantId, 300, 50, 250, "ACCRUED", 0, 0, null);
        return insertBill(merchantId, zeroed, 2, 1300, 150, 1150, 900, 250, 0, 200, 120, 80);
    }

    /**
     * I（第四轮）：非零 failed + 状态集 + 券由平台承担：
     * A=SUCCESS(1000/100/900) + B=ACCRUED(300/50/250) + C=WECHAT_FAILED(200/20/180)；
     * 活动 120 平台承担 + 券 80 由 **PLATFORM** 承担（coupon_definition.cost_bearer=PLATFORM）。
     * 真值 10 列 = 3 / 1500 / 170 / 1330 / 900 / 250 / 1 / 200 / 200 / 0。
     */
    private String[] seedScenarioWithFailureAndPlatformCoupon(boolean zeroed) {
        String merchantId = newMerchant();
        Long promoId = jdbc.queryForObject("""
                INSERT INTO promotion_activity (activity_name, activity_type, start_time, end_time, cost_bearer)
                VALUES ('P0-REC-PROMO2', 'DISCOUNT', NOW(), NOW() + INTERVAL '1 day', 'PLATFORM')
                RETURNING activity_id
                """, Long.class);
        long couponId = insertCouponDef("PLATFORM", 80)[0];
        seedOrder(merchantId, "A2-" + merchantId, 1000, 100, 900, "SUCCESS", 120, 80, promoId, couponId);
        seedOrder(merchantId, "B2-" + merchantId, 300, 50, 250, "ACCRUED", 0, 0, null);
        seedOrder(merchantId, "C2-" + merchantId, 200, 20, 180, "WECHAT_FAILED", 0, 0, null);
        return insertBill(merchantId, zeroed, 3, 1500, 170, 1330, 900, 250, 1, 200, 200, 0);
    }

    private String[] insertBill(String merchantId, boolean zeroed, int orderCount, long gross,
                                long platform, long merchant, long settled, long pending, int failed,
                                long promo, long promoPlatform, long promoMerchant) {
        String billNo = "SB202611-" + merchantId;
        jdbc.update("""
                INSERT INTO merchant_settlement_bill
                    (merchant_id, period_month, bill_no, status, order_count, gross_cents, platform_cents,
                     merchant_cents, settled_cents, pending_cents, failed_count,
                     promotion_discount_cents, platform_promotion_discount_cents,
                     merchant_promotion_discount_cents, computed_at, confirmed_at)
                VALUES (?, ?, ?, 'CONFIRMED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW())
                """, merchantId, PERIOD.atDay(1), billNo,
                zeroed ? 0 : orderCount, zeroed ? 0 : gross, zeroed ? 0 : platform,
                zeroed ? 0 : merchant, zeroed ? 0 : settled, zeroed ? 0 : pending,
                zeroed ? 0 : failed, zeroed ? 0 : promo, zeroed ? 0 : promoPlatform,
                zeroed ? 0 : promoMerchant);
        return new String[]{merchantId, billNo};
    }

    /** 真值 10 列。 */
    private static long[] truth() {
        return new long[]{2, 1300, 150, 1150, 900, 250, 0, 200, 120, 80};
    }

    private static long[] truthFailed() {
        return new long[]{3, 1500, 170, 1330, 900, 250, 1, 200, 200, 0};
    }

    private static final String INSERT_A_EXPECT = """
            INSERT INTO p0_recovery_expect
                (bill_no, merchant_id, period_month, operator_id, order_count, gross_cents,
                 platform_cents, merchant_cents, settled_cents, pending_cents, failed_count,
                 promotion_discount_cents, platform_promotion_discount_cents,
                 merchant_promotion_discount_cents)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """;

    /** 在**单个事务**里执行恢复脚本 [A]（CREATE/DO 都取自脚本本体）；异常即整笔回滚。 */
    private void runRecoveryInTx(String merchantId, String billNo, long[] expected, boolean rollback) {
        TransactionTemplate tt = new TransactionTemplate(txManager);
        tt.executeWithoutResult(status -> {
            jdbc.execute(sectionACreate);
            jdbc.update(INSERT_A_EXPECT, billNo, merchantId, PERIOD.atDay(1), OPERATOR,
                    (int) expected[0], expected[1], expected[2], expected[3], expected[4], expected[5],
                    (int) expected[6], expected[7], expected[8], expected[9]);
            jdbc.execute(sectionADo);
            if (rollback) {
                status.setRollbackOnly();
            }
        });
    }

    /** 在**单个事务**里执行脚本 [A-4] 回滚段（默认带显式确认 p0.rollback_ack）。 */
    private void runRollbackInTx(String merchantId, String billNo, long[] expected) {
        runRollbackInTx(merchantId, billNo, expected, true);
    }

    /**
     * [A-4] 回滚段（H 第三轮复审：显式确认 `p0.rollback_ack` 是必须的，ack=false 用来看守卫是否生效）。
     */
    private void runRollbackInTx(String merchantId, String billNo, long[] expected, boolean ack) {
        TransactionTemplate tt = new TransactionTemplate(txManager);
        tt.executeWithoutResult(status -> {
            jdbc.execute(sectionACreate);
            jdbc.update(INSERT_A_EXPECT, billNo, merchantId, PERIOD.atDay(1), OPERATOR,
                    (int) expected[0], expected[1], expected[2], expected[3], expected[4], expected[5],
                    (int) expected[6], expected[7], expected[8], expected[9]);
            if (ack) {
                jdbc.queryForObject("SELECT set_config('p0.rollback_ack', ?, true)", String.class, billNo);
            }
            jdbc.execute(sectionARollback);
        });
    }

    private long billOrderCount(String billNo) {
        Long n = jdbc.queryForObject(
                "SELECT order_count FROM merchant_settlement_bill WHERE bill_no = ?", Long.class, billNo);
        return n == null ? 0 : n;
    }

    private long billMerchantCents(String billNo) {
        Long n = jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no = ?", Long.class, billNo);
        return n == null ? 0 : n;
    }

    private void assertBlocked(String merchantId, String billNo, long[] expected) {
        assertThrows(RuntimeException.class, () -> runRecoveryInTx(merchantId, billNo, expected, false),
                "恢复脚本应阻断（抛异常）");
    }

    @Test
    @DisplayName("P1-9/11：10 列逐列一致 ⇒ 回填全部 10 列 + 审计 1 条；再跑幂等不重复写")
    void recovery_restoresAllTenColumns_andIsIdempotent() {
        String[] seeded = seedScenario(true);
        String merchantId = seeded[0];
        String billNo = seeded[1];

        runRecoveryInTx(merchantId, billNo, truth(), false);

        var row = jdbc.queryForMap("""
                SELECT order_count, gross_cents, platform_cents, merchant_cents, settled_cents,
                       pending_cents, failed_count, promotion_discount_cents,
                       platform_promotion_discount_cents, merchant_promotion_discount_cents
                FROM merchant_settlement_bill WHERE bill_no=?
                """, billNo);
        assertEquals(2, ((Number) row.get("order_count")).intValue());
        assertEquals(1300L, ((Number) row.get("gross_cents")).longValue());
        assertEquals(150L, ((Number) row.get("platform_cents")).longValue());
        assertEquals(1150L, ((Number) row.get("merchant_cents")).longValue());
        assertEquals(900L, ((Number) row.get("settled_cents")).longValue());
        assertEquals(250L, ((Number) row.get("pending_cents")).longValue());
        assertEquals(0, ((Number) row.get("failed_count")).intValue());
        assertEquals(200L, ((Number) row.get("promotion_discount_cents")).longValue());
        assertEquals(120L, ((Number) row.get("platform_promotion_discount_cents")).longValue());
        assertEquals(80L, ((Number) row.get("merchant_promotion_discount_cents")).longValue());
        assertEquals(1, auditCount(billNo), "恢复成功写 1 条审计");

        runRecoveryInTx(merchantId, billNo, truth(), false);
        assertEquals(1, auditCount(billNo), "幂等重放不得重复写审计");
    }

    /**
     * I（第四轮）：非零 failed_count + 状态集（SUCCESS/ACCRUED/WECHAT_FAILED）+ 券由 PLATFORM 承担
     * 都要按真值回填（不是「failed 恒 0、券恒商户承担」的简化口径）。
     */
    @Test
    @DisplayName("I：非零 failed + 多状态集 + 券 PLATFORM 承担 ⇒ 10 列真值逐列回填")
    void recovery_nonZeroFailed_statusSetAndPlatformCouponBearer() {
        String[] seeded = seedScenarioWithFailureAndPlatformCoupon(true);
        runRecoveryInTx(seeded[0], seeded[1], truthFailed(), false);

        var row = jdbc.queryForMap("""
                SELECT order_count, gross_cents, platform_cents, merchant_cents, settled_cents,
                       pending_cents, failed_count, promotion_discount_cents,
                       platform_promotion_discount_cents, merchant_promotion_discount_cents
                FROM merchant_settlement_bill WHERE bill_no=?
                """, seeded[1]);
        assertEquals(3, ((Number) row.get("order_count")).intValue());
        assertEquals(1500L, ((Number) row.get("gross_cents")).longValue());
        assertEquals(170L, ((Number) row.get("platform_cents")).longValue());
        assertEquals(1330L, ((Number) row.get("merchant_cents")).longValue());
        assertEquals(900L, ((Number) row.get("settled_cents")).longValue());
        assertEquals(250L, ((Number) row.get("pending_cents")).longValue());
        assertEquals(1, ((Number) row.get("failed_count")).intValue(), "failed_count 非零必须回填");
        assertEquals(200L, ((Number) row.get("promotion_discount_cents")).longValue());
        assertEquals(200L, ((Number) row.get("platform_promotion_discount_cents")).longValue(),
                "券由 PLATFORM 承担 ⇒ platform 促销列 200");
        assertEquals(0L, ((Number) row.get("merchant_promotion_discount_cents")).longValue());
        assertEquals(1, auditCount(seeded[1]));
    }

    @ParameterizedTest(name = "列位 {0} 期望值不一致 ⇒ 阻断")
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9})
    void recovery_blocksWhenAnyOfTenColumnsMismatches(int columnIndex) {
        String[] seeded = seedScenario(true);
        long[] wrong = truth();
        wrong[columnIndex] = wrong[columnIndex] + 7;

        assertBlocked(seeded[0], seeded[1], wrong);

        assertEquals(0L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, seeded[1]),
                "被阻断时不得改数据");
        assertEquals(0, auditCount(seeded[1]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("P1-11：预检后分账变化 ⇒ DO 内复算发现不一致并阻断")
    void recovery_recomputesInsideDo_andBlocksStalePrecheck() {
        String[] seeded = seedScenario(true);
        String merchantId = seeded[0];
        String billNo = seeded[1];

        seedOrder(merchantId, "C-" + merchantId, 500, 0, 500, "SUCCESS", 0, 0, null);

        assertBlocked(merchantId, billNo, truth());

        assertEquals(0, auditCount(billNo), "预检过期必须阻断，不写审计");
        assertEquals(0L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, billNo));
    }

    @Test
    @DisplayName("P1-10：已恢复但缺审计 ⇒ 重跑只补 1 条审计（不卡死、不重复）")
    void recovery_afterAuditLost_repairsAuditOnly() {
        String[] seeded = seedScenario(false);
        assertEquals(0, auditCount(seeded[1]), "种子：无审计");

        runRecoveryInTx(seeded[0], seeded[1], truth(), false);
        assertEquals(1, auditCount(seeded[1]), "缺审计时应补上");
        assertEquals(1150L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, seeded[1]),
                "只补审计，不动金额");

        runRecoveryInTx(seeded[0], seeded[1], truth(), false);
        assertEquals(1, auditCount(seeded[1]), "重复执行仍只 1 条审计");
    }

    @Test
    @DisplayName("P1-10：回滚后重试可正常恢复，只产生一份审计")
    void recovery_retryAfterRollback_succeeds() {
        String[] seeded = seedScenario(true);
        String merchantId = seeded[0];
        String billNo = seeded[1];

        runRecoveryInTx(merchantId, billNo, truth(), true);

        assertEquals(0L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, billNo),
                "回滚后数据必须还是受损零值");
        assertEquals(0, auditCount(billNo), "回滚后不得留审计");

        runRecoveryInTx(merchantId, billNo, truth(), false);
        assertEquals(1150L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, billNo));
        assertEquals(1, auditCount(billNo));
    }

    @Test
    @DisplayName("P1-9：未知状态（半残值）⇒ 中止不覆盖")
    void recovery_refusesUnknownState() {
        String[] seeded = seedScenario(true);
        String billNo = seeded[1];
        jdbc.update("UPDATE merchant_settlement_bill SET order_count = 2 WHERE bill_no = ?", billNo);

        assertBlocked(seeded[0], billNo, truth());

        assertEquals(0L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, billNo));
        assertEquals(0, auditCount(billNo));
    }

    // ── H：§A 守卫（调整单 0 / confirmed_at / expect 恰 1 行）+ 回滚段 ─────────

    @Test
    @DisplayName("H：账单已有调整单 ⇒ 中止（调整单必须为 0）")
    void recovery_blocksWhenAdjustmentExists() {
        String[] seeded = seedScenario(true);
        jdbc.update("""
                INSERT INTO merchant_settlement_bill_adjustment
                    (bill_no, merchant_id, period_month, adjustment_no, idempotency_key,
                     source_type, source_id, gross_delta_cents, platform_delta_cents,
                     merchant_delta_cents, reason, status)
                VALUES (?, ?, ?, ?, ?, 'DISPUTE', 'SRC-1', 100, 10, 90, 'P0 IT 调整单', 'PENDING')
                """, seeded[1], seeded[0], PERIOD.atDay(1), "ADJ-" + seeded[1], "IDEM-" + seeded[1]);

        assertBlocked(seeded[0], seeded[1], truth());

        assertEquals(0L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, seeded[1]),
                "有调整单必须阻断，不改数据");
        assertEquals(0, auditCount(seeded[1]));
    }

    @Test
    @DisplayName("H：CONFIRMED 但 confirmed_at 为空 ⇒ 中止（状态可疑，转人工）")
    void recovery_blocksWhenConfirmedAtNull() {
        String[] seeded = seedScenario(true);
        jdbc.update("UPDATE merchant_settlement_bill SET confirmed_at = NULL WHERE bill_no = ?", seeded[1]);

        assertBlocked(seeded[0], seeded[1], truth());

        assertEquals(0L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, seeded[1]));
        assertEquals(0, auditCount(seeded[1]));
    }

    @Test
    @DisplayName("H：p0_recovery_expect 多于 1 行 ⇒ 中止（必须恰 1 行钉住目标）")
    void recovery_blocksWhenExpectHasMultipleRows() {
        String[] seeded = seedScenario(true);
        String[] other = seedScenario(true);
        TransactionTemplate tt = new TransactionTemplate(txManager);
        RuntimeException ex = assertThrows(RuntimeException.class, () -> tt.executeWithoutResult(status -> {
            jdbc.execute(sectionACreate);
            jdbc.update(INSERT_A_EXPECT, seeded[1], seeded[0], PERIOD.atDay(1), OPERATOR,
                    2, 1300, 150, 1150, 900, 250, 0, 200, 120, 80);
            jdbc.update(INSERT_A_EXPECT, other[1], other[0], PERIOD.atDay(1), OPERATOR,
                    2, 1300, 150, 1150, 900, 250, 0, 200, 120, 80);
            jdbc.execute(sectionADo);
        }));
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("恰 1 行"),
                "应报 expect 必须恰 1 行：" + ex.getMessage());
        assertEquals(0L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, seeded[1]));
        assertEquals(0, auditCount(seeded[1]));
    }

    @Test
    @DisplayName("H：[A-4] 回滚段：CAS 回退 10 列为零值 + RECOVERY_P0_1_ROLLBACK 审计 1 条（幂等）")
    void recovery_rollbackScript_restoresZeroedWithAudit() {
        String[] seeded = seedScenario(true);
        runRecoveryInTx(seeded[0], seeded[1], truth(), false);
        assertEquals(1150L, jdbc.queryForObject(
                "SELECT merchant_cents FROM merchant_settlement_bill WHERE bill_no=?", Long.class, seeded[1]));

        runRollbackInTx(seeded[0], seeded[1], truth());

        var row = jdbc.queryForMap("""
                SELECT order_count, gross_cents, platform_cents, merchant_cents, settled_cents,
                       pending_cents, failed_count, promotion_discount_cents,
                       platform_promotion_discount_cents, merchant_promotion_discount_cents
                FROM merchant_settlement_bill WHERE bill_no=?
                """, seeded[1]);
        for (String col : new String[]{"order_count", "gross_cents", "platform_cents", "merchant_cents",
                "settled_cents", "pending_cents", "failed_count", "promotion_discount_cents",
                "platform_promotion_discount_cents", "merchant_promotion_discount_cents"}) {
            assertEquals(0L, ((Number) row.get(col)).longValue(), "回滚后 " + col + " 应为 0");
        }
        assertEquals(1, rollbackAuditCount(seeded[1]), "回滚写 1 条 RECOVERY_P0_1_ROLLBACK 审计");

        // 幂等：回滚后再跑回滚 ⇒ 已不是恢复后真值 ⇒ 阻断（不重复写、不误报成功）
        assertThrows(RuntimeException.class, () -> runRollbackInTx(seeded[0], seeded[1], truth()),
                "已回滚（零值）再回滚应阻断");
        assertEquals(1, rollbackAuditCount(seeded[1]), "阻断时不得再写审计");
    }

    @Test
    @DisplayName("H：[A-4] 回滚段：未恢复（受损零值）时拒绝回滚（CAS 只认恢复后真值）")
    void recovery_rollbackScript_blocksWhenNotRestored() {
        String[] seeded = seedScenario(true);
        assertThrows(RuntimeException.class, () -> runRollbackInTx(seeded[0], seeded[1], truth()),
                "未恢复时回滚应阻断");
        assertEquals(0, rollbackAuditCount(seeded[1]));
    }

    /**
     * H（2027-01-02 复审）：[A-4] 必须绑定**恢复审计**——对「从未受损、本就正确的 CONFIRMED 单」
     * （10 列=真值但无 RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE 审计）跑回滚 ⇒ 拒绝、不清零、不写审计。
     */
    @Test
    @DisplayName("H：[A-4] 真值但无恢复审计 ⇒ 拒绝回滚（不清零、不写回滚审计）")
    void recovery_rollbackScript_blocksWhenNoRestoreAudit() {
        String[] seeded = seedScenario(false); // 本就正确（非零值）、无恢复审计
        assertEquals(2L, billOrderCount(seeded[1]), "种子：10 列已为真值");
        assertEquals(0, auditCount(seeded[1]), "种子：无恢复审计");

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> runRollbackInTx(seeded[0], seeded[1], truth()),
                "真值但无恢复审计的单不得回滚");
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("没有 RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE"),
                "应报缺恢复审计：" + ex.getMessage());
        assertEquals(2L, billOrderCount(seeded[1]), "拒绝回滚时不得清零（order_count 仍为 2）");
        assertEquals(1150L, billMerchantCents(seeded[1]), "拒绝回滚时不得清零（merchant_cents 仍为 1150）");
        assertEquals(0, rollbackAuditCount(seeded[1]), "拒绝回滚时不得写回滚审计");
    }

    /** H（2027-01-02 复审）：[A-4] 需显式确认 p0.rollback_ack（防整段误贴恢复+回滚）。 */
    @Test
    @DisplayName("H：[A-4] 缺显式确认（p0.rollback_ack）⇒ 拒绝回滚（即使已恢复且有恢复审计）")
    void recovery_rollbackScript_blocksWithoutAck() {
        String[] seeded = seedScenario(true);
        runRecoveryInTx(seeded[0], seeded[1], truth(), false);
        assertEquals(2L, billOrderCount(seeded[1]), "已恢复真值");
        assertEquals(1, auditCount(seeded[1]), "有恢复审计");

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> runRollbackInTx(seeded[0], seeded[1], truth(), false),
                "未显式确认不得回滚");
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("p0.rollback_ack"),
                "应报缺显式确认：" + ex.getMessage());
        assertEquals(2L, billOrderCount(seeded[1]), "未确认时不得清零");
        assertEquals(0, rollbackAuditCount(seeded[1]), "未确认时不得写回滚审计");
    }

    /**
     * H（2027-01-02 复审）：整段误贴「[A-3] 恢复 + [A-4] 回滚」在同一事务里（无 ack）⇒ [A-4] 中止，
     * 整笔回滚（不会静默恢复后立刻被撤回；数据仍停在受损零值，账单不变）。
     */
    @Test
    @DisplayName("H：恢复段+回滚段整段误贴同一事务 ⇒ [A-4] 中止、整笔回滚（不会恢复后又撤回）")
    void recovery_rollbackSegment_pastedWithRestoreSameTx_isAborted() {
        String[] seeded = seedScenario(true);
        TransactionTemplate tt = new TransactionTemplate(txManager);
        assertThrows(RuntimeException.class, () -> tt.executeWithoutResult(status -> {
            jdbc.execute(sectionACreate);
            jdbc.update(INSERT_A_EXPECT, seeded[1], seeded[0], PERIOD.atDay(1), OPERATOR,
                    (int) truth()[0], truth()[1], truth()[2], truth()[3], truth()[4], truth()[5],
                    (int) truth()[6], truth()[7], truth()[8], truth()[9]);
            jdbc.execute(sectionADo);
            jdbc.execute(sectionARollback);
        }), "同一事务里恢复后立刻回滚应被显式确认守卫中止");

        assertEquals(0L, billOrderCount(seeded[1]), "整笔回滚：账单仍为受损零值（不会恢复后又撤回）");
        assertEquals(0, auditCount(seeded[1]), "整笔回滚：不落恢复审计");
        assertEquals(0, rollbackAuditCount(seeded[1]), "整笔回滚：不落回滚审计");
    }

    /** H（2027-01-02 复审）：[A-4] 的 DO 内复算——恢复后分账变化（真值变化）⇒ 拒绝回滚。 */
    @Test
    @DisplayName("H：[A-4] DO 内复算真值：恢复后分账变化 ⇒ 拒绝回滚（不清零）")
    void recovery_rollbackScript_blocksWhenRecomputedTruthDiffers() {
        String[] seeded = seedScenario(true);
        runRecoveryInTx(seeded[0], seeded[1], truth(), false);
        // 恢复后新增一单分账（同一商户/同月）⇒ 复算真值不再是 10 列期望值
        seedOrder(seeded[0], "LATE-" + seeded[0], 400, 40, 360, "ACCRUED", 0, 0, null);

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> runRollbackInTx(seeded[0], seeded[1], truth()),
                "复算真值已变（预检过期）应拒绝回滚");
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("复算真值不一致"),
                "应报复算不一致：" + ex.getMessage());
        assertEquals(2L, billOrderCount(seeded[1]), "拒绝回滚时不得清零");
        assertEquals(1150L, billMerchantCents(seeded[1]), "拒绝回滚时不得清零");
        assertEquals(0, rollbackAuditCount(seeded[1]), "拒绝回滚时不得写回滚审计");
    }

    @Test
    @DisplayName("执行人账号存在（admin_audit_log.operator_id 外键）")
    void operatorAccountExists() {
        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_info WHERE user_id = ?", Integer.class, OPERATOR) == 1);
    }

    private int auditCount(String billNo) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'RECOVERY_P0_1_SETTLEMENT_BILL_RESTORE' "
                        + "AND target_type = 'MERCHANT_SETTLEMENT_BILL' AND target_id = ? "
                        + "AND operator_id = ? AND detail LIKE '%p0_acceptance_recovery_20261231.sql'",
                Integer.class, billNo, OPERATOR);
        return n == null ? 0 : n;
    }

    private int rollbackAuditCount(String billNo) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'RECOVERY_P0_1_ROLLBACK' "
                        + "AND target_type = 'MERCHANT_SETTLEMENT_BILL' AND target_id = ? "
                        + "AND operator_id = ?", Integer.class, billNo, OPERATOR);
        return n == null ? 0 : n;
    }

    // ── §B 异常订单（P0-2）恢复 ────────────────────────────────────────────────

    private static final String INSERT_B_EXPECT = """
            INSERT INTO p0_order_recovery_expect
                (order_id, operator_id, dispute_ticket_id, total_amount_cents, paid_amount_cents,
                 refunded_cents, base_cents, expect_balance_cents, expect_split_count,
                 expect_split_gross_cents, expect_split_platform_cents, expect_split_merchant_cents,
                 expect_split_status)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
            """;

    private int orderAuditCount(String orderId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'RECOVERY_P0_2_ORDER_PAID_FACT' "
                        + "AND target_type = 'ORDER' AND target_id = ? AND operator_id = ?",
                Integer.class, orderId, OPERATOR);
        return n == null ? 0 : n;
    }

    private int historicalBaseRows(String orderId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_operation WHERE order_id = ? "
                        + "AND operation_type = 'HISTORICAL_BASE' AND status = 'COMPLETED'",
                Integer.class, orderId);
        return n == null ? 0 : n;
    }

    /** 造「历史已付单被撤回错置 PENDING」形态：paid=300 无流水 + 争议 + 分账 + 余额。 */
    private String[] seedOrderScenario(String status, String ticketStatus, String note) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String orderId = "O2-" + suffix;
        String sessionId = "S2-" + suffix;
        String ticketId = "D2-" + suffix;
        String merchantId = "M2-" + suffix;
        jdbc.update("INSERT INTO device_info (device_id, device_name, device_type) "
                + "VALUES ('CAB-001', 'P0 恢复测试柜', 'AI_CABINET_V1') ON CONFLICT (device_id) DO NOTHING");
        jdbc.update("INSERT INTO merchant (merchant_id, merchant_name) VALUES (?, ?) ON CONFLICT DO NOTHING",
                merchantId, "P0 订单恢复商户 " + merchantId);
        jdbc.update("INSERT INTO shopping_session (session_id, user_id, device_id, state) "
                + "VALUES (?, 10001, 'CAB-001', 'DISPUTED') ON CONFLICT (session_id) DO NOTHING", sessionId);
        jdbc.update("INSERT INTO cabinet_order (order_id, session_id, user_id, device_id, merchant_id, "
                + "total_amount_cents, paid_amount_cents, refunded_cents, status) "
                + "VALUES (?, ?, 10001, 'CAB-001', ?, 300, 300, 0, ?)", orderId, sessionId, merchantId, status);
        jdbc.update("INSERT INTO dispute_ticket (ticket_id, session_id, status, operator_note) "
                + "VALUES (?, ?, ?, ?)", ticketId, sessionId, ticketStatus, note);
        jdbc.update("INSERT INTO order_revenue_split (split_id, order_id, merchant_id, device_id, "
                + "gross_cents, platform_cents, merchant_cents, status) "
                + "VALUES (?, ?, ?, 'CAB-001', 300, 30, 270, 'ACCRUED')",
                "SP2-" + suffix, orderId, merchantId);
        jdbc.update("INSERT INTO user_account (user_id, balance_cents) VALUES (10001, 1000) "
                + "ON CONFLICT (user_id) DO UPDATE SET balance_cents = 1000");
        return new String[]{orderId, ticketId, merchantId, sessionId};
    }

    private void runOrderRecoveryInTx(String orderId, String ticketId, int baseCents,
                                      long expectBalance, int splitCount, long splitGross,
                                      long splitPlatform, long splitMerchant, String splitStatus,
                                      boolean rollback) {
        TransactionTemplate tt = new TransactionTemplate(txManager);
        tt.executeWithoutResult(status -> {
            jdbc.execute(sectionBCreate);
            jdbc.update(INSERT_B_EXPECT, orderId, OPERATOR, ticketId, 300, 300, 0, baseCents,
                    expectBalance, splitCount, splitGross, splitPlatform, splitMerchant, splitStatus);
            jdbc.execute(sectionBDo);
            if (rollback) {
                status.setRollbackOnly();
            }
        });
    }

    private void runOrderRecoveryInTx(String orderId, String ticketId, int baseCents,
                                      long expectBalance, int splitCount, long splitGross,
                                      long splitMerchant, boolean rollback) {
        runOrderRecoveryInTx(orderId, ticketId, baseCents, expectBalance, splitCount, splitGross,
                30L, splitMerchant, "ACCRUED", rollback);
    }

    private void runOrderRecoveryOk(String orderId, String ticketId) {
        runOrderRecoveryInTx(orderId, ticketId, 300, 1000L, 1, 300L, 270L, false);
    }

    @Test
    @DisplayName("§B：PENDING → PAID + 物化 HISTORICAL_BASE 标记行 + 审计 1 条；重放幂等")
    void orderRecovery_restoresPaidAndMaterializesHistoricalBase_andIsIdempotent() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        String orderId = seeded[0];

        runOrderRecoveryOk(orderId, seeded[1]);

        assertEquals("PAID", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, orderId));
        assertEquals(300, jdbc.queryForObject(
                "SELECT paid_amount_cents FROM cabinet_order WHERE order_id = ?", Integer.class, orderId),
                "paid_amount_cents 不变");
        assertEquals(0, jdbc.queryForObject(
                "SELECT refunded_cents FROM cabinet_order WHERE order_id = ?", Integer.class, orderId),
                "refunded_cents 不变");
        assertEquals(1, historicalBaseRows(orderId), "必须物化 1 条 HISTORICAL_BASE 标记行");
        assertEquals(300, jdbc.queryForObject(
                "SELECT amount_cents FROM payment_operation WHERE order_id = ? "
                        + "AND operation_type = 'HISTORICAL_BASE'", Integer.class, orderId));
        assertEquals("HISTORICAL_BASE:" + orderId, jdbc.queryForObject(
                "SELECT idempotency_key FROM payment_operation WHERE order_id = ? "
                        + "AND operation_type = 'HISTORICAL_BASE'", String.class, orderId));
        assertEquals(1, orderAuditCount(orderId), "恢复写 1 条审计");
        assertEquals(1000, jdbc.queryForObject(
                "SELECT balance_cents FROM user_account WHERE user_id = 10001", Integer.class),
                "余额一字不动");
        assertEquals(270, jdbc.queryForObject(
                "SELECT merchant_cents FROM order_revenue_split WHERE order_id = ?", Integer.class, orderId),
                "分账一字不动");

        runOrderRecoveryOk(orderId, seeded[1]);
        assertEquals(1, historicalBaseRows(orderId), "标记行不得重复");
        assertEquals(1, orderAuditCount(orderId), "审计不得重复");
    }

    /**
     * I（第四轮）：恢复后用**生产口径**读：显式历史基数 = 300、流水毛额仍为 0、
     * 独立净实收 300、有效实收 300（不再靠冻结实收自证）。
     */
    @Test
    @DisplayName("I：恢复后走生产口径读账（independentGross=0 / base=300 / independentNet=300 / effective=300）")
    void orderRecovery_productionReadsAfterRecovery() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        String orderId = seeded[0];
        runOrderRecoveryOk(orderId, seeded[1]);

        CabinetOrder order = cabinetOrderMapper.selectById(orderId);
        assertEquals("PAID", order.getStatus());
        assertEquals(0, ledger.chargedCompletedCents(orderId), "HISTORICAL_BASE 不计入流水毛额");
        assertEquals(300, ledger.historicalBaseCents(orderId), "显式历史基数 300");
        assertEquals(300, ledger.independentGrossReceivedCents(orderId), "独立来源毛额 = 流水 0 + 显式基数 300");
        assertEquals(300, ledger.independentNetReceivedCents(order), "独立净实收 300");
        assertEquals(300, ledger.effectivePaidNetCents(order), "有效实收 300（不再靠冻结自证）");
        assertEquals(0, ledger.unmaterializedBaseCents(order), "未物化基数 0（已物化）");
        assertEquals(false, ledger.fullyRefunded(order), "未退款");
    }

    @Test
    @DisplayName("§B 幂等：已 PAID 但缺标记行/审计 ⇒ 重跑只补标记行与审计，不改状态金额")
    void orderRecovery_alreadyPaidWithoutMarker_repairsMarkerAndAuditOnly() {
        String[] seeded = seedOrderScenario("PAID", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        String orderId = seeded[0];
        assertEquals(0, historicalBaseRows(orderId), "种子：无标记行");
        assertEquals(0, orderAuditCount(orderId), "种子：无审计");

        runOrderRecoveryOk(orderId, seeded[1]);

        assertEquals("PAID", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, orderId));
        assertEquals(1, historicalBaseRows(orderId), "补 1 条 HISTORICAL_BASE 标记行");
        assertEquals(1, orderAuditCount(orderId), "补 1 条审计");
    }

    @Test
    @DisplayName("§B 阻断：争议未撤回/非已付标记 ⇒ 中止，不改状态不写标记行")
    void orderRecovery_blocksWhenDisputeNotWithdrawnPaid() {
        String[] seeded = seedOrderScenario("PENDING", "OPEN", null);
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "争议不是 RESOLVED/CONSUMER_WITHDRAWN:PAID 应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]), "被阻断时不得写标记行");
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 阻断：备注只有近似 token（CONSUMER_WITHDRAWN:PAIDX / 子串）⇒ 精确匹配失败，阻断")
    void orderRecovery_blocksWhenNoteTokenNotExact() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED",
                "CONSUMER_WITHDRAWN:CHARGED:0 备注里顺带提到 CONSUMER_WITHDRAWN:PAIDX");
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "备注 token 不精确应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 阻断：争议单绑到别的 session ⇒ 阻断（不能拿别单的撤回记录恢复本单）")
    void orderRecovery_blocksWhenTicketBelongsToDifferentSession() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        String[] other = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        // 用 other 的争议单去恢复 seeded 的订单（session 不一致）
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], other[1], 300, 1000L, 1, 300L, 270L, false),
                "争议单 session 与订单不一致应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 阻断：余额期望不符（被扣/被充）⇒ 中止")
    void orderRecovery_blocksWhenBalanceDiffers() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("UPDATE user_account SET balance_cents = 700 WHERE user_id = 10001");
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "余额与期望不符应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("§B 阻断：分账与期望不符（新增/冲正）⇒ 中止")
    void orderRecovery_blocksWhenSplitDiffers() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("UPDATE order_revenue_split SET status = 'VOIDED' WHERE order_id = ?", seeded[0]);
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "分账与期望不符应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("§B 阻断：分账平台额不符 ⇒ 中止（platform 列也校验，不只看 gross/merchant）")
    void orderRecovery_blocksWhenSplitPlatformDiffers() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L,
                        31L, 270L, "ACCRUED", false),
                "分账 platform 与期望不符应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 阻断：分账状态集不符 ⇒ 中止（状态集也校验）")
    void orderRecovery_blocksWhenSplitStatusSetDiffers() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L,
                        30L, 270L, "SUCCESS", false),
                "分账状态集与期望不符应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("§B 阻断：base_cents=0 不得绕过物化（必须 > 0 且 = paid−refunded）")
    void orderRecovery_blocksWhenBaseIsZero() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 0, 1000L, 1, 300L, 270L, false),
                "base_cents=0 应阻断（不得跳过 HISTORICAL_BASE 物化）");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 阻断：base_cents 与 paid−refunded 不一致 ⇒ 中止")
    void orderRecovery_blocksWhenBaseMismatchesPaidNet() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 250, 1000L, 1, 300L, 270L, false),
                "base 与 paid−refunded 不一致应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("§B 阻断：订单已有真实 CHARGE 流水 ⇒ 中止（HISTORICAL_BASE 会双算）")
    void orderRecovery_blocksWhenLedgerChargeExists() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("INSERT INTO payment_operation (operation_id, order_id, operation_type, amount_cents, "
                        + "channel, status, idempotency_key, reason) "
                        + "VALUES (?, ?, 'CHARGE', 300, 'BALANCE', 'COMPLETED', ?, 'P0 IT 既有真实流水')",
                "CHG-" + seeded[0], seeded[0], "CHARGE:" + seeded[0] + ":300");
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "已有真实 CHARGE 流水应阻断（防 HISTORICAL_BASE 双算）");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    private void insertPaymentOp(String opId, String orderId, String type, String status,
                                 String idemKey, int amountCents) {
        jdbc.update("INSERT INTO payment_operation (operation_id, order_id, operation_type, amount_cents, "
                        + "channel, status, idempotency_key, reason) VALUES (?, ?, ?, ?, 'WECHAT', ?, ?, ?)",
                opId, orderId, type, amountCents, status, idemKey, "P0 IT 既有痕迹 " + type + "/" + status);
    }

    private void assertOrderBlockedAndUntouched(String[] seeded) {
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]),
                "被阻断时订单不得被改状态");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_operation WHERE order_id = ? "
                        + "AND idempotency_key = ?", Integer.class, seeded[0], "HISTORICAL_BASE:" + seeded[0]),
                "被阻断时不得写 HISTORICAL_BASE:orderId 标记行");
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    /**
     * I（2027-01-02 复审）：既有 payment_operation 检查必须覆盖**全部 type/status**，不只 COMPLETED 四类：
     * CHARGE/CHARGE_PENDING（在途）、CHARGE/FINALIZED（渠道已扣本地无账）、
     * REFUND/REFUND_INITIATED、REFUND/REFUND_PROCESSING、REFUND/REFUND_FAILED 一律中止。
     */
    @ParameterizedTest(name = "既有流水阻断 type={0} status={1}")
    @ValueSource(strings = {
            "CHARGE|COMPLETED", "CHARGE|CHARGE_PENDING", "CHARGE|FINALIZED",
            "ADJUST_CHARGE|COMPLETED", "PREAUTH_CAPTURE|COMPLETED",
            "REFUND|COMPLETED", "REFUND|REFUND_INITIATED", "REFUND|REFUND_PROCESSING",
            "REFUND|REFUND_FAILED", "REFUND|FINALIZED"
    })
    void orderRecovery_blocksWhenAnyLedgerRowExists(String typeStatus) {
        String type = typeStatus.substring(0, typeStatus.indexOf('|'));
        String status = typeStatus.substring(typeStatus.indexOf('|') + 1);
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        insertPaymentOp("OP-" + seeded[0], seeded[0], type, status,
                type + ":" + seeded[0] + ":" + status, 300);

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "已有 " + typeStatus + " 记录应阻断（再写 HISTORICAL_BASE 会双算）");
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("非 HISTORICAL_BASE"),
                "应报非 HISTORICAL_BASE 记录阻断：" + ex.getMessage());
        assertOrderBlockedAndUntouched(seeded);
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_operation WHERE order_id = ?", Integer.class, seeded[0]),
                "被阻断时不得新增流水行（仍只有种子那 1 条）");
        assertEquals(0, historicalBaseRows(seeded[0]), "被阻断时不得写 HISTORICAL_BASE 标记行");
    }

    /** I（2027-01-02 复审）：HISTORICAL_BASE 异键行（不是 HISTORICAL_BASE:<orderId>）同样计数 ⇒ 中止。 */
    @Test
    @DisplayName("§B 阻断：HISTORICAL_BASE 异键行（任何幂等键至多 1 行且须全字段一致）⇒ 中止")
    void orderRecovery_blocksWhenHistoricalBaseRowHasDifferentKey() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("INSERT INTO payment_operation (operation_id, order_id, operation_type, amount_cents, "
                        + "channel, status, idempotency_key, reason) "
                        + "VALUES (?, ?, 'HISTORICAL_BASE', 300, 'HISTORICAL', 'COMPLETED', ?, ?)",
                "HBASE-" + seeded[0], seeded[0], "HISTORICAL_BASE:OTHER-KEY",
                "P0-2 恢复：历史无流水已付基数（人工核验补记；按撤回 RESOLVED/CONSUMER_WITHDRAWN:PAID）");

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "异键 HISTORICAL_BASE 行应阻断（不得再写第二条把基数累加成 600）");
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("HISTORICAL_BASE 标记行但与期望不一致"),
                "应报标记行不一致：" + ex.getMessage());
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_operation WHERE order_id = ? AND operation_type = 'HISTORICAL_BASE'",
                Integer.class, seeded[0]), "被阻断时不得再写第二条 HISTORICAL_BASE（基数仍 300 不是 600）");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_operation WHERE order_id = ? "
                        + "AND idempotency_key = ?", Integer.class, seeded[0], "HISTORICAL_BASE:" + seeded[0]),
                "被阻断时不得写标准键标记行");
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    /** I（2027-01-02 复审）：同一订单已有 2 条 HISTORICAL_BASE（任意键）⇒ 中止（基数会被重复累加）。 */
    @Test
    @DisplayName("§B 阻断：已有 2 条 HISTORICAL_BASE 标记行（任意键）⇒ 中止")
    void orderRecovery_blocksWhenTwoHistoricalBaseRows() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("INSERT INTO payment_operation (operation_id, order_id, operation_type, amount_cents, "
                        + "channel, status, idempotency_key, reason) "
                        + "VALUES (?, ?, 'HISTORICAL_BASE', 300, 'HISTORICAL', 'COMPLETED', ?, 'r1')",
                "HBASE-A-" + seeded[0], seeded[0], "HISTORICAL_BASE:" + seeded[0]);
        jdbc.update("INSERT INTO payment_operation (operation_id, order_id, operation_type, amount_cents, "
                        + "channel, status, idempotency_key, reason) "
                        + "VALUES (?, ?, 'HISTORICAL_BASE', 300, 'HISTORICAL', 'COMPLETED', ?, 'r2')",
                "HBASE-B-" + seeded[0], seeded[0], "HISTORICAL_BASE:OTHER-" + seeded[0]);

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "多行 HISTORICAL_BASE 应阻断");
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("HISTORICAL_BASE 标记行"),
                "应报多行标记行阻断：" + ex.getMessage());
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_operation WHERE order_id = ? AND operation_type = 'HISTORICAL_BASE'",
                Integer.class, seeded[0]), "被阻断时不得再加行");
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("§B 阻断：订单未付足（paid−refunded < total）⇒ 中止")
    void orderRecovery_blocksWhenUnderpaid() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("UPDATE cabinet_order SET paid_amount_cents = 200 WHERE order_id = ?", seeded[0]);
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "未付足应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("§B 阻断：订单已退款（refunded>0）⇒ 中止（已退款单不走本恢复）")
    void orderRecovery_blocksWhenRefunded() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("UPDATE cabinet_order SET refunded_cents = 100 WHERE order_id = ?", seeded[0]);
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "已退款单应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]), "被阻断时不得写审计");
    }

    @Test
    @DisplayName("§B 阻断：已存在的 HISTORICAL_BASE 标记行与期望不一致（channel/amount/reason）⇒ 中止")
    void orderRecovery_blocksWhenExistingMarkerRowDiffers() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        jdbc.update("INSERT INTO payment_operation (operation_id, order_id, operation_type, amount_cents, "
                        + "channel, status, idempotency_key, reason) "
                        + "VALUES (?, ?, 'HISTORICAL_BASE', 300, 'WECHAT', 'COMPLETED', ?, '被改过的标记行')",
                "HBASE-" + seeded[0], seeded[0], "HISTORICAL_BASE:" + seeded[0]);
        assertThrows(RuntimeException.class,
                () -> runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, false),
                "已有标记行全字段不一致应阻断");
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 阻断：未知状态（如 CANCELLED）⇒ 中止不覆盖")
    void orderRecovery_refusesUnknownStatus() {
        String[] seeded = seedOrderScenario("CANCELLED", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        assertThrows(RuntimeException.class, () -> runOrderRecoveryOk(seeded[0], seeded[1]),
                "非 PENDING/PAID 状态应阻断");
        assertEquals("CANCELLED", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(0, historicalBaseRows(seeded[0]));
        assertEquals(0, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 回滚后重试：整笔回滚不留痕迹，重试只产生一份标记行与审计")
    void orderRecovery_retryAfterRollback_succeeds() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        runOrderRecoveryInTx(seeded[0], seeded[1], 300, 1000L, 1, 300L, 270L, true);
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]),
                "回滚后状态不变");
        assertEquals(0, historicalBaseRows(seeded[0]), "回滚后不得留标记行");
        assertEquals(0, orderAuditCount(seeded[0]));

        runOrderRecoveryOk(seeded[0], seeded[1]);
        assertEquals("PAID", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, seeded[0]));
        assertEquals(1, historicalBaseRows(seeded[0]));
        assertEquals(1, orderAuditCount(seeded[0]));
    }

    @Test
    @DisplayName("§B 标记行不进任何金额口径（恢复后流水毛额仍为 0、显式基数 300）")
    void orderRecovery_markerRow_doesNotPolluteMoneyCalcs() {
        String[] seeded = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        runOrderRecoveryOk(seeded[0], seeded[1]);

        Integer charged = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount_cents), 0) FROM payment_operation WHERE order_id = ? "
                        + "AND status = 'COMPLETED' AND operation_type IN ('CHARGE','ADJUST_CHARGE','PREAUTH_CAPTURE')",
                Integer.class, seeded[0]);
        assertEquals(0, charged, "HISTORICAL_BASE 不得计入流水毛额");
        Integer base = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount_cents), 0) FROM payment_operation WHERE order_id = ? "
                        + "AND status = 'COMPLETED' AND operation_type = 'HISTORICAL_BASE'",
                Integer.class, seeded[0]);
        assertEquals(300, base, "显式历史基数 300");
    }

    @Test
    @DisplayName("§B 阻断：p0_order_recovery_expect 多于 1 行 ⇒ 中止（恰 1 行钉住目标）")
    void orderRecovery_blocksWhenExpectHasMultipleRows() {
        String[] a = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        String[] b = seedOrderScenario("PENDING", "RESOLVED", "CONSUMER_WITHDRAWN:PAID");
        TransactionTemplate tt = new TransactionTemplate(txManager);
        RuntimeException ex = assertThrows(RuntimeException.class, () -> tt.executeWithoutResult(status -> {
            jdbc.execute(sectionBCreate);
            jdbc.update(INSERT_B_EXPECT, a[0], OPERATOR, a[1], 300, 300, 0, 300, 1000L, 1, 300L, 30L, 270L, "ACCRUED");
            jdbc.update(INSERT_B_EXPECT, b[0], OPERATOR, b[1], 300, 300, 0, 300, 1000L, 1, 300L, 30L, 270L, "ACCRUED");
            jdbc.execute(sectionBDo);
        }));
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("恰 1 行"),
                "应报 expect 必须恰 1 行：" + ex.getMessage());
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM cabinet_order WHERE order_id = ?", String.class, a[0]));
        assertEquals(0, historicalBaseRows(a[0]));
        assertEquals(0, orderAuditCount(a[0]), "被阻断时不得写审计");
        assertEquals(0, orderAuditCount(b[0]), "被阻断时不得写审计");
    }
}

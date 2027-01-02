package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.mapper.MerchantSettlementBillMapper;
import com.aicabinet.trade.service.MerchantScopeService;
import com.aicabinet.trade.service.OpsExceptionService;
import com.aicabinet.trade.service.MerchantSettlementBillService;
import com.aicabinet.trade.service.PermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-1（M20，2026-12-31）真库回归：月结确认/作废只写目标列，金额与单数保持确认前快照。
 *
 * <p>原缺陷：`new MerchantSettlementBill()` patch 走 MP update(entity, wrapper)，实体
 * primitive 字段默认 0 被非空更新写库，确认后 gross/platform/merchant/order_count 全变 0。
 * 本 IT 用真实 PostgreSQL + 真实 Service + 真实 MyBatis-Plus update，钉住：
 * 确认后四数=确认前快照；错额 409；未结束账期 409；重复确认同额幂等/异额 409；作废同样不清零。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class AcceptanceP0SettlementBillSqlIT {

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
    @Autowired MerchantSettlementBillService service;
    @Autowired MerchantSettlementBillMapper billRepository;
    @Autowired OpsExceptionService opsExceptionService;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;
    @Autowired javax.sql.DataSource dataSource;
    @MockBean PermissionService permissionService;
    @MockBean MerchantScopeService merchantScopeService;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private String merchantId;
    private String billNo;

    @BeforeEach
    void seed() {
        // admin_audit_log.operator_id 有 user_info FK：补一条运营账号行（权限服务已 mock）
        jdbc.update("INSERT INTO user_info (user_id, phone_number, name) "
                + "VALUES (100000999, '19900000999', 'P0-IT-OPERATOR') "
                + "ON CONFLICT (user_id) DO NOTHING");
        merchantId = "M-P0-" + UUID.randomUUID().toString().substring(0, 8);
        billNo = "SB202611-" + merchantId;
        YearMonth period = YearMonth.of(2026, 11);
        // 全列非零（含 promotion_* 三个展示列）：primitive 列被清零的原缺陷会一次性抹平它们，
        // 断言必须逐列比真值，不能只看 gross/merchant 两列。
        jdbc.update("""
                INSERT INTO merchant_settlement_bill
                    (merchant_id, period_month, bill_no, status, order_count,
                     gross_cents, platform_cents, merchant_cents, settled_cents, pending_cents, failed_count,
                     promotion_discount_cents, platform_promotion_discount_cents,
                     merchant_promotion_discount_cents)
                VALUES (?, ?, ?, 'PENDING', 2, 1300, 10, 550, 300, 250, 1, 120, 40, 80)
                """, merchantId, period.atDay(1), billNo);
    }

    @Test
    @DisplayName("确认 550 后落 CONFIRMED 且四数=确认前快照；错额/未结束账期/重复异额均 409")
    void confirm_preservesSnapshot_andNegativeGuards() {
        // 错额 409，不改库
        ResponseStatusException wrongAmount = assertThrows(ResponseStatusException.class,
                () -> service.confirm(100000999L, billNo, 551L));
        assertEquals(HttpStatus.CONFLICT, wrongAmount.getStatusCode());
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM merchant_settlement_bill WHERE bill_no=?", String.class, billNo));

        // 正确金额确认 200：金额/单数必须保持 1300/10/550/2（原缺陷全 0）
        MerchantSettlementBill confirmed = service.confirm(100000999L, billNo, 550L);
        assertEquals("CONFIRMED", confirmed.getStatus());
        assertNotNull(confirmed.getConfirmedAt());
        var row = jdbc.queryForMap("""
                SELECT status, order_count, gross_cents, platform_cents, merchant_cents, confirmed_at,
                       settled_cents, pending_cents, failed_count,
                       promotion_discount_cents, platform_promotion_discount_cents,
                       merchant_promotion_discount_cents
                FROM merchant_settlement_bill WHERE bill_no=?
                """, billNo);
        assertEquals("CONFIRMED", row.get("status"));
        assertEquals(2, ((Number) row.get("order_count")).intValue());
        assertEquals(1300L, ((Number) row.get("gross_cents")).longValue());
        assertEquals(10L, ((Number) row.get("platform_cents")).longValue());
        assertEquals(550L, ((Number) row.get("merchant_cents")).longValue());
        assertNotNull(row.get("confirmed_at"));
        // P1-8：settled/pending/failed 与 promotion_* 逐列比真值（原缺陷会把 primitive 列全写 0）
        assertEquals(300L, ((Number) row.get("settled_cents")).longValue());
        assertEquals(250L, ((Number) row.get("pending_cents")).longValue());
        assertEquals(1, ((Number) row.get("failed_count")).intValue());
        assertEquals(120L, ((Number) row.get("promotion_discount_cents")).longValue());
        assertEquals(40L, ((Number) row.get("platform_promotion_discount_cents")).longValue());
        assertEquals(80L, ((Number) row.get("merchant_promotion_discount_cents")).longValue());

        // 重复确认同额幂等（不再写 confirmed_at/审计，金额不变）
        Object confirmedAt = row.get("confirmed_at");
        MerchantSettlementBill replay = service.confirm(100000999L, billNo, 550L);
        assertEquals("CONFIRMED", replay.getStatus());
        assertEquals(confirmedAt, jdbc.queryForObject(
                "SELECT confirmed_at FROM merchant_settlement_bill WHERE bill_no=?", Object.class, billNo));
        // 重复确认异额 409（不得静默返回）
        ResponseStatusException replayMismatch = assertThrows(ResponseStatusException.class,
                () -> service.confirm(100000999L, billNo, 0L));
        assertEquals(HttpStatus.CONFLICT, replayMismatch.getStatusCode());
    }

    @Test
    @DisplayName("未结束账期（本月）确认 409；作废只改 status 不清零金额")
    void currentPeriodConfirmRejected_andVoidPreservesAmounts() {
        String currentMerchant = "M-CUR-" + UUID.randomUUID().toString().substring(0, 8);
        String currentBillNo = "SB" + YearMonth.now(ZONE).toString().replace("-", "") + "-" + currentMerchant;
        jdbc.update("""
                INSERT INTO merchant_settlement_bill
                    (merchant_id, period_month, bill_no, status, order_count,
                     gross_cents, platform_cents, merchant_cents)
                VALUES (?, ?, ?, 'PENDING', 4, 1300, 4, 1296)
                """, currentMerchant, YearMonth.now(ZONE).atDay(1), currentBillNo);

        ResponseStatusException current = assertThrows(ResponseStatusException.class,
                () -> service.confirm(100000999L, currentBillNo, 1296L));
        assertEquals(HttpStatus.CONFLICT, current.getStatusCode());
        assertTrue(current.getReason() != null && current.getReason().contains("尚未结束"));

        // 上月 PENDING 单作废：status=VOIDED 且四数仍为 1300/10/550/2
        service.voidBill(100000999L, billNo, "P0-1 IT 作废不清零");
        var row = jdbc.queryForMap("""
                SELECT status, order_count, gross_cents, platform_cents, merchant_cents,
                       settled_cents, pending_cents, failed_count,
                       promotion_discount_cents, platform_promotion_discount_cents,
                       merchant_promotion_discount_cents
                FROM merchant_settlement_bill WHERE bill_no=?
                """, billNo);
        assertEquals("VOIDED", row.get("status"));
        assertEquals(2, ((Number) row.get("order_count")).intValue());
        assertEquals(1300L, ((Number) row.get("gross_cents")).longValue());
        assertEquals(10L, ((Number) row.get("platform_cents")).longValue());
        assertEquals(550L, ((Number) row.get("merchant_cents")).longValue());
        assertEquals(300L, ((Number) row.get("settled_cents")).longValue());
        assertEquals(250L, ((Number) row.get("pending_cents")).longValue());
        assertEquals(1, ((Number) row.get("failed_count")).intValue());
        assertEquals(120L, ((Number) row.get("promotion_discount_cents")).longValue());
        assertEquals(40L, ((Number) row.get("platform_promotion_discount_cents")).longValue());
        assertEquals(80L, ((Number) row.get("merchant_promotion_discount_cents")).longValue());
    }

    /**
     * P1-8：重建（upsertSnapshot）对 CONFIRMED/VOIDED 冻结——真库 SQL 的
     * {@code WHERE status NOT IN ('CONFIRMED','VOIDED')} 必须挡住，金额保持确认时快照；
     * PENDING 单则照常被刷新（证明 SQL 判据本身生效，不是「什么都不更新」的假绿）。
     */
    @Test
    @DisplayName("真库 upsertSnapshot：CONFIRMED 冻结不刷新，PENDING 照常刷新")
    void rebuild_frozenForConfirmed_refreshesPending() {
        service.confirm(100000999L, billNo, 550L);

        MerchantSettlementBill frozenRow = new MerchantSettlementBill();
        frozenRow.setMerchantId(merchantId);
        frozenRow.setPeriodMonth(YearMonth.of(2026, 11).atDay(1));
        frozenRow.setBillNo(billNo);
        frozenRow.setStatus("PENDING");
        frozenRow.setComputedAt(Instant.now());
        frozenRow.setOrderCount(99);
        frozenRow.setGrossCents(9999);
        frozenRow.setPlatformCents(999);
        frozenRow.setMerchantCents(9000);
        frozenRow.setSettledCents(1);
        frozenRow.setPendingCents(2);
        frozenRow.setFailedCount(7);
        frozenRow.setPromotionDiscountCents(3);
        frozenRow.setPlatformPromotionDiscountCents(4);
        frozenRow.setMerchantPromotionDiscountCents(5);

        assertEquals(0, billRepository.upsertSnapshot(frozenRow), "CONFIRMED 单不得被重建覆盖");
        var afterFrozen = jdbc.queryForMap("""
                SELECT status, order_count, gross_cents, platform_cents, merchant_cents,
                       settled_cents, pending_cents, failed_count,
                       promotion_discount_cents, platform_promotion_discount_cents,
                       merchant_promotion_discount_cents
                FROM merchant_settlement_bill WHERE bill_no=?
                """, billNo);
        assertEquals("CONFIRMED", afterFrozen.get("status"));
        assertEquals(2, ((Number) afterFrozen.get("order_count")).intValue());
        assertEquals(1300L, ((Number) afterFrozen.get("gross_cents")).longValue());
        assertEquals(550L, ((Number) afterFrozen.get("merchant_cents")).longValue());
        assertEquals(300L, ((Number) afterFrozen.get("settled_cents")).longValue());
        assertEquals(120L, ((Number) afterFrozen.get("promotion_discount_cents")).longValue());

        // PENDING 对照：同一 SQL 必须能刷新（防「WHERE 恒假」假绿）
        String pendingMerchant = "M-PEND-" + UUID.randomUUID().toString().substring(0, 8);
        String pendingBillNo = "SB202611-" + pendingMerchant;
        jdbc.update("""
                INSERT INTO merchant_settlement_bill
                    (merchant_id, period_month, bill_no, status, order_count,
                     gross_cents, platform_cents, merchant_cents)
                VALUES (?, ?, ?, 'PENDING', 1, 100, 0, 100)
                """, pendingMerchant, YearMonth.of(2026, 11).atDay(1), pendingBillNo);
        MerchantSettlementBill refresh = new MerchantSettlementBill();
        refresh.setMerchantId(pendingMerchant);
        refresh.setPeriodMonth(YearMonth.of(2026, 11).atDay(1));
        refresh.setBillNo(pendingBillNo);
        refresh.setStatus("PENDING");
        refresh.setComputedAt(Instant.now());
        refresh.setOrderCount(3);
        refresh.setGrossCents(2100);
        refresh.setPlatformCents(21);
        refresh.setMerchantCents(2079);
        refresh.setSettledCents(7);
        refresh.setPendingCents(8);
        refresh.setFailedCount(9);
        refresh.setPromotionDiscountCents(11);
        refresh.setPlatformPromotionDiscountCents(12);
        refresh.setMerchantPromotionDiscountCents(13);
        assertEquals(1, billRepository.upsertSnapshot(refresh), "PENDING 单必须被重建刷新");
        var afterRefresh = jdbc.queryForMap("""
                SELECT order_count, gross_cents, merchant_cents, settled_cents, pending_cents,
                       failed_count, promotion_discount_cents
                FROM merchant_settlement_bill WHERE bill_no=?
                """, pendingBillNo);
        assertEquals(3, ((Number) afterRefresh.get("order_count")).intValue());
        assertEquals(2100L, ((Number) afterRefresh.get("gross_cents")).longValue());
        assertEquals(2079L, ((Number) afterRefresh.get("merchant_cents")).longValue());
        assertEquals(7L, ((Number) afterRefresh.get("settled_cents")).longValue());
        assertEquals(8L, ((Number) afterRefresh.get("pending_cents")).longValue());
        assertEquals(9, ((Number) afterRefresh.get("failed_count")).intValue());
        assertEquals(11L, ((Number) afterRefresh.get("promotion_discount_cents")).longValue());
    }

    /**
     * P1-1（复审）：HIGH 异常走独立事务上报 —— 主事务回滚后 HIGH 卡仍落盘可追踪；
     * 同事务 report(...) 会随回滚丢失（对照）；重复触发复用同一张卡（不重复建卡）。
     */
    @Test
    @DisplayName("P1-1：主事务回滚后独立 HIGH 卡仍在；同事务 report 被回滚；重复触发只一张卡")
    void highReport_survivesMainTxRollback_andDedups() {
        String scope = "it-scope-" + UUID.randomUUID();
        var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, 100000999L);
        org.springframework.transaction.support.TransactionTemplate tt =
                new org.springframework.transaction.support.TransactionTemplate(txManager);

        // 主事务里：独立 HIGH 上报 + 同事务 report，然后整笔回滚
        tt.executeWithoutResult(status -> {
            opsExceptionService.reportHighIndependent("REFUND_HISTORICAL_NO_LEDGER", refs, scope,
                    "历史无流水已付单退款需人工处置", "P1-1 独立事务上报验证");
            opsExceptionService.report("REFUND_HISTORICAL_NO_LEDGER", "HIGH", refs,
                    "same-tx", "同事务上报应随回滚丢失");
            status.setRollbackOnly();
        });

        Integer independent = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ops_exception WHERE exception_type = 'REFUND_HISTORICAL_NO_LEDGER' "
                        + "AND dedup_key = ?", Integer.class, "REFUND_HISTORICAL_NO_LEDGER:" + scope);
        assertEquals(1, independent, "独立事务上报的 HIGH 卡必须存活（主事务回滚不影响）");

        Integer sameTx = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ops_exception WHERE exception_type = 'REFUND_HISTORICAL_NO_LEDGER' "
                        + "AND dedup_key = ?", Integer.class, "REFUND_HISTORICAL_NO_LEDGER:100000999");
        assertEquals(0, sameTx, "同事务 report(...) 随主事务回滚丢失（这正是要修的缺陷）");

        // 重复触发：同 type+scope 复用同一张卡（occurrence 累加，不新建卡）
        tt.executeWithoutResult(status -> opsExceptionService.reportHighIndependent(
                "REFUND_HISTORICAL_NO_LEDGER", refs, scope, "重复触发", "第二次上报"));
        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ops_exception WHERE exception_type = 'REFUND_HISTORICAL_NO_LEDGER' "
                        + "AND dedup_key = ?", Integer.class, "REFUND_HISTORICAL_NO_LEDGER:" + scope);
        assertEquals(1, rows, "重复触发不得重复建卡");
        Integer occ = jdbc.queryForObject(
                "SELECT occurrence_count FROM ops_exception WHERE dedup_key = ?", Integer.class,
                "REFUND_HISTORICAL_NO_LEDGER:" + scope);
        assertEquals(2, occ, "重复触发只累加出现次数");
    }

    /**
     * B（2026-12-31 第三轮复审）真 PG 持锁回归：外层事务正持 {@code cabinet_order} 行锁时，
     * 独立事务 HIGH 上报的外键检查（FOR KEY SHARE）会被外层 FOR UPDATE 挡住 ——
     * 旧实现会「内层等锁、外层等内层」挂死（PG 检测不到这种应用级死锁）并丢卡。
     * 现在：带外键列路径 lock_timeout 250ms 快速失败 → 降级为去外键列上报（同一 dedup_key，
     * 标识写 detail）⇒ 不挂死、卡落盘、仍可按订单号检索；无锁时仍写全外键列。
     */
    @Test
    @DisplayName("行锁占用下 HIGH 独立上报不挂死、降级落卡；无锁时外键列照写")
    void highReport_whenOuterTxHoldsRowLock_doesNotDeadlock_andStillLands() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String sessionId = "S-LK-" + suffix;
        String orderId = "O-LK-" + suffix;
        jdbc.update("INSERT INTO device_info (device_id, device_name, device_type) "
                + "VALUES ('CAB-001', 'P0 IT 柜', 'AI_CABINET_V1') ON CONFLICT (device_id) DO NOTHING");
        jdbc.update("INSERT INTO shopping_session (session_id, user_id, device_id, state) "
                + "VALUES (?, 10001, 'CAB-001', 'COMPLETED') ON CONFLICT (session_id) DO NOTHING", sessionId);
        jdbc.update("INSERT INTO cabinet_order (order_id, session_id, user_id, device_id, "
                + "total_amount_cents, status) VALUES (?, ?, 10001, 'CAB-001', 1000, 'PAID')", orderId, sessionId);

        var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs(
                "CAB-001", sessionId, orderId, 100000999L);
        String scope = "lk-" + suffix;
        String cardId;

        try (java.sql.Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (java.sql.PreparedStatement ps = holder.prepareStatement(
                    "SELECT order_id FROM cabinet_order WHERE order_id = ? FOR UPDATE")) {
                ps.setString(1, orderId);
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "行锁持有方应能锁到订单行");
                }
            }
            long t0 = System.currentTimeMillis();
            var dto = opsExceptionService.reportHighIndependent("REFUND_HISTORICAL_NO_LEDGER", refs, scope,
                    "行锁占用下的 HIGH 上报", "P0-B 持锁回归");
            cardId = dto == null ? null : dto.exceptionId();
            long elapsed = System.currentTimeMillis() - t0;

            assertNotNull(dto, "行锁占用时 HIGH 卡仍必须落盘（不得挂死/丢卡）");
            assertTrue(elapsed < 5000, "不得等锁挂死，实际耗时(ms)=" + elapsed);

            var row = jdbc.queryForMap(
                    "SELECT order_id, session_id, device_id, user_id, detail FROM ops_exception WHERE dedup_key = ?",
                    "REFUND_HISTORICAL_NO_LEDGER:" + scope);
            assertNull(row.get("order_id"), "降级上报不得写被锁行的外键列");
            assertNull(row.get("session_id"), "降级上报不得写会话外键列");
            assertTrue(((String) row.get("detail")).contains("orderId=" + orderId), "detail 保留订单标识");
            assertTrue(((String) row.get("detail")).contains("sessionId=" + sessionId), "detail 保留会话标识");

            holder.rollback();
        }

        // 外层回滚后卡仍在（独立事务已提交）
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ops_exception WHERE dedup_key = ?", Integer.class,
                "REFUND_HISTORICAL_NO_LEDGER:" + scope), "外层事务回滚不影响独立 HIGH 卡");

        // B 自愈①：降级卡外键列为 NULL ⇒ 商户范围（device_id ∈ allowedDeviceIds）看不到它。
        long merchantOp = 100000999L;
        org.mockito.Mockito.lenient().when(merchantScopeService.allowedDeviceIds(merchantOp))
                .thenReturn(java.util.Set.of("CAB-001"));
        org.mockito.Mockito.lenient().when(merchantScopeService.isGlobalScope(merchantOp)).thenReturn(false);
        var hidden = opsExceptionService.list(merchantOp, "OPEN", null, false, 0, 50);
        assertNotNull(cardId, "降级卡应有 exceptionId");
        assertEquals(0, hidden.items().stream()
                .filter(d -> cardId.equals(d.exceptionId())).count(),
                "降级卡 device_id=NULL，商户范围（仅 CAB-001）看不到 —— 所以必须回填");

        // B 自愈②：行锁释放后同 scope 再上报（去重命中）⇒ 外键列回填（只补空），卡变为商户范围可见
        var backfilled = opsExceptionService.reportHighIndependent("REFUND_HISTORICAL_NO_LEDGER", refs,
                scope, "行锁释放后同 scope 再上报", "B 自愈回填");
        assertNotNull(backfilled, "去重命中复用原卡");
        var healed = jdbc.queryForMap(
                "SELECT order_id, session_id, device_id, user_id FROM ops_exception WHERE dedup_key = ?",
                "REFUND_HISTORICAL_NO_LEDGER:" + scope);
        assertEquals(orderId, healed.get("order_id"), "去重命中回填 order_id");
        assertEquals(sessionId, healed.get("session_id"), "去重命中回填 session_id");
        assertEquals("CAB-001", healed.get("device_id"), "去重命中回填 device_id");
        assertEquals(merchantOp, ((Number) healed.get("user_id")).longValue(), "去重命中回填 user_id");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM ops_exception WHERE dedup_key = ?", Integer.class,
                "REFUND_HISTORICAL_NO_LEDGER:" + scope), "回填不得新建第二张卡（同 dedup_key 复用）");

        var visible = opsExceptionService.list(merchantOp, "OPEN", null, false, 0, 50);
        assertEquals(1, visible.items().stream()
                .filter(d -> cardId.equals(d.exceptionId())).count(),
                "回填后商户范围（CAB-001）可见该卡");

        // 正例：无行锁时走正常路径，外键列照写（降级只在被挡时发生）
        String scope2 = "lk2-" + suffix;
        var dto2 = opsExceptionService.reportHighIndependent("REFUND_HISTORICAL_NO_LEDGER", refs, scope2,
                "无锁时的 HIGH 上报", "P0-B 无锁正例");
        assertNotNull(dto2);
        var row2 = jdbc.queryForMap(
                "SELECT order_id, session_id, detail FROM ops_exception WHERE dedup_key = ?",
                "REFUND_HISTORICAL_NO_LEDGER:" + scope2);
        assertEquals(orderId, row2.get("order_id"), "无锁时外键列照写（不无脑降级）");
        assertEquals(sessionId, row2.get("session_id"));
        assertTrue(!((String) row2.get("detail")).contains("降级上报"), "无锁时不带降级标记");
    }
}

package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V677 商户端下架标记（device_sku_inventory.off_shelf_at / off_shelf_scope）真库回归：
 *
 * <ul>
 *   <li>CAS 幂等：置/清标记的 SQL 谓词（off_shelf_at IS NULL / IS NOT NULL + scope='STORE'）只生效一次；</li>
 *   <li>全店上架不复活此前单柜下架的柜（scope 过滤只在 SQL 里，mock 测不到）；</li>
 *   <li>并发双提交只生效一次（两个独立事务同时 CAS，只有一个拿到 1）；</li>
 *   <li>低库存 SQL 谓词（onShelfSkuOnly）排除已下架行；</li>
 *   <li>迁移 V677 的权限种子与列存在（Flyway 在测试容器里全量跑过）。</li>
 * </ul>
 *
 * <p>不写库的"库存/价格不被改动"由服务层单测 + 本 IT 的 quantity 断言共同钉住。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class MerchantSkuShelfSqlIT {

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

    private static final String DEV1 = "IT-SHELF-DEV1";
    private static final String DEV2 = "IT-SHELF-DEV2";
    private static final String SKU = "IT-SHELF-SKU";
    private static final Long USER = 990777L;

    @Autowired
    private DeviceSkuInventoryMapper inventoryRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager txManager;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("INSERT INTO merchant (merchant_id, merchant_name) VALUES (?, ?)"
                + " ON CONFLICT (merchant_id) DO NOTHING", "IT-SHELF-MCH", "IT下架商户");
        jdbcTemplate.update("INSERT INTO device_info (device_id, device_name, merchant_id) VALUES (?, ?, ?)"
                + " ON CONFLICT (device_id) DO NOTHING", DEV1, "IT下架柜1", "IT-SHELF-MCH");
        jdbcTemplate.update("INSERT INTO device_info (device_id, device_name, merchant_id) VALUES (?, ?, ?)"
                + " ON CONFLICT (device_id) DO NOTHING", DEV2, "IT下架柜2", "IT-SHELF-MCH");
        jdbcTemplate.update("INSERT INTO sku_catalog (sku_id, sku_name, price_cents, status) VALUES (?, ?, ?, ?)"
                + " ON CONFLICT (sku_id) DO NOTHING", SKU, "IT下架商品", 350, "ACTIVE");
        jdbcTemplate.update("DELETE FROM device_sku_inventory WHERE device_id IN (?, ?)", DEV1, DEV2);
        // DEV1：有货且低于阈值（进低库存面）；DEV2：无货
        jdbcTemplate.update("INSERT INTO device_sku_inventory (device_id, sku_id, quantity, capacity, low_threshold)"
                + " VALUES (?, ?, 5, 10, 5)", DEV1, SKU);
        jdbcTemplate.update("INSERT INTO device_sku_inventory (device_id, sku_id, quantity, capacity, low_threshold)"
                + " VALUES (?, ?, 0, 10, 2)", DEV2, SKU);
    }

    private DeviceSkuInventory row(String deviceId) {
        return inventoryRepository.findById(new com.aicabinet.trade.domain.DeviceSkuInventoryId(deviceId, SKU))
                .orElseThrow();
    }

    @Test
    void markAndClear_areCasIdempotent_andNeverTouchQuantity() {
        Instant now = Instant.now();
        assertEquals(1, inventoryRepository.markOffShelf(DEV1, SKU, "CABINET", USER, now));
        // 重复下架：谓词 off_shelf_at IS NULL 不再命中
        assertEquals(0, inventoryRepository.markOffShelf(DEV1, SKU, "CABINET", USER, now));

        DeviceSkuInventory off = row(DEV1);
        assertTrue(off.isOffShelf());
        assertEquals("CABINET", off.getOffShelfScope());
        assertEquals(USER, off.getOffShelfByUserId());
        assertEquals(5, off.getQuantity(), "下架不销毁账面库存");

        // 单柜上架（onlyStore=false）：清该行任意下架标记
        assertEquals(1, inventoryRepository.clearOffShelf(DEV1, SKU, false));
        assertEquals(0, inventoryRepository.clearOffShelf(DEV1, SKU, false));
        DeviceSkuInventory on = row(DEV1);
        assertFalse(on.isOffShelf());
        assertNull(on.getOffShelfScope());
        assertNull(on.getOffShelfByUserId());
        assertEquals(5, on.getQuantity(), "上架恢复下架前库存量");
    }

    @Test
    void storeOnShelf_neverRevivesCabinetScopedRow() {
        Instant now = Instant.now();
        assertEquals(1, inventoryRepository.markOffShelf(DEV1, SKU, "CABINET", USER, now));
        assertEquals(1, inventoryRepository.markOffShelf(DEV2, SKU, "STORE", USER, now));

        // 全店上架（onlyStore=true）只清 STORE 行
        assertEquals(0, inventoryRepository.clearOffShelf(DEV1, SKU, true),
                "此前单柜下架的柜不得被全店上架复活");
        assertEquals(1, inventoryRepository.clearOffShelf(DEV2, SKU, true));

        assertTrue(row(DEV1).isOffShelf());
        assertEquals("CABINET", row(DEV1).getOffShelfScope());
        assertFalse(row(DEV2).isOffShelf());
        // 再对 DEV2 全店上架：幂等 0 行
        assertEquals(0, inventoryRepository.clearOffShelf(DEV2, SKU, true));
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void concurrentDoubleSubmit_onlyOneTransactionWins() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = List.of(
                    pool.submit(() -> tx.execute(status -> {
                        awaitQuietly(start);
                        int n = inventoryRepository.markOffShelf(DEV1, SKU, "STORE", USER, Instant.now());
                        // 持锁窗口：让另一个事务在这条行锁上等待，提交后按新版本重评谓词
                        sleepQuietly(120);
                        return n;
                    })),
                    pool.submit(() -> tx.execute(status -> {
                        awaitQuietly(start);
                        sleepQuietly(20);
                        return inventoryRepository.markOffShelf(DEV1, SKU, "STORE", USER, Instant.now());
                    })));
            start.countDown();
            int total = 0;
            for (Future<Integer> f : futures) {
                total += f.get(20, TimeUnit.SECONDS);
            }
            assertEquals(1, total, "并发双提交只生效一次（败者 CAS 0 行 ⇒ alreadyOffShelf，不重复写审计）");
            assertTrue(row(DEV1).isOffShelf());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void restockIncrease_doesNotReviveOffShelfRow() {
        assertEquals(1, inventoryRepository.markOffShelf(DEV1, SKU, "CABINET", USER, Instant.now()));
        // 补货入库走增量累加原语（与 ReplenishmentService/InventoryService 同一条）：只加 quantity，不动下架标记
        assertEquals(1, inventoryRepository.increaseQuantityAtomic(DEV1, SKU, 2));
        DeviceSkuInventory after = row(DEV1);
        assertTrue(after.isOffShelf(), "补货完成不得静默把已下架行复活为可售");
        assertEquals(7, after.getQuantity(), "补货入库回账面（5+2），但行仍为下架态");
        assertEquals("CABINET", after.getOffShelfScope());
    }

    @Test
    void lowStockSqlPredicate_excludesOffShelfRow() {
        List<DeviceSkuInventory> beforeRows = inventoryRepository.findLowStockByDeviceIds(List.of(DEV1));
        List<String> before = beforeRows.stream().map(DeviceSkuInventory::getSkuId).toList();
        assertTrue(before.contains(SKU), "在售低库存行应命中低库存 SQL 谓词");
        assertTrue(beforeRows.stream().allMatch(r -> r.getOffShelfAt() == null),
                "inventorySelectEffective 须含 off_shelf_at 列且在售行映射为 null");

        assertEquals(1, inventoryRepository.markOffShelf(DEV1, SKU, "CABINET", USER, Instant.now()));
        List<String> after = inventoryRepository.findLowStockByDeviceIds(List.of(DEV1)).stream()
                .map(DeviceSkuInventory::getSkuId).toList();
        assertFalse(after.contains(SKU), "已下架行不得再进低库存/缺货待办");
    }

    @Test
    void migrationV677_seedsColumnsAndPermissions() {
        Integer cols = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'device_sku_inventory'"
                        + " AND column_name IN ('off_shelf_at', 'off_shelf_scope', 'off_shelf_by_user_id')",
                Integer.class);
        assertEquals(3, cols);
        List<String> codes = jdbcTemplate.queryForList(
                "SELECT perm_code FROM ops_permission WHERE perm_code IN"
                        + " ('merchant:pricing:off-shelf', 'merchant:pricing:on-shelf') ORDER BY perm_code",
                String.class);
        assertEquals(List.of("merchant:pricing:off-shelf", "merchant:pricing:on-shelf"), codes);
        // 按 perm_code 分组断言：每个权限码的授权角色集合非空且恰为 {merchant}
        // （不能只做扁平列表 allMatch：空集 allMatch 恒真、只授一个码也会漏过另一个码为空）。
        // ops_role 实际 role_key 为 merchant（V35 建；merchant_admin 仅存量异名别名口径，V673 已核实新库无此行）。
        List<String[]> pairs = jdbcTemplate.query(
                "SELECT p.perm_code, r.role_key FROM ops_role_permission rp"
                        + " JOIN ops_role r ON r.role_id = rp.role_id"
                        + " JOIN ops_permission p ON p.permission_id = rp.permission_id"
                        + " WHERE p.perm_code IN ('merchant:pricing:off-shelf', 'merchant:pricing:on-shelf')"
                        + " ORDER BY p.perm_code, r.role_key",
                (rs, rowNum) -> new String[] {rs.getString(1), rs.getString(2)});
        java.util.Map<String, java.util.Set<String>> byPerm = new java.util.HashMap<>();
        for (String[] pair : pairs) {
            byPerm.computeIfAbsent(pair[0], k -> new java.util.HashSet<>()).add(pair[1]);
        }
        assertEquals(java.util.Set.of("merchant:pricing:off-shelf", "merchant:pricing:on-shelf"),
                byPerm.keySet(), "两个权限码都必须各自有授权记录，不允许其中一码零授权");
        for (String code : List.of("merchant:pricing:off-shelf", "merchant:pricing:on-shelf")) {
            java.util.Set<String> roles = byPerm.get(code);
            assertTrue(roles != null && !roles.isEmpty(), code + " 授权角色不能为空集");
            assertEquals(java.util.Set.of("merchant"), roles,
                    code + " 只能默认授商户管理员角色 merchant，不得授店员/店长/补货员等角色");
        }
    }

    @Test
    void batchOffShelfQuery_emptyOrNullDeviceIds_areSafeAndReturnEmpty() {
        assertTrue(inventoryRepository.findOffShelfRowsByDeviceIds(List.of()).isEmpty(),
                "空集合守卫不得拼出 IN () 语法错，应直接返回空");
        assertTrue(inventoryRepository.findOffShelfRowsByDeviceIds(null).isEmpty(),
                "null deviceIds 同样安全返回空");
        assertEquals(1, inventoryRepository.markOffShelf(DEV1, SKU, "STORE", USER, Instant.now()));
        assertEquals(1, inventoryRepository.findOffShelfRowsByDeviceIds(List.of(DEV1, DEV2)).size());
    }

    @Test
    void findRowsByDeviceIdsAndSkuId_filtersInSqlAndGuardsEmptyInput() {
        jdbcTemplate.update("INSERT INTO sku_catalog (sku_id, sku_name, price_cents, status) VALUES (?, ?, ?, ?)"
                + " ON CONFLICT (sku_id) DO NOTHING", "IT-SHELF-OTHER-SKU", "IT其它商品", 350, "ACTIVE");
        jdbcTemplate.update("INSERT INTO device_sku_inventory (device_id, sku_id, quantity, capacity, low_threshold)"
                + " VALUES (?, ?, 9, 10, 2)", DEV1, "IT-SHELF-OTHER-SKU");

        List<DeviceSkuInventory> onlySku = inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of(DEV1, DEV2), SKU);
        assertEquals(2, onlySku.size());
        assertTrue(onlySku.stream().allMatch(r -> SKU.equals(r.getSkuId())));
        assertTrue(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of(), SKU).isEmpty());
        assertTrue(inventoryRepository.findRowsByDeviceIdsAndSkuId(List.of(DEV1), "NO-SUCH-SKU").isEmpty());
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseBinStock;
import com.aicabinet.trade.domain.WarehouseInventory;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class WarehouseBinFullChainSqlIT {

    private static final String WH_A = "WH-BIN-FULL-A";
    private static final String WH_B = "WH-BIN-FULL-B";
    private static final String SKU = "SKU-BIN-FULL";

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
    @Autowired private WarehouseService warehouseService;

    private long binA;
    private long binB;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM warehouse_movement WHERE warehouse_id IN (?, ?)", WH_A, WH_B);
        jdbc.update("DELETE FROM warehouse_bin_stock WHERE bin_id IN "
                + "(SELECT bin_id FROM warehouse_bin WHERE warehouse_id IN (?, ?))", WH_A, WH_B);
        jdbc.update("DELETE FROM warehouse_bin WHERE warehouse_id IN (?, ?)", WH_A, WH_B);
        jdbc.update("DELETE FROM warehouse_manager WHERE warehouse_id IN (?, ?)", WH_A, WH_B);
        jdbc.update("DELETE FROM warehouse_inventory WHERE warehouse_id IN (?, ?)", WH_A, WH_B);
        jdbc.update("DELETE FROM sku_catalog WHERE sku_id = ?", SKU);
        jdbc.update("DELETE FROM warehouse WHERE warehouse_id IN (?, ?)", WH_A, WH_B);
        jdbc.update("DELETE FROM user_info WHERE user_id = 9901");

        jdbc.update("INSERT INTO user_info (user_id, phone_number) VALUES (9901, '13900009901')");
        jdbc.update("INSERT INTO warehouse (warehouse_id, warehouse_name, manager_user_id) VALUES (?, '货位全链 A', 9901)", WH_A);
        jdbc.update("INSERT INTO warehouse (warehouse_id, warehouse_name) VALUES (?, '货位全链 B')", WH_B);
        jdbc.update("INSERT INTO warehouse_manager (warehouse_id, user_id) VALUES (?, 9901)", WH_A);
        jdbc.update("INSERT INTO sku_catalog (sku_id, sku_name, price_cents) VALUES (?, '货位全链商品', 100)", SKU);
        jdbc.update("INSERT INTO warehouse_inventory "
                + "(warehouse_id, sku_id, batch_no, expiry_date, quantity) VALUES (?, ?, 'B1', ?, 10)",
                WH_A, SKU, LocalDate.now().plusDays(30));
        binA = jdbc.queryForObject("INSERT INTO warehouse_bin (warehouse_id, bin_code, bin_name, status) "
                + "VALUES (?, 'A-01', 'A1', 'ACTIVE') RETURNING bin_id", Long.class, WH_A);
        binB = jdbc.queryForObject("INSERT INTO warehouse_bin (warehouse_id, bin_code, bin_name, status) "
                + "VALUES (?, 'B-01', 'B1', 'ACTIVE') RETURNING bin_id", Long.class, WH_B);
        jdbc.update("INSERT INTO warehouse_bin_stock "
                + "(bin_id, sku_id, batch_no, expiry_date, quantity) VALUES (?, ?, 'B1', ?, 10)",
                binA, SKU, LocalDate.now().plusDays(30));
    }

    @Test
    void returnPurchaseStock_updatesTotalBinAndMovementTogether() {
        warehouseService.returnPurchaseStock(WH_A, SKU, "B1", 3, binA, 9901L,
                "PURCHASE_RETURN", "RET-BIN-FULL");

        assertEquals(7, totalQty());
        assertEquals(7, binQty(binA));
        assertEquals(binA, jdbc.queryForObject(
                "SELECT bin_id FROM warehouse_movement WHERE warehouse_id = ? AND movement_type = 'PURCHASE_RETURN'",
                Long.class, WH_A));
    }

    @Test
    void adjustStocktake_updatesTotalAndBinTogether() {
        warehouseService.adjustStocktake(new WarehouseService.StocktakeAdjustCommand(
                WH_A, new WarehouseService.LotSpec(SKU, "B1", null, LocalDate.now().plusDays(30)),
                7, binA, 9901L, 1L, null));

        assertEquals(7, totalQty());
        assertEquals(7, binQty(binA));
        assertEquals(binA, jdbc.queryForObject(
                "SELECT bin_id FROM warehouse_movement WHERE warehouse_id = ? AND movement_type = 'STOCKTAKE'",
                Long.class, WH_A));
    }

    @Test
    void adjustStocktake_multiBin_usesCountedBinAsBaseline() {
        long secondBin = jdbc.queryForObject("INSERT INTO warehouse_bin (warehouse_id, bin_code, bin_name, status) "
                + "VALUES (?, 'A-02', 'A2', 'ACTIVE') RETURNING bin_id", Long.class, WH_A);
        jdbc.update("UPDATE warehouse_bin_stock SET quantity = 5 WHERE bin_id = ?", binA);
        jdbc.update("INSERT INTO warehouse_bin_stock (bin_id, sku_id, batch_no, expiry_date, quantity) "
                + "VALUES (?, ?, 'B1', ?, 5)", secondBin, SKU, LocalDate.now().plusDays(30));

        warehouseService.adjustStocktake(new WarehouseService.StocktakeAdjustCommand(
                WH_A, new WarehouseService.LotSpec(SKU, "B1", null, LocalDate.now().plusDays(30)),
                7, binA, 9901L, 2L, null));

        assertEquals(12, totalQty());
        assertEquals(7, binQty(binA));
        assertEquals(5, binQty(secondBin));
    }

    @Test
    void binInbound_quantityOverflow_isRejectedWithoutChangingEitherLedger() {
        jdbc.update("UPDATE warehouse_inventory SET quantity = 1 WHERE warehouse_id = ? AND sku_id = ? AND batch_no = 'B1'",
                WH_A, SKU);
        jdbc.update("UPDATE warehouse_bin_stock SET quantity = 1 WHERE bin_id = ?", binA);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                        WH_A, new WarehouseService.LotSpec(SKU, "B1", null, null),
                        Integer.MAX_VALUE, binA, 9901L, "BIN_INBOUND", "overflow")));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        assertEquals(1, totalQty());
        assertEquals(1, binQty(binA));
    }

    @Test
    void binFromAnotherWarehouse_isRejectedWithoutChangingEitherLedger() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> warehouseService.binStockChange(new WarehouseService.BinStockChangeCommand(
                        WH_A, new WarehouseService.LotSpec(SKU, "B1", null, null),
                        -1, binB, 9901L, "TRANSFER_OUT", "9")));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        assertEquals(10, totalQty());
        assertEquals(10, binQty(binA));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM warehouse_movement WHERE warehouse_id = ?", Integer.class, WH_A));
    }

    private int totalQty() {
        return jdbc.queryForObject("SELECT quantity FROM warehouse_inventory WHERE warehouse_id = ? AND sku_id = ? AND batch_no = 'B1'",
                Integer.class, WH_A, SKU);
    }

    private int binQty(long binId) {
        return jdbc.queryForObject("SELECT quantity FROM warehouse_bin_stock WHERE bin_id = ? AND sku_id = ? AND batch_no = 'B1'",
                Integer.class, binId, SKU);
    }
}

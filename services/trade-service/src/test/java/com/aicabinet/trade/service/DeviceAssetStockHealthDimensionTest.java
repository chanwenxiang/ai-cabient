package com.aicabinet.trade.service;

import com.aicabinet.common.dto.StockHealthRowDto;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SHORTAGE 复合维度：STOCKOUT+LOW、不含临期；ALL 语义不变。 */
class DeviceAssetStockHealthDimensionTest {

    @Test
    void normalize_acceptsShortageCaseInsensitive() {
        assertEquals("SHORTAGE", DeviceAssetService.normalizeStockHealthDimension("SHORTAGE"));
        assertEquals("SHORTAGE", DeviceAssetService.normalizeStockHealthDimension(" shortage "));
        assertEquals("ALL", DeviceAssetService.normalizeStockHealthDimension(null));
        assertEquals("ALL", DeviceAssetService.normalizeStockHealthDimension(""));
    }

    @Test
    void normalize_rejectsUnknown() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> DeviceAssetService.normalizeStockHealthDimension("BOGUS"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void shortage_matchesStockoutAndLowOnly() {
        assertTrue(DeviceAssetService.matchesInventoryHealthDimension("SHORTAGE", true, false));
        assertTrue(DeviceAssetService.matchesInventoryHealthDimension("SHORTAGE", false, true));
        assertFalse(DeviceAssetService.matchesInventoryHealthDimension("SHORTAGE", false, false));
        // 单档与 ALL 不受影响
        assertTrue(DeviceAssetService.matchesInventoryHealthDimension("STOCKOUT", true, false));
        assertFalse(DeviceAssetService.matchesInventoryHealthDimension("STOCKOUT", false, true));
        assertTrue(DeviceAssetService.matchesInventoryHealthDimension("LOW", false, true));
        assertTrue(DeviceAssetService.matchesInventoryHealthDimension("ALL", true, false));
        assertTrue(DeviceAssetService.matchesInventoryHealthDimension("ALL", false, true));
    }

    @Test
    void merchantName_resolvedFromBatchMapMissingFallsBackNull() {
        Map<String, String> names = Map.of("M001", "示例商户");
        assertEquals("示例商户", DeviceAssetService.merchantNameFor(names, "M001"));
        assertNull(DeviceAssetService.merchantNameFor(names, "M404"));
        assertNull(DeviceAssetService.merchantNameFor(names, null));
        assertNull(DeviceAssetService.merchantNameFor(null, "M001"));
    }

    @Test
    void rowDto_carriesMerchantNameAndLegacyConstructorKeepsNull() {
        StockHealthRowDto row = new StockHealthRowDto("LOW", "D1", "柜机", "M001", "示例商户",
                "R1", "DEPLOYED", "S1", "商品", 1, 10, 2, 90d, null, null, null, null, null);
        assertEquals("示例商户", row.merchantName());
        StockHealthRowDto legacy = new StockHealthRowDto("LOW", "D1", "柜机", "M001",
                "R1", "DEPLOYED", "S1", "商品", 1, 10, 2, 90d, null, null, null, null, null);
        assertNull(legacy.merchantName());
        assertEquals("R1", legacy.routeCode());
    }
}

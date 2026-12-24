package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第四轮 C8/C10：可售 SQL 效期口径 + 调拨部分收货算术。 */
class InventoryFoodSafetyRound4Test {

    @Test
    void sellableSql_filtersExpiryLikeFefo() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/mapper/DeviceSkuLotMapper.xml")) {
            assertNotNull(in, "DeviceSkuLotMapper.xml 应在 classpath");
            String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            long expiryFilters = xml.lines()
                    .filter(l -> l.contains("expiry_date > CURRENT_DATE"))
                    .count();
            assertTrue(expiryFilters >= 4,
                    "四条可售量 SQL 都必须带效期过滤（过期不计可售），实际=" + expiryFilters);
            assertTrue(xml.contains("block_sale_days_before_expiry"),
                    "可售口径须含 block_sale_days，与 FEFO 可扣量一致");
        }
    }

    @Test
    void partialReceive_keepsRemainderInTransit() {
        var res = TransferLossValidator.validatePartial(100, 60, 0, 0, null);
        assertEquals(60, res.received());
        assertEquals(40, res.remainingAfter());
    }

    @Test
    void partialReceive_secondRoundCanReturnRemainder() {
        var res = TransferLossValidator.validatePartial(40, 10, 5, 25, "DAMAGED");
        assertEquals(0, res.remainingAfter());
        assertEquals(25, res.returned());
    }

    @Test
    void partialReceive_overRemainingRejected() {
        assertThrows(ResponseStatusException.class,
                () -> TransferLossValidator.validatePartial(40, 30, 5, 10, "DAMAGED"));
    }

    @Test
    void partialReceive_lossWithoutReasonRejected() {
        assertThrows(ResponseStatusException.class,
                () -> TransferLossValidator.validatePartial(40, 30, 10, 0, null));
    }

    @Test
    void partialReceive_nullReceivedMeansSettleRemaining() {
        var res = TransferLossValidator.validatePartial(40, null, null, null, null);
        assertEquals(40, res.received());
        assertEquals(0, res.remainingAfter());
    }
}

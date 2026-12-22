package com.aicabinet.trade.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** M-1：purchaseCostCents 权威单位为每件价；按支成本必须除以 packQty（四舍五入）。 */
class SkuCatalogCostUnitTest {

    @Test
    void unitCostPerPieceCents_dividesByPackQtyWithHalfUp() {
        SkuCatalog sku = new SkuCatalog();
        sku.setPurchaseCostCents(2400);
        sku.setPackQty(24);
        assertEquals(100, sku.unitCostPerPieceCents());

        sku.setPurchaseCostCents(100);
        sku.setPackQty(3);
        assertEquals(33, sku.unitCostPerPieceCents());

        sku.setPurchaseCostCents(200);
        sku.setPackQty(3);
        assertEquals(67, sku.unitCostPerPieceCents());
    }

    @Test
    void unitCostPerPieceCents_fallsBackToSameValueForSinglePackAndNull() {
        SkuCatalog sku = new SkuCatalog();
        sku.setPurchaseCostCents(190);
        sku.setPackQty(1);
        assertEquals(190, sku.unitCostPerPieceCents());

        sku.setPackQty(0);
        assertEquals(190, sku.unitCostPerPieceCents());

        sku.setPurchaseCostCents(null);
        assertNull(sku.unitCostPerPieceCents());
    }
}

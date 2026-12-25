package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.aicabinet.trade.domain.MerchantSettlementBill;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MerchantSettlementBillPromotionTest {

    private MerchantSettlementBill row(String merchantId) {
        MerchantSettlementBill row = new MerchantSettlementBill();
        row.setMerchantId(merchantId);
        return row;
    }

    @Test
    void applyPromotionDiscounts_splitsByBearer() {
        MerchantSettlementBill row = row("M-1");
        MerchantSettlementBillService.applyPromotionDiscounts(List.of(row), List.of(
                Map.of("merchant_id", "M-1",
                        "promotion_discount_cents", 1_000L,
                        "platform_promotion_discount_cents", 400L)));
        assertEquals(1_000, row.getPromotionDiscountCents());
        assertEquals(400, row.getPlatformPromotionDiscountCents());
        assertEquals(600, row.getMerchantPromotionDiscountCents());
    }

    @Test
    void applyPromotionDiscounts_clampsPlatformAndIgnoresUnknownMerchant() {
        MerchantSettlementBill row = row("M-1");
        MerchantSettlementBillService.applyPromotionDiscounts(List.of(row), List.of(
                Map.of("merchant_id", "M-1",
                        "promotion_discount_cents", 100L,
                        "platform_promotion_discount_cents", 999L),
                Map.of("merchant_id", "M-OTHER",
                        "promotion_discount_cents", 5_000L,
                        "platform_promotion_discount_cents", 5_000L)));
        assertEquals(100, row.getPromotionDiscountCents());
        assertEquals(100, row.getPlatformPromotionDiscountCents());
        assertEquals(0, row.getMerchantPromotionDiscountCents());
    }

    @Test
    void applyPromotionDiscounts_nullSumsKeepsZero() {
        MerchantSettlementBill row = row("M-1");
        MerchantSettlementBillService.applyPromotionDiscounts(List.of(row), null);
        assertEquals(0, row.getPromotionDiscountCents());
    }
}

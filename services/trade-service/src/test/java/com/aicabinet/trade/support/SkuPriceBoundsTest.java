package com.aicabinet.trade.support;

import com.aicabinet.trade.domain.SkuCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 覆盖价限价文案的金额展示：整数分整数拆分，禁止 {@code cents / 100.0} 浮点除法
 * （10 分旧实现拼成 {@code ¥0.1}，与前端单源 {@code ¥0.10} 不一致）。
 */
class SkuPriceBoundsTest {

    @Test
    void yuanLabel_usesIntegerSplitWithTwoDecimals() {
        assertEquals("¥0.01", SkuPriceBounds.yuanLabel(1));
        assertEquals("¥0.10", SkuPriceBounds.yuanLabel(10));
        assertEquals("¥2.99", SkuPriceBounds.yuanLabel(299));
        assertEquals("¥3.00", SkuPriceBounds.yuanLabel(300));
        assertEquals("¥10.50", SkuPriceBounds.yuanLabel(1050));
        assertEquals("-¥1.05", SkuPriceBounds.yuanLabel(-105));
    }

    @Test
    void validatePrice_belowMin_messageShowsExactYuan() {
        SkuCatalog sku = new SkuCatalog();
        sku.setPriceCents(300);
        sku.setMinPriceCents(10);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> SkuPriceBounds.validatePrice(sku, 9));
        assertTrue(String.valueOf(e.getReason()).contains("¥0.10"), String.valueOf(e.getReason()));
    }

    @Test
    void validatePrice_aboveMax_messageShowsExactYuan() {
        SkuCatalog sku = new SkuCatalog();
        sku.setPriceCents(299);
        sku.setMaxPriceCents(299);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> SkuPriceBounds.validatePrice(sku, 300));
        assertTrue(String.valueOf(e.getReason()).contains("¥2.99"), String.valueOf(e.getReason()));
    }
}

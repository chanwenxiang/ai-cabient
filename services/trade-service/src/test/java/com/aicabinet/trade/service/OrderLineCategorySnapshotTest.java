package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.recognition.RecognizedItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/**
 * V662 品类历史归属：落单双写 category_snapshot，SKU 后改品类不改历史行；
 * 争议改单重建订单行时沿用原单快照（成交即锁定），新 SKU 取当前目录品类。
 */
@ExtendWith(MockitoExtension.class)
class OrderLineCategorySnapshotTest {

    @Mock private SkuCatalogMapper skuCatalogMapper;
    @Mock private MerchantSkuPricingService skuPricingService;
    @Mock private MemberService memberService;

    private SettlementOrderSupport support;
    private SkuCatalog sku;

    @BeforeEach
    void setUp() {
        support = new SettlementOrderSupport(skuCatalogMapper, null, null, null,
                skuPricingService, memberService, null, null, null, null, null, null, null);
        sku = new SkuCatalog();
        sku.setSkuId("SKU-1");
        sku.setSkuName("可乐");
        sku.setCategory("DRINK");
        when(skuCatalogMapper.findById("SKU-1")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote(any(), any()))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));
        when(memberService.applyMemberPriceDiscount(any(), anyInt()))
                .thenAnswer(inv -> inv.getArgument(1));
    }

    private CabinetOrder newOrder() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("ORD-1");
        order.setUserId(7L);
        return order;
    }

    @Test
    void applyItems_newOrder_writesCategorySnapshotFromCatalog() {
        CabinetOrder order = newOrder();
        support.applyItemsToOrder(order, List.of(new RecognizedItem("SKU-1", 2, 0.99f)));
        assertEquals(1, order.getLines().size());
        assertEquals("DRINK", order.getLines().get(0).getCategorySnapshot(),
                "新单订单行必须双写下单时品类快照");
        assertEquals(700, order.getLines().get(0).getLineAmountCents(), "金额仍为整数分");
    }

    @Test
    void applyItems_amendAfterCategoryChange_preservesOriginalSnapshot() {
        CabinetOrder order = newOrder();
        CabinetOrderLine existing = new CabinetOrderLine();
        existing.setSkuId("SKU-1");
        existing.setCategorySnapshot("DRINK");
        order.getLines().add(existing);
        // 目录品类已改，改单重建行不得把历史归属刷成新品类
        sku.setCategory("SNACK");
        support.applyItemsToOrder(order, List.of(new RecognizedItem("SKU-1", 1, 0.99f)));
        assertEquals("DRINK", order.getLines().get(0).getCategorySnapshot(),
                "改单必须沿用原单品类快照");
    }
}

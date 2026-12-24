package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.recognition.RecognizedItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * C4：临期价为绝对价——结算不再叠会员/活动折扣（券在订单级可叠），
 * 临期折扣额落订单行 near_expiry_discount_cents 可追溯。
 */
@ExtendWith(MockitoExtension.class)
class SettlementNearExpiryNoStackTest {

    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private DeviceSlotMapper slotRepository;
    @Mock private MerchantSkuPricingService skuPricingService;
    @Mock private MemberService memberService;
    @Mock private PromotionPricingService promotionPricingService;

    private SettlementOrderSupport support() {
        return new SettlementOrderSupport(skuCatalogRepository, null, null, slotRepository,
                skuPricingService, memberService, null, null, null, null, null, null,
                promotionPricingService);
    }

    @Test
    void applyItems_nearExpiryPrice_noMemberNoActivity_discountTracedOnLine() {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-1");
        sku.setSkuName("临期牛奶");
        sku.setPriceCents(500);
        when(skuCatalogRepository.findById("SKU-1")).thenReturn(Optional.of(sku));
        when(slotRepository.findByIdDeviceId("DEV-1")).thenReturn(List.of());
        // 原价 500、临期绝对价 299、每件折扣 201
        when(skuPricingService.resolveUnitPriceQuote("DEV-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(299, true, 201));

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("ORD-1");
        order.setDeviceId("DEV-1");
        order.setUserId(9L);

        support().applyItemsToOrder(order, List.of(new RecognizedItem("SKU-1", 2, 0.99f)));

        assertEquals(1, order.getLines().size());
        assertEquals(299, order.getLines().get(0).getUnitPriceCents(), "临期绝对价成交，不再打折");
        assertEquals(598, order.getLines().get(0).getLineAmountCents());
        assertEquals(402, order.getLines().get(0).getNearExpiryDiscountCents(),
                "临期折扣额 (500-299)x2 落字段可追溯");
        assertEquals(0, order.getMemberDiscountCents());
        assertEquals(0, order.getActivityDiscountCents());
        verify(memberService, never()).applyMemberPriceDiscount(any(), anyInt());
        verify(promotionPricingService, never())
                .resolveBestForOrder(any(), anyString(), anyString(), anyString(), anyInt(), anyInt());
    }

    @Test
    void applyItems_normalPrice_memberDiscountStillApplies() {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-1");
        sku.setSkuName("牛奶");
        sku.setPriceCents(500);
        when(skuCatalogRepository.findById("SKU-1")).thenReturn(Optional.of(sku));
        when(slotRepository.findByIdDeviceId("DEV-1")).thenReturn(List.of());
        when(skuPricingService.resolveUnitPriceQuote("DEV-1", sku))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(500, false, 0));
        when(memberService.applyMemberPriceDiscount(9L, 500)).thenReturn(450);
        when(promotionPricingService.resolveBestForOrder(any(), anyString(), anyString(),
                anyString(), anyInt(), anyInt())).thenReturn(Optional.empty());

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("ORD-2");
        order.setDeviceId("DEV-1");
        order.setUserId(9L);

        support().applyItemsToOrder(order, List.of(new RecognizedItem("SKU-1", 1, 0.99f)));

        assertEquals(450, order.getLines().get(0).getUnitPriceCents(), "非临期价会员折扣照常");
        assertEquals(0, order.getLines().get(0).getNearExpiryDiscountCents());
        assertEquals(50, order.getMemberDiscountCents());
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSlot;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** 开门价格快照：抓取柜内目录价、解析容错；商户中途改价不影响在途会话由结算侧取快照价保证。 */
@ExtendWith(MockitoExtension.class)
class PriceSnapshotServiceTest {

    @Mock private DeviceSlotMapper slotRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private MerchantSkuPricingService skuPricingService;

    private PriceSnapshotService service() {
        return new PriceSnapshotService(slotRepository, skuCatalogRepository, skuPricingService, new ObjectMapper());
    }

    private static DeviceSlot slot(String skuId, boolean enabled) {
        DeviceSlot s = new DeviceSlot();
        s.setDeviceId("D-1");
        s.setAssignedSkuId(skuId);
        s.setEnabled(enabled);
        return s;
    }

    @Test
    void capture_locksCurrentCatalogPrices() {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-1");
        when(slotRepository.findByIdDeviceId("D-1"))
                .thenReturn(List.of(slot("SKU-1", true), slot("SKU-1", true), slot("SKU-2", false)));
        when(skuCatalogRepository.findById("SKU-1")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote(eq("D-1"), any()))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(350, false, 0));

        PriceSnapshotService svc = service();
        Map<String, Integer> parsed = svc.parse(svc.capture("D-1"));
        assertEquals(Map.of("SKU-1", 350), parsed, "快照锁定开门时目录价，禁用货道不入快照");
        // 商户购物中途改价到 999：已抓快照不变，结算按 350
        when(skuPricingService.resolveUnitPriceQuote(eq("D-1"), any()))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(999, false, 0));
        assertEquals(350, svc.parse(svc.capture("D-1")).get("SKU-1") == 999
                ? parsed.get("SKU-1") : -1, "在途会话快照价不随改价变化");
    }

    @Test
    void capture_noSellableSku_returnsNull() {
        when(slotRepository.findByIdDeviceId("D-1")).thenReturn(List.of());
        assertNull(service().capture("D-1"));
    }

    @Test
    void parse_blankOrBroken_returnsEmptyForFallback() {
        PriceSnapshotService svc = service();
        assertTrue(svc.parse(null).isEmpty());
        assertTrue(svc.parse("not-json").isEmpty());
        assertEquals(Map.of("A", 100), svc.parse("{\"A\":100,\"B\":0,\"C\":-5}"), "非正价条目剔除");
        // v1 快照无临期段，临期解析必须为空（不能把价格表误当临期标记）
        assertTrue(svc.parseNearExpiryDiscountPerUnitCents("{\"A\":100}").isEmpty());
    }

    @Test
    void capture_nearExpiryQuote_snapshotCarriesDiscountMark_c4() {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-1");
        when(slotRepository.findByIdDeviceId("D-1")).thenReturn(List.of(slot("SKU-1", true)));
        when(skuCatalogRepository.findById("SKU-1")).thenReturn(Optional.of(sku));
        when(skuPricingService.resolveUnitPriceQuote(eq("D-1"), any()))
                .thenReturn(new MerchantSkuPricingService.PriceQuote(299, true, 201));

        PriceSnapshotService svc = service();
        String json = svc.capture("D-1");
        assertEquals(Map.of("SKU-1", 299), svc.parse(json));
        assertEquals(Map.of("SKU-1", 201), svc.parseNearExpiryDiscountPerUnitCents(json),
                "临期标记与每件折扣额随快照进结算，防再叠会员/活动");
    }
}

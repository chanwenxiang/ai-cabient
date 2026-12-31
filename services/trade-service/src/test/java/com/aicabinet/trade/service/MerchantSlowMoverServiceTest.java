package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantSlowMoverServiceTest {

    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private DeviceSkuLotMapper lotRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private SalesVelocityService salesVelocityService;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private SystemConfigService systemConfigService;

    private MerchantSlowMoverService service;

    @BeforeEach
    void setUp() {
        service = new MerchantSlowMoverService(inventoryRepository, lotRepository,
                skuCatalogRepository, salesVelocityService, inventoryLotService,
                systemConfigService);
        lenient().when(systemConfigService.getInt(
                SystemConfigService.MERCHANT_SLOW_MOVER_COVER_DAYS, 30)).thenReturn(30);
        lenient().when(inventoryLotService.deviceUsesLotLedger(anyString())).thenReturn(false);
    }

    @Test
    void classify_expiryLeg_coverExceedsRemainingShelf() {
        // 库存 100、14 天售 14（日均 1）→ 覆盖 100 天 > 剩余保质期 20 天
        assertEquals(MerchantSlowMoverService.LEVEL_EXPIRY_RISK,
                MerchantSlowMoverService.classify(100, 14, 20L, 30));
        // 覆盖 10 天 < 剩余 20 天且未超阈值 → 不报
        assertNull(MerchantSlowMoverService.classify(10, 14, 20L, 30));
        // 零销量 + 有效期 → 效期腿
        assertEquals(MerchantSlowMoverService.LEVEL_EXPIRY_RISK,
                MerchantSlowMoverService.classify(5, 0, 90L, 30));
    }

    @Test
    void classify_thresholdLeg_andDisabled() {
        assertEquals(MerchantSlowMoverService.LEVEL_SLOW,
                MerchantSlowMoverService.classify(100, 14, null, 30));
        assertNull(MerchantSlowMoverService.classify(100, 14, null, 0));
        // 阈值腿关时效期腿仍生效
        assertEquals(MerchantSlowMoverService.LEVEL_EXPIRY_RISK,
                MerchantSlowMoverService.classify(100, 14, 20L, 0));
        assertNull(MerchantSlowMoverService.classify(0, 0, 1L, 30));
    }

    @Test
    void slowMovers_perCabinetSku_notAggregatedAcrossCabinets() {
        // 同 SKU：A 柜畅销（覆盖 7 天）不报，B 柜压仓（覆盖 140 天）报——跨柜聚合会掩盖 B。
        DeviceSkuInventory a = inventory("CAB-A", "SKU-1", 14);
        DeviceSkuInventory b = inventory("CAB-B", "SKU-1", 140);
        when(inventoryRepository.findByIdDeviceIdIn(Set.of("CAB-A", "CAB-B")))
                .thenReturn(List.of(a, b));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-1");
        sku.setSkuName("可乐");
        sku.setStatus("ACTIVE");
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(sku));
        when(salesVelocityService.velocityBySku("CAB-A")).thenReturn(Map.of(
                "SKU-1", new SalesVelocityService.SkuVelocity(14, 28, 2.0, 0)));
        when(salesVelocityService.velocityBySku("CAB-B")).thenReturn(Map.of(
                "SKU-1", new SalesVelocityService.SkuVelocity(7, 14, 1.0, 0)));
        when(lotRepository.findByDeviceId(anyString())).thenReturn(List.of());

        List<MerchantSlowMoverService.SlowMoverItem> items =
                service.slowMovers(Set.of("CAB-A", "CAB-B"));

        assertEquals(1, items.size());
        assertEquals("CAB-B", items.get(0).deviceId());
        assertEquals(MerchantSlowMoverService.LEVEL_SLOW, items.get(0).level());
        assertEquals(140.0, items.get(0).coverDays(), 0.001);
    }

    @Test
    void slowMovers_excludesMerchantOffShelfRows_soNoFalseTodoOrPush() {
        // V677：同柜两个压仓 SKU（账面量都足够触发滞销），OFF-1 已商户下架、ON-1 在售 ⇒ 只报 ON-1
        DeviceSkuInventory off = inventory("CAB-A", "OFF-1", 140);
        off.setOffShelfAt(java.time.Instant.now());
        off.setOffShelfScope("STORE");
        DeviceSkuInventory on = inventory("CAB-A", "ON-1", 140);
        when(inventoryRepository.findByIdDeviceIdIn(Set.of("CAB-A"))).thenReturn(List.of(off, on));
        SkuCatalog s1 = new SkuCatalog();
        s1.setSkuId("OFF-1");
        s1.setSkuName("已下架可乐");
        s1.setStatus("ACTIVE");
        SkuCatalog s2 = new SkuCatalog();
        s2.setSkuId("ON-1");
        s2.setSkuName("在售可乐");
        s2.setStatus("ACTIVE");
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(s1, s2));
        when(salesVelocityService.velocityBySku("CAB-A")).thenReturn(Map.of(
                "OFF-1", new SalesVelocityService.SkuVelocity(7, 14, 1.0, 0),
                "ON-1", new SalesVelocityService.SkuVelocity(7, 14, 1.0, 0)));
        when(lotRepository.findByDeviceId(anyString())).thenReturn(List.of());

        List<MerchantSlowMoverService.SlowMoverItem> items = service.slowMovers(Set.of("CAB-A"));

        assertEquals(1, items.size(), "已下架行残留账面不得触发滞销假待办");
        assertEquals("ON-1", items.get(0).skuId());
    }

    @Test
    void slowMovers_expiryRiskFromEarliestLot() {
        DeviceSkuInventory inv = inventory("CAB-A", "SKU-1", 50);
        when(inventoryRepository.findByIdDeviceIdIn(Set.of("CAB-A"))).thenReturn(List.of(inv));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-1");
        sku.setSkuName("牛奶");
        sku.setStatus("ACTIVE");
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(sku));
        when(salesVelocityService.velocityBySku("CAB-A")).thenReturn(Map.of(
                "SKU-1", new SalesVelocityService.SkuVelocity(7, 14, 1.0, 0)));
        DeviceSkuLot lot = new DeviceSkuLot();
        lot.setDeviceId("CAB-A");
        lot.setSkuId("SKU-1");
        lot.setQuantity(50);
        lot.setExpiryDate(LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(10));
        when(lotRepository.findByDeviceId("CAB-A")).thenReturn(List.of(lot));

        List<MerchantSlowMoverService.SlowMoverItem> items = service.slowMovers(Set.of("CAB-A"));

        assertEquals(1, items.size());
        assertEquals(MerchantSlowMoverService.LEVEL_EXPIRY_RISK, items.get(0).level());
        assertEquals(10L, items.get(0).remainingShelfDays());
    }

    private static DeviceSkuInventory inventory(String deviceId, String skuId, int qty) {
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId(deviceId);
        inv.setSkuId(skuId);
        inv.setQuantity(qty);
        return inv;
    }
}

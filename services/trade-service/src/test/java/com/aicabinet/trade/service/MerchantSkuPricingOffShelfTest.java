package com.aicabinet.trade.service;

import com.aicabinet.common.dto.BatchMerchantSkuPriceResultDto;
import com.aicabinet.common.dto.BatchUpdateMerchantSkuPriceRequest;
import com.aicabinet.common.dto.MerchantSkuPricingDto;
import com.aicabinet.common.dto.UpdateMerchantSkuPriceRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.DeviceSkuPriceId;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuPriceMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V677：定价页已下架行仍可见（带 offShelf/offShelfScope 标记）；单行改价已下架行响应保留真实标记；
 * 批量改价在事务内复核跳过已下架行并返回 skippedCount（不计失败、不改价、不写审计）。
 */
@ExtendWith(MockitoExtension.class)
class MerchantSkuPricingOffShelfTest {

    private static final Long USER = 100000002L;
    private static final String DEV = "CAB-1";

    @Mock private DeviceSkuPriceMapper priceRepository;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private PermissionService permissionService;
    @Mock private MerchantPortalGuard merchantPortalGuard;
    @Mock private AdminAuditService auditService;
    @Mock private AdminAuditLogMapper auditLogRepository;
    @Mock private MerchantSelfServiceGate merchantSelfServiceGate;
    @Mock private MerchantFeaturePackService merchantFeaturePackService;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SystemConfigService systemConfigService;

    private MerchantSkuPricingService service;

    @BeforeEach
    void setUp() {
        service = new MerchantSkuPricingService(priceRepository, inventoryRepository, skuCatalogRepository,
                deviceRepository, permissionService, merchantPortalGuard, auditService, auditLogRepository,
                merchantSelfServiceGate, merchantFeaturePackService, inventoryLotService, distributedLockService,
                systemConfigService, null);
        ReflectionTestUtils.setField(service, "self", service);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    private static DeviceSkuInventory inv(String skuId, int qty, Instant offAt, String scope) {
        DeviceSkuInventory r = new DeviceSkuInventory();
        r.setDeviceId(DEV);
        r.setSkuId(skuId);
        r.setQuantity(qty);
        r.setCapacity(10);
        r.setLowThreshold(2);
        r.setOffShelfAt(offAt);
        r.setOffShelfScope(scope);
        return r;
    }

    private static SkuCatalog sku(String id, String name, int price) {
        SkuCatalog s = new SkuCatalog();
        s.setSkuId(id);
        s.setSkuName(name);
        s.setPriceCents(price);
        s.setStatus("ACTIVE");
        return s;
    }

    private static DeviceInfo device() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId(DEV);
        device.setDeviceName("测试柜");
        device.setMerchantId("MCH-DEFAULT");
        return device;
    }

    private void stubListPrereqs() {
        when(merchantFeaturePackService.allowedDeviceIdsForPack(USER, MerchantFeaturePacks.BIZ)).thenReturn(Set.of(DEV));
        when(merchantFeaturePackService.allowedDevicesForPack(USER, MerchantFeaturePacks.BIZ)).thenReturn(List.of(device()));
        when(priceRepository.findByIdDeviceIdIn(Set.of(DEV))).thenReturn(List.of());
        when(inventoryLotService.lotLedgerSkuIds(DEV)).thenReturn(Set.of());
        when(inventoryLotService.peekFefoPrimarySellableLot(any(), any())).thenReturn(Optional.empty());
    }

    private void stubSingleUpdateBase(String skuId) {
        when(skuCatalogRepository.findById(skuId)).thenReturn(Optional.of(sku(skuId, "商品" + skuId, 350)));
        when(deviceRepository.findById(DEV)).thenReturn(Optional.of(device()));
        lenient().when(inventoryLotService.lotLedgerSkuIds(DEV)).thenReturn(Set.of());
    }

    @Test
    void listPricing_keepsOffShelfRowsVisible_withStatusFlags() {
        stubListPrereqs();
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(
                inv("SKU-ON", 3, null, null),
                inv("SKU-OFF", 4, Instant.parse("2026-12-31T00:00:00Z"), "STORE")));
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(
                sku("SKU-ON", "在售可乐", 350), sku("SKU-OFF", "下架雪碧", 400)));

        List<MerchantSkuPricingDto> rows = service.listPricing(USER, DEV);

        assertEquals(2, rows.size());
        MerchantSkuPricingDto on = rows.stream().filter(r -> r.skuId().equals("SKU-ON")).findFirst().orElseThrow();
        MerchantSkuPricingDto off = rows.stream().filter(r -> r.skuId().equals("SKU-OFF")).findFirst().orElseThrow();
        assertFalse(on.offShelf());
        assertNull(on.offShelfScope());
        assertTrue(off.offShelf());
        assertEquals("STORE", off.offShelfScope());
        // 下架不清账面：库存量仍按原值展示
        assertEquals(4, off.inventoryQty());
    }

    @Test
    void updatePricing_singleRow_onOffShelfRow_updatesPriceAndReturnsRealOffShelfFlags() {
        String skuId = "SKU-OFF";
        stubSingleUpdateBase(skuId);
        DeviceSkuInventory offInv = inv(skuId, 4, Instant.parse("2026-12-31T00:00:00Z"), "CABINET");
        when(inventoryRepository.findById(new DeviceSkuInventoryId(DEV, skuId)))
                .thenReturn(Optional.of(offInv));
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(offInv));
        when(priceRepository.findByDeviceIdAndSkuIdForUpdate(DEV, skuId)).thenReturn(Optional.empty());
        DeviceSkuPrice saved = new DeviceSkuPrice();
        saved.setId(new DeviceSkuPriceId(DEV, skuId));
        saved.setPriceCents(450);
        saved.setEnabled(true);
        saved.setVersion(1L);
        when(priceRepository.findByDeviceIdAndSkuId(DEV, skuId)).thenReturn(Optional.of(saved));

        MerchantSkuPricingDto dto = service.updatePricing(USER, skuId,
                new UpdateMerchantSkuPriceRequest(DEV, 450, 0L));

        assertTrue(dto.offShelf(), "单行改已下架行后响应必须仍带 offShelf=true，不得把徽标刷成在售");
        assertEquals("CABINET", dto.offShelfScope());
        assertEquals(450, dto.effectivePriceCents());
        assertEquals(4, dto.inventoryQty());
        verify(priceRepository, times(1)).save(any(DeviceSkuPrice.class));
        verify(auditService, times(1)).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void batchPricing_skipsOffShelfRows_inTransactionCheck_withoutWritingPriceOrAudit() {
        String skuId = "SKU-OFF";
        stubSingleUpdateBase(skuId);
        // 批前不依赖快照：事务内 doUpdatePricing 读到的台账行是已下架 ⇒ 跳过
        when(inventoryRepository.findById(new DeviceSkuInventoryId(DEV, skuId)))
                .thenReturn(Optional.of(inv(skuId, 4, Instant.parse("2026-12-31T00:00:00Z"), "CABINET")));

        BatchMerchantSkuPriceResultDto result = service.updatePricingBatch(USER,
                new BatchUpdateMerchantSkuPriceRequest(List.of(
                        new BatchUpdateMerchantSkuPriceRequest.Item(DEV, skuId, 500, 0L))));

        assertEquals(1, result.skippedCount());
        assertEquals(0, result.successCount());
        assertEquals(0, result.failureCount());
        assertTrue(result.results().get(0).skipped());
        assertFalse(result.results().get(0).success());
        assertTrue(result.results().get(0).message().contains("已下架"), result.results().get(0).message());
        verify(priceRepository, never()).save(any());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }

    @Test
    void batchPricing_mixedBatch_updatesOnShelfAndSkipsOffShelf() {
        String offSku = "SKU-OFF";
        String onSku = "SKU-ON";
        for (String s : List.of(offSku, onSku)) {
            when(skuCatalogRepository.findById(s)).thenReturn(Optional.of(sku(s, "商品" + s, 350)));
        }
        when(deviceRepository.findById(DEV)).thenReturn(Optional.of(device()));
        when(inventoryLotService.lotLedgerSkuIds(DEV)).thenReturn(Set.of());

        DeviceSkuInventory offInv = inv(offSku, 4, Instant.now(), "STORE");
        DeviceSkuInventory onInv = inv(onSku, 6, null, null);
        when(inventoryRepository.findById(new DeviceSkuInventoryId(DEV, offSku))).thenReturn(Optional.of(offInv));
        when(inventoryRepository.findById(new DeviceSkuInventoryId(DEV, onSku))).thenReturn(Optional.of(onInv));
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(offInv, onInv));
        when(priceRepository.findByDeviceIdAndSkuIdForUpdate(eq(DEV), eq(onSku))).thenReturn(Optional.empty());
        DeviceSkuPrice savedOn = new DeviceSkuPrice();
        savedOn.setId(new DeviceSkuPriceId(DEV, onSku));
        savedOn.setPriceCents(500);
        savedOn.setEnabled(true);
        savedOn.setVersion(1L);
        when(priceRepository.findByDeviceIdAndSkuId(DEV, onSku)).thenReturn(Optional.of(savedOn));

        BatchMerchantSkuPriceResultDto result = service.updatePricingBatch(USER,
                new BatchUpdateMerchantSkuPriceRequest(List.of(
                        new BatchUpdateMerchantSkuPriceRequest.Item(DEV, offSku, 500, 0L),
                        new BatchUpdateMerchantSkuPriceRequest.Item(DEV, onSku, 500, 0L))));

        assertEquals(1, result.successCount());
        assertEquals(1, result.skippedCount());
        assertEquals(0, result.failureCount());
        assertTrue(result.results().get(0).skipped());
        assertTrue(result.results().get(1).success());
        assertFalse(result.results().get(1).pricing().offShelf());
        verify(priceRepository, times(1)).save(any(DeviceSkuPrice.class));
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantSkuPricingDto;
import com.aicabinet.common.dto.UpdateMerchantSkuPriceRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantSkuPricingConcurrencyTest {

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
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void updatePricing_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                MerchantSkuPricingService.skuPriceLockKey("CAB-1", "SKU-A"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updatePricing(1L, "SKU-A",
                        new UpdateMerchantSkuPriceRequest("CAB-1", 500)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void updatePricing_whenDeviceMissing_unlocksLock() {
        when(distributedLockService.tryLock(
                MerchantSkuPricingService.skuPriceLockKey("CAB-2", "SKU-B"), 60L, 5L))
                .thenReturn(true);
        when(skuCatalogRepository.findById("SKU-B")).thenReturn(java.util.Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.updatePricing(1L, "SKU-B",
                        new UpdateMerchantSkuPriceRequest("CAB-2", 500)));

        verify(distributedLockService).unlock(MerchantSkuPricingService.skuPriceLockKey("CAB-2", "SKU-B"));
    }

    /**
     * R-06 核查（2026-12-23）：更新已有覆盖价时，传给 save 的 version 必须是「当前行版本 = 期望版本」，
     * 由 {@link DeviceSkuPriceMapper#save} 内部 +1 并带 WHERE version=expected 做 CAS（见
     * DeviceSkuPriceMapperVersionTest）。服务层不得自行写成 existing+1，否则 CAS 必落空 409。
     */
    @Test
    void updatePricing_passesCurrentVersionToSave_mapperIncrementsVersion() {
        String key = MerchantSkuPricingService.skuPriceLockKey("CAB-1", "SKU-A");
        when(distributedLockService.tryLock(key, 60L, 5L)).thenReturn(true);
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("可乐");
        sku.setPriceCents(350);
        sku.setStatus("ACTIVE");
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(Optional.of(sku));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("CAB-1");
        device.setDeviceName("测试柜");
        when(deviceRepository.findById("CAB-1")).thenReturn(Optional.of(device));
        DeviceSkuPrice existing = new DeviceSkuPrice();
        existing.setId(new com.aicabinet.trade.domain.DeviceSkuPriceId("CAB-1", "SKU-A"));
        existing.setPriceCents(400);
        existing.setEnabled(true);
        existing.setVersion(3);
        when(priceRepository.findByDeviceIdAndSkuIdForUpdate("CAB-1", "SKU-A"))
                .thenReturn(Optional.of(existing));
        when(inventoryLotService.lotLedgerSkuIds("CAB-1")).thenReturn(Set.of());
        when(inventoryRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());
        DeviceSkuPrice saved = new DeviceSkuPrice();
        saved.setVersion(4);
        saved.setPriceCents(500);
        when(priceRepository.findByDeviceIdAndSkuId("CAB-1", "SKU-A")).thenReturn(Optional.of(saved));

        MerchantSkuPricingDto dto = service.updatePricing(
                1L, "SKU-A", new UpdateMerchantSkuPriceRequest("CAB-1", 500, 3L));

        ArgumentCaptor<DeviceSkuPrice> captor = ArgumentCaptor.forClass(DeviceSkuPrice.class);
        verify(priceRepository).save(captor.capture());
        assertEquals(3L, captor.getValue().getVersion(),
                "save 入参=当前行版本（由 mapper.save 自增到 4）");
        assertEquals(500, captor.getValue().getPriceCents());
        assertEquals(4L, dto.priceVersion());
        verify(distributedLockService).unlock(key);
    }
}

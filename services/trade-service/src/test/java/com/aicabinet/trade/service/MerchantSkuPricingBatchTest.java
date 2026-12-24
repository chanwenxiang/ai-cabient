package com.aicabinet.trade.service;

import com.aicabinet.common.dto.BatchMerchantSkuPriceResultDto;
import com.aicabinet.common.dto.BatchUpdateMerchantSkuPriceRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuPrice;
import com.aicabinet.trade.domain.DeviceSkuPriceId;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.support.MerchantPortalGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第四轮 B2：批量调价逐条结果 + 同价重放幂等（不落库、不写审计）。 */
@ExtendWith(MockitoExtension.class)
class MerchantSkuPricingBatchTest {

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
    void batch_emptyItems_rejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updatePricingBatch(1L, new BatchUpdateMerchantSkuPriceRequest(List.of())));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void batch_samePriceReplay_isIdempotent_andBadItemsFailPerItem() {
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
        existing.setId(new DeviceSkuPriceId("CAB-1", "SKU-A"));
        existing.setPriceCents(500);
        existing.setEnabled(true);
        existing.setVersion(3);
        when(priceRepository.findByDeviceIdAndSkuIdForUpdate("CAB-1", "SKU-A"))
                .thenReturn(Optional.of(existing));
        when(priceRepository.findByDeviceIdAndSkuId("CAB-1", "SKU-A"))
                .thenReturn(Optional.of(existing));
        when(inventoryLotService.lotLedgerSkuIds("CAB-1")).thenReturn(Set.of());
        when(inventoryRepository.findByIdDeviceId("CAB-1")).thenReturn(List.of());

        // 第 1 条同价重放（expectedVersion 故意传旧值 1，幂等应仍成功）；
        // 第 2 条与第 1 条重复；第 3 条柜机为空——后两条只失败自身。
        BatchMerchantSkuPriceResultDto result = service.updatePricingBatch(1L,
                new BatchUpdateMerchantSkuPriceRequest(List.of(
                        new BatchUpdateMerchantSkuPriceRequest.Item("CAB-1", "SKU-A", 500, 1L),
                        new BatchUpdateMerchantSkuPriceRequest.Item("CAB-1", "SKU-A", 500, 3L),
                        new BatchUpdateMerchantSkuPriceRequest.Item(" ", "SKU-A", 500, 0L))));

        assertEquals(1, result.successCount());
        assertEquals(2, result.failureCount());
        assertTrue(result.results().get(0).success());
        assertEquals(500, result.results().get(0).pricing().overridePriceCents());
        assertEquals(3L, result.results().get(0).pricing().priceVersion());
        assertFalse(result.results().get(1).success());
        assertEquals(400, result.results().get(1).statusCode());
        assertFalse(result.results().get(2).success());
        // 幂等重放不得落库、不得写调价审计
        verify(priceRepository, never()).save(any());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
    }
}

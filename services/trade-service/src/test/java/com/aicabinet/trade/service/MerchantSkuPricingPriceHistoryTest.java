package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantSkuPriceChangeDto;
import com.aicabinet.trade.domain.AdminAuditLog;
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

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA-530：调价历史必须按 action + 目标柜机集合下推 SQL，禁止再「全局取 200 条再内存过滤」
 * ——否则大商户/大平台下本商户记录被全局最新 200 条挤掉，出现「暂无记录」假空。
 */
@ExtendWith(MockitoExtension.class)
class MerchantSkuPricingPriceHistoryTest {

    private static final String DEV = "CAB-001";
    private static final String OTHER_DEV = "CAB-002";
    private static final String ACTION = "MERCHANT_SKU_PRICE";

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
                merchantSelfServiceGate, merchantFeaturePackService, inventoryLotService,
                distributedLockService, systemConfigService, null);
    }

    private static AdminAuditLog log(String targetId, String detail) {
        AdminAuditLog row = new AdminAuditLog();
        row.setAction(ACTION);
        row.setTargetType("SKU_PRICE");
        row.setTargetId(targetId);
        row.setDetail(detail);
        row.setCreatedAt(Instant.now());
        return row;
    }

    @Test
    void singleDevice_scopesQueryToThatDevice_andNeverFetchesGlobal() {
        when(merchantFeaturePackService.allowedDeviceIdsForPack(anyLong(), any()))
                .thenReturn(Set.of(DEV, OTHER_DEV));
        // 故意混入他柜记录：验证内存二次校验（allowedDeviceIds）仍在，防御性不破
        when(auditLogRepository.findPriceHistoryByDevices(eq(ACTION), any(Collection.class), anyInt()))
                .thenReturn(List.of(
                        log(DEV + ":SKU-A", "base=350 override null -> 360"),
                        log(OTHER_DEV + ":SKU-B", "base=200 override null -> 250")));

        List<MerchantSkuPriceChangeDto> rows = service.listPriceHistory(9L, DEV, null);

        assertEquals(1, rows.size());
        assertEquals(DEV, rows.get(0).deviceId());
        // 关键回归：必须走「按柜机下推」的查询，不得再全局取 200 条
        verify(auditLogRepository).findPriceHistoryByDevices(eq(ACTION), eq(Set.of(DEV)), eq(200));
        verify(auditLogRepository, never()).findAllByOrderByCreatedAtDesc(any());
    }

    @Test
    void allDevices_scopesQueryToAllowedSet() {
        when(merchantFeaturePackService.allowedDeviceIdsForPack(anyLong(), any()))
                .thenReturn(Set.of(DEV, OTHER_DEV));
        when(auditLogRepository.findPriceHistoryByDevices(eq(ACTION), any(Collection.class), anyInt()))
                .thenReturn(List.of(log(DEV + ":SKU-A", "base=350 override null -> 360")));

        List<MerchantSkuPriceChangeDto> rows = service.listPriceHistory(9L, null, null);

        assertEquals(1, rows.size());
        verify(auditLogRepository).findPriceHistoryByDevices(
                eq(ACTION), eq(Set.of(DEV, OTHER_DEV)), eq(200));
    }

    @Test
    void skuFilter_appliesOnTopOfScopedRows() {
        when(merchantFeaturePackService.allowedDeviceIdsForPack(anyLong(), any()))
                .thenReturn(Set.of(DEV));
        when(auditLogRepository.findPriceHistoryByDevices(eq(ACTION), any(Collection.class), anyInt()))
                .thenReturn(List.of(
                        log(DEV + ":SKU-A", "base=350 override null -> 360"),
                        log(DEV + ":SKU-B", "base=200 override null -> 250")));

        List<MerchantSkuPriceChangeDto> rows = service.listPriceHistory(9L, DEV, "SKU-A");

        assertEquals(1, rows.size());
        assertEquals("SKU-A", rows.get(0).skuId());
    }
}

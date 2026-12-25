package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceLifecycleRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceLifecycleEventMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** 2026-12-24 业务审查第二轮：生命周期前置检查/开门 lifecycle 判据/ROP 活跃天分母/锁机文案。 */
@ExtendWith(MockitoExtension.class)
class DeviceLifecycleGuardRulesTest {

    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private DeviceLifecycleEventMapper lifecycleEventMapper;
    @Mock private DeviceSkuInventoryMapper inventoryMapper;
    @Mock private DeviceSkuLotMapper lotMapper;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private SkuCatalogMapper skuCatalogMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private MerchantDeviceIncidentNotifyService incidentNotifyService;

    private DeviceAssetService service() {
        DeviceAssetService s = new DeviceAssetService(deviceInfoMapper, lifecycleEventMapper,
                inventoryMapper, lotMapper, inventoryLotService, skuCatalogMapper, merchantMapper,
                merchantScopeService, permissionService, auditService, distributedLockService,
                incidentNotifyService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "self", s);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
        return s;
    }

    @Test
    void retire_withStock_blocked() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("DEV-1");
        device.setLifecycleStatus("DEPLOYED");
        when(deviceInfoMapper.findByIdForUpdate("DEV-1")).thenReturn(Optional.of(device));
        DeviceSkuInventory row = new DeviceSkuInventory();
        row.setDeviceId("DEV-1");
        row.setSkuId("100001");
        row.setQuantity(3);
        when(inventoryMapper.selectList(any())).thenReturn(List.of(row));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service().applyLifecycle(1L, "DEV-1",
                        new DeviceLifecycleRequest("RETIRE", null, "报废")));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("DEVICE_LIFECYCLE_BLOCKED_INVENTORY"));
    }

    @Test
    void undeploy_withoutStock_autoLocks() {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("DEV-2");
        device.setLifecycleStatus("DEPLOYED");
        device.setMerchantId("MCH-A");
        when(deviceInfoMapper.findByIdForUpdate("DEV-2")).thenReturn(Optional.of(device));
        when(inventoryMapper.selectList(any())).thenReturn(List.of());

        DeviceInfo result = service().applyLifecycle(1L, "DEV-2",
                new DeviceLifecycleRequest("UNDEPLOY", null, null));
        assertEquals("IDLE", result.getLifecycleStatus());
        assertTrue(result.salesLockedEnabled());
        assertEquals("LIFECYCLE", result.getSalesLockReasonCode());
    }

    @Test
    void isDeployed_nullIsDeployed_retiredIsNot() {
        DeviceInfo d = new DeviceInfo();
        assertTrue(DeviceValidationService.isDeployed(d));
        d.setLifecycleStatus("RETIRED");
        assertFalse(DeviceValidationService.isDeployed(d));
        d.setLifecycleStatus("DEPLOYED");
        assertTrue(DeviceValidationService.isDeployed(d));
    }

    @Test
    void salesLockMessage_maintenanceWithRecovery() {
        DeviceInfo d = new DeviceInfo();
        d.setSalesLockReasonCode("MAINTENANCE");
        d.setSalesLockExpectedRecoveryAt(Instant.parse("2026-12-25T02:00:00Z"));
        assertTrue(DeviceValidationService.salesLockConsumerMessage(d).contains("维修中"));
        assertTrue(DeviceValidationService.salesLockConsumerMessage(d).contains("预计"));
    }

    @Test
    void ropAvg_excludesZeroSaleDays() {
        // 7 天卖 14 件但只有 2 个活跃日（其余售空）⇒ 日均 7 而非 2
        assertEquals(7.0, SalesVelocityService.avgDailyExcludingZeroDays(14, 14, 2, 2));
        // 活跃天缺失回落整窗
        assertEquals(2.0, SalesVelocityService.avgDailyExcludingZeroDays(14, 14, 0, 0));
        assertEquals(0.0, SalesVelocityService.avgDailyExcludingZeroDays(0, 0, 0, 0));
    }
}

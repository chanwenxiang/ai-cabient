package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsUserDeviceScopeDto;
import com.aicabinet.common.dto.PhoneVerifyLogDto;
import com.aicabinet.common.dto.DevicePolicyDto;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.mapper.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CompetitiveGapConcurrencyTest {

    @Mock private OpsUserDeviceScopeMapper deviceScopeMapper;
    @Mock private OpsUserDeviceScopePrefMapper deviceScopePrefMapper;
    @Mock private MerchantOpsConfigMapper opsConfigMapper;
    @Mock private MerchantRoleTemplateMapper roleTemplateMapper;
    @Mock private DeviceOpsEventMapper deviceOpsEventMapper;
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private PhoneVerifyLogMapper phoneVerifyLogMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private CabinetOrderMapper orderMapper;
    @Mock private CabinetOrderLineMapper lineMapper;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DeviceSalesLockService salesLockService;
    @Mock private OpsUserRouteScopeMapper routeScopeMapper;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SkuCatalogMapper skuCatalogMapper;

    private CompetitiveGapService service;

    @BeforeEach
    void setUp() {
        service = new CompetitiveGapService(deviceScopeMapper, deviceScopePrefMapper, opsConfigMapper,
                roleTemplateMapper, deviceOpsEventMapper, deviceInfoMapper, phoneVerifyLogMapper,
                merchantMapper, orderMapper, lineMapper, merchantScopeService, permissionService,
                auditService, salesLockService, new SecurityProperties(false),
                routeScopeMapper, distributedLockService, skuCatalogMapper,
                org.mockito.Mockito.mock(SysDictService.class), null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        org.mockito.Mockito.lenient().when(merchantMapper.findById(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.Optional.of(new com.aicabinet.trade.domain.Merchant()));
    }

    @Test
    void assignUserDeviceScope_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                CompetitiveGapService.opsDeviceScopeLockKey(300L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assignUserDeviceScope(1L, 300L,
                        new OpsUserDeviceScopeDto(300L, "ALL", java.util.List.of(), java.util.List.of())));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void saveOpsConfig_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                MerchantService.merchantLockKey("M-100"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.saveOpsConfig(1L, "M-100",
                        new com.aicabinet.common.dto.MerchantOpsConfigDto(
                                "M-100", "CAPACITY", 50, "INDEPENDENT",
                                true, "ADD_QTY", false, false, 0)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void saveOpsConfig_shouldAuditOperator() {
        when(distributedLockService.tryLock(
                MerchantService.merchantLockKey("M-100"), 60L, 5L)).thenReturn(true);
        when(opsConfigMapper.findByIdForUpdate("M-100")).thenReturn(java.util.Optional.empty());

        service.saveOpsConfig(1L, "M-100",
                new com.aicabinet.common.dto.MerchantOpsConfigDto(
                        "M-100", "CAPACITY", 50, "INDEPENDENT",
                        true, "ADD_QTY", false, false, 0));

        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("MERCHANT_OPS_CONFIG_SAVE"),
                org.mockito.ArgumentMatchers.eq("MERCHANT_OPS_CONFIG"),
                org.mockito.ArgumentMatchers.eq("M-100"),
                org.mockito.ArgumentMatchers.contains("tallyMode=INDEPENDENT"));
        verify(distributedLockService).unlock(MerchantService.merchantLockKey("M-100"));
    }

    @Test
    void saveOpsConfigInternal_merchantPath_ignoresStockoutThresholdPct() {
        when(distributedLockService.tryLock(
                MerchantService.merchantLockKey("M-100"), 60L, 5L)).thenReturn(true);
        com.aicabinet.trade.domain.MerchantOpsConfig existing =
                new com.aicabinet.trade.domain.MerchantOpsConfig();
        existing.setMerchantId("M-100");
        existing.setStockingType("CAPACITY");
        existing.setStockoutThresholdPct(70);
        existing.setTallyMode("INDEPENDENT");
        when(opsConfigMapper.findByIdForUpdate("M-100"))
                .thenReturn(java.util.Optional.of(existing));

        // 商户门户路径（MerchantPortalService.saveMyOpsConfig → saveOpsConfigInternal）
        // 即使后端直接收到 stockoutThresholdPct=30，也必须显式忽略（2026-10-28 拍板按后台阈值统一）。
        com.aicabinet.common.dto.MerchantOpsConfigDto saved = service.saveOpsConfigInternal(
                1L, "M-100", new com.aicabinet.common.dto.MerchantOpsConfigDto(
                        "M-100", "CAPACITY", 30, "INDEPENDENT",
                        true, "ADD_QTY", false, false, 0));

        assertEquals(70, saved.stockoutThresholdPct());
        assertEquals(70, existing.getStockoutThresholdPct());
        verify(opsConfigMapper).save(existing);
    }

    @Test
    void saveOpsConfig_opsPath_stillAppliesStockoutThresholdPct() {
        when(distributedLockService.tryLock(
                MerchantService.merchantLockKey("M-100"), 60L, 5L)).thenReturn(true);
        com.aicabinet.trade.domain.MerchantOpsConfig existing =
                new com.aicabinet.trade.domain.MerchantOpsConfig();
        existing.setMerchantId("M-100");
        existing.setStockingType("CAPACITY");
        existing.setStockoutThresholdPct(70);
        existing.setTallyMode("INDEPENDENT");
        when(opsConfigMapper.findByIdForUpdate("M-100"))
                .thenReturn(java.util.Optional.of(existing));

        // 运营后台路径不受影响，仍可按入参保存
        com.aicabinet.common.dto.MerchantOpsConfigDto saved = service.saveOpsConfig(
                1L, "M-100", new com.aicabinet.common.dto.MerchantOpsConfigDto(
                        "M-100", "CAPACITY", 30, "INDEPENDENT",
                        true, "ADD_QTY", false, false, 0));

        assertEquals(30, saved.stockoutThresholdPct());
        assertEquals(30, existing.getStockoutThresholdPct());
        verify(opsConfigMapper).save(existing);
    }

    @Test
    void deletePhoneVerify_whenRecordMissing_unlocksLock() {
        when(distributedLockService.tryLock(
                CompetitiveGapService.phoneVerifyLogLockKey(55L), 60L, 5L))
                .thenReturn(true);
        when(phoneVerifyLogMapper.findByIdForUpdate(55L)).thenReturn(java.util.Optional.empty());

        assertThrows(ResponseStatusException.class, () -> service.deletePhoneVerify(1L, 55L));

        verify(distributedLockService).unlock(CompetitiveGapService.phoneVerifyLogLockKey(55L));
    }

    @Test
    void updatePhoneVerify_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                CompetitiveGapService.phoneVerifyLogLockKey(66L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updatePhoneVerify(1L, 66L,
                        new PhoneVerifyLogDto(66L, 1L, "13800000000", "SMS", null, null, null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void updateDevicePolicy_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                DeviceSalesLockService.deviceSalesLockKey("CAB-POLICY"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.updateDevicePolicy(1L, "CAB-POLICY",
                        new DevicePolicyDto("CAB-POLICY", false, false, false, false)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }
}

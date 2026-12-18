package com.aicabinet.trade.service;

import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA-515：商户端「停售/恢复售卖」归属闸 —— 只允许操作商户自己发起的停售。
 *
 * <p>历史缺陷：商户 UNLOCK 无条件清掉平台禁售标记与锁因（可解平台禁售/欠租/欠费锁），
 * 且可先 LOCK 再 UNLOCK 绕过任何锁因判定。
 */
@ExtendWith(MockitoExtension.class)
class MerchantSalesLockGateTest {

    private static final String DEVICE_ID = "CAB-MA515";
    private static final long USER_ID = 100_000_002L;

    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private DeviceServiceClient deviceClient;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;

    private DeviceSalesLockService service;

    @BeforeEach
    void setUp() {
        service = new DeviceSalesLockService(deviceRepository, deviceClient, auditService,
                distributedLockService, null, null, null);
        ReflectionTestUtils.setField(service, "self", service);
        // 纯判据用例不走分布式锁 ⇒ lenient，避免 UnnecessaryStubbing
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(
                DeviceSalesLockService.deviceSalesLockKey(DEVICE_ID), 60L, 5L))
                .thenReturn(true);
    }

    private DeviceInfo device(boolean locked, String reason, boolean saleForbidden) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId(DEVICE_ID);
        d.setSalesLocked(locked);
        d.setSalesLockReason(reason);
        d.setSaleForbidden(saleForbidden);
        return d;
    }

    @Test
    void 未锁柜机_商户停售_写入固定商户锁因() {
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(false, null, false)));

        String commandId = service.applyMerchantSalesLock(USER_ID, DEVICE_ID, true);

        assertNotNull(commandId);
        ArgumentCaptor<DeviceInfo> saved = ArgumentCaptor.forClass(DeviceInfo.class);
        verify(deviceRepository).save(saved.capture());
        assertEquals(DeviceSalesLockService.MERCHANT_LOCK_REASON, saved.getValue().getSalesLockReason(),
                "商户停售必须写固定锁因（不采信客户端 reason）");
    }

    @Test
    void 未锁柜机_商户恢复售卖_409且不写库() {
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(false, null, false)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyMerchantSalesLock(USER_ID, DEVICE_ID, false));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(deviceRepository, never()).save(any());
    }

    @Test
    void 平台欠租锁_商户恢复售卖_409() {
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(true, "欠租锁柜：2026-11 起租金未结清", false)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyMerchantSalesLock(USER_ID, DEVICE_ID, false));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(deviceRepository, never()).save(any());
    }

    @Test
    void 平台锁_商户再发停售_409_堵LOCK后UNLOCK绕过() {
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(true, "policy:salesLocked=on", false)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyMerchantSalesLock(USER_ID, DEVICE_ID, true));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(deviceRepository, never()).save(any());
    }

    @Test
    void 平台禁售_即使锁因是商户自有_也409() {
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(true, DeviceSalesLockService.MERCHANT_LOCK_REASON, true)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.applyMerchantSalesLock(USER_ID, DEVICE_ID, false));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(deviceRepository, never()).save(any());
    }

    @Test
    void 商户自有锁_恢复售卖_放行并清锁因() {
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(true, DeviceSalesLockService.MERCHANT_LOCK_REASON, false)));

        String commandId = service.applyMerchantSalesLock(USER_ID, DEVICE_ID, false);

        assertNotNull(commandId);
        verify(deviceRepository).clearSalesLockReason(DEVICE_ID);
    }

    /** 边沿触发：解除停售的确切时刻清除 SALES_LOCKED「已告警」标记，使下次再停售重新计一次告警。 */
    @Test
    void 商户自有锁_恢复售卖_清除停售已告警标记() {
        MerchantDeviceIncidentNotifyService incident =
                org.mockito.Mockito.mock(MerchantDeviceIncidentNotifyService.class);
        OpsExceptionService exceptions = org.mockito.Mockito.mock(OpsExceptionService.class);
        DeviceSalesLockService svc = new DeviceSalesLockService(deviceRepository, deviceClient, auditService,
                distributedLockService, incident, exceptions, null);
        ReflectionTestUtils.setField(svc, "self", svc);
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(true, DeviceSalesLockService.MERCHANT_LOCK_REASON, false)));

        svc.applyMerchantSalesLock(USER_ID, DEVICE_ID, false);

        verify(incident).clearIncidentAlert(DEVICE_ID, MerchantDeviceIncidentNotifyService.ALERT_SALES_LOCKED);
    }

    @Test
    void 历史merchant_portal锁_仍按商户自有放行() {
        when(deviceRepository.findByIdForUpdate(DEVICE_ID))
                .thenReturn(Optional.of(device(true, DeviceSalesLockService.LEGACY_MERCHANT_LOCK_REASON, false)));

        assertNotNull(service.applyMerchantSalesLock(USER_ID, DEVICE_ID, false));
    }

    @Test
    void 锁因判据_只认两个商户值_其余一律平台锁() {
        assertTrue(DeviceSalesLockService.isMerchantOwnedLockReason(DeviceSalesLockService.MERCHANT_LOCK_REASON));
        assertTrue(DeviceSalesLockService.isMerchantOwnedLockReason(" 商户停售 "));
        assertTrue(DeviceSalesLockService.isMerchantOwnedLockReason(
                DeviceSalesLockService.LEGACY_MERCHANT_LOCK_REASON));
        assertFalse(DeviceSalesLockService.isMerchantOwnedLockReason(null));
        assertFalse(DeviceSalesLockService.isMerchantOwnedLockReason(""));
        assertFalse(DeviceSalesLockService.isMerchantOwnedLockReason("admin-ops"));
        assertFalse(DeviceSalesLockService.isMerchantOwnedLockReason("policy:saleForbidden→lock"));
        assertFalse(DeviceSalesLockService.isMerchantOwnedLockReason("欠租锁柜：2026-11 起租金未结清"));
        assertFalse(DeviceSalesLockService.isMerchantOwnedLockReason("欠费 12.00 元，逾期 90 天"));
        assertFalse(DeviceSalesLockService.isMerchantOwnedLockReason("营业锁机"));
    }

    @Test
    void 报表展示锁因_历史merchant_portal归一为商户停售() {
        // MA-528：报表/导出不得把内部标识 merchant-portal 外泄到锁因列
        assertEquals(DeviceSalesLockService.MERCHANT_LOCK_REASON,
                DeviceSalesLockService.displayLockReason(DeviceSalesLockService.LEGACY_MERCHANT_LOCK_REASON));
        assertEquals(DeviceSalesLockService.MERCHANT_LOCK_REASON,
                DeviceSalesLockService.displayLockReason(" merchant-portal "));
        // 新锁因与平台锁因原样返回；null 保持 null（空态交调用方）
        assertEquals("商户停售", DeviceSalesLockService.displayLockReason("商户停售"));
        assertEquals("欠租锁柜：2026-11 起租金未结清",
                DeviceSalesLockService.displayLockReason("欠租锁柜：2026-11 起租金未结清"));
        assertEquals(null, DeviceSalesLockService.displayLockReason(null));
    }
}

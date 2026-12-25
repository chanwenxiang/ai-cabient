package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceTemperatureReadingMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 稳定在线自动解锁：只解离线锁，维修/人工/生命周期/禁售不误解，抖动（onlineSince 未满）不解。 */
class DevicePresenceAutoUnlockTest {

    private DeviceInfo lockedDevice(String reasonCode, String reason, long onlineMinutes) {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId("CAB-AUTO");
        d.setOnlineStatus("ONLINE");
        d.setOnlineSince(Instant.now().minusSeconds(onlineMinutes * 60));
        d.setSalesLocked(true);
        d.setSalesLockReasonCode(reasonCode);
        d.setSalesLockReason(reason);
        d.setLifecycleStatus("DEPLOYED");
        return d;
    }

    private DevicePresenceService service(DeviceInfoMapper devices, SystemConfigService config,
                                          OpsExceptionService exceptions) {
        DistributedLockService lock = mock(DistributedLockService.class);
        when(lock.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        DevicePresenceService svc = new DevicePresenceService(devices,
                mock(DeviceTemperatureReadingMapper.class), mock(CabinetMetrics.class),
                exceptions, config, mock(AdminAuditService.class), lock, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "self", svc);
        return svc;
    }

    private SystemConfigService config(boolean enabled) {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getBoolean(eq(SystemConfigService.DEVICE_STABLE_ONLINE_AUTO_UNLOCK_ENABLED),
                eq(true))).thenReturn(enabled);
        when(config.getInt(eq(SystemConfigService.DEVICE_STABLE_ONLINE_AUTO_UNLOCK_MINUTES),
                anyInt())).thenReturn(5);
        return config;
    }

    private int run(DeviceInfo device, boolean enabled, OpsExceptionService exceptions) {
        DeviceInfoMapper devices = mock(DeviceInfoMapper.class);
        when(devices.findByOnlineStatusAndSalesLockedTrueAndOnlineSinceBefore(
                eq("ONLINE"), any(Instant.class), eq(500))).thenReturn(List.of(device));
        when(devices.findByIdForUpdate("CAB-AUTO")).thenReturn(Optional.of(device));
        return service(devices, config(enabled), exceptions).autoUnlockStableOnlineDevices();
    }

    @Test
    void offlineLockStableOnlineFiveMinutes_autoUnlocksAndResolvesFault() {
        DeviceInfo device = lockedDevice("OFFLINE", "离线超时自动停售（超 10 分钟）", 6);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        assertEquals(1, run(device, true, exceptions));
        assertFalse(device.salesLockedEnabled());
        assertNull(device.getSalesLockReasonCode());
        verify(exceptions).resolveOfflineAutoLockFault(eq("CAB-AUTO"), anyString());
    }

    @Test
    void legacyOfflineLockWithoutReasonCode_autoUnlocks() {
        DeviceInfo device = lockedDevice(null, "离线超时自动停售（超 10 分钟）", 30);
        assertEquals(1, run(device, true, mock(OpsExceptionService.class)));
        assertFalse(device.salesLockedEnabled());
    }

    @Test
    void maintenanceManualLifecycleLocks_neverAutoUnlock() {
        for (String code : List.of("MAINTENANCE", "MANUAL", "LIFECYCLE")) {
            DeviceInfo device = lockedDevice(code, "离线超时自动停售（超 10 分钟）", 60);
            assertEquals(0, run(device, true, mock(OpsExceptionService.class)), code);
            assertTrue(device.salesLockedEnabled(), code);
        }
    }

    @Test
    void jitterOnlineSinceNotYetStable_doesNotUnlock() {
        DeviceInfo device = lockedDevice("OFFLINE", "离线超时自动停售（超 10 分钟）", 2);
        assertEquals(0, run(device, true, mock(OpsExceptionService.class)));
        assertTrue(device.salesLockedEnabled());
    }

    @Test
    void saleForbiddenOrNonDeployed_doesNotUnlock() {
        DeviceInfo forbidden = lockedDevice("OFFLINE", "离线超时自动停售", 30);
        forbidden.setSaleForbidden(true);
        assertEquals(0, run(forbidden, true, mock(OpsExceptionService.class)));

        DeviceInfo returning = lockedDevice("OFFLINE", "离线超时自动停售", 30);
        returning.setLifecycleStatus("RETURNING");
        assertEquals(0, run(returning, true, mock(OpsExceptionService.class)));
    }

    @Test
    void disabledByConfig_doesNothing() {
        DeviceInfo device = lockedDevice("OFFLINE", "离线超时自动停售", 30);
        assertEquals(0, run(device, false, mock(OpsExceptionService.class)));
        assertTrue(device.salesLockedEnabled());
    }
}

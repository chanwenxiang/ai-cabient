package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 电源感知：无信号绝不触发；断供自动停售（POWER 锁因）；恢复只解电源锁；
 * 电池将尽（估算剩余 &lt;10 分钟）拦截新开门。
 */
class DevicePowerServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T08:00:00Z");

    private DeviceInfo device() {
        DeviceInfo d = new DeviceInfo();
        d.setDeviceId("CAB-POWER");
        d.setOnlineStatus("ONLINE");
        d.setSalesLocked(false);
        d.setLifecycleStatus("DEPLOYED");
        return d;
    }

    private DevicePowerService service(DeviceInfo device, DeviceInfoMapper mapper) {
        when(mapper.findByIdForUpdate("CAB-POWER")).thenReturn(Optional.of(device));
        DistributedLockService lock = mock(DistributedLockService.class);
        when(lock.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        return new DevicePowerService(mapper, mock(AdminAuditService.class), lock);
    }

    @Test
    void noSignal_neverLocksNeverBlocks() {
        DeviceInfo device = device();
        DeviceInfoMapper mapper = mock(DeviceInfoMapper.class);
        DevicePowerService svc = service(device, mapper);
        assertEquals(DevicePowerService.ReportOutcome.NO_SIGNAL,
                svc.reportPower("CAB-POWER", null, null, NOW));
        assertFalse(device.salesLockedEnabled());
        assertNull(device.getPowerSupplyStatus());
        verify(mapper, never()).save(device);
        // 无信号：电池将尽判据恒 false，开门不拦。
        assertFalse(DevicePowerService.isBatteryCritical(device, NOW.plusSeconds(3600)));
        DevicePowerService.ensureBatteryNotCritical(device, NOW.plusSeconds(3600));
    }

    @Test
    void outage_autoLocksWithPowerReasonCode_andKeepsFirstOutageSince() {
        DeviceInfo device = device();
        DevicePowerService svc = service(device, mock(DeviceInfoMapper.class));
        assertEquals(DevicePowerService.ReportOutcome.OUTAGE_LOCKED,
                svc.reportPower("CAB-POWER", false, 80, NOW));
        assertTrue(device.salesLockedEnabled());
        assertEquals("POWER", device.getSalesLockReasonCode());
        assertEquals("BATTERY", device.getPowerSupplyStatus());
        assertEquals(NOW, device.getPowerOutageSince());
        assertEquals(80, device.getBatteryLevelPercent());
        // 重复断供上报不刷新起始时刻（估算锚点不漂移）。
        svc.reportPower("CAB-POWER", false, 60, NOW.plusSeconds(600));
        assertEquals(NOW, device.getPowerOutageSince());
    }

    @Test
    void outageOnMaintenanceLock_doesNotOverwrite_andRestoreDoesNotUnlock() {
        DeviceInfo device = device();
        device.setSalesLocked(true);
        device.setSalesLockReasonCode("MAINTENANCE");
        device.setSalesLockReason("柜机维修中");
        DevicePowerService svc = service(device, mock(DeviceInfoMapper.class));
        svc.reportPower("CAB-POWER", false, null, NOW);
        assertEquals("MAINTENANCE", device.getSalesLockReasonCode());
        assertEquals(DevicePowerService.ReportOutcome.RESTORED_KEPT_LOCK,
                svc.reportPower("CAB-POWER", true, null, NOW.plusSeconds(600)));
        assertTrue(device.salesLockedEnabled());
        assertEquals("MAINTENANCE", device.getSalesLockReasonCode());
        assertEquals("MAINS", device.getPowerSupplyStatus());
        assertNull(device.getPowerOutageSince());
    }

    @Test
    void restore_unlocksOnlyPowerLock() {
        DeviceInfo device = device();
        DeviceInfoMapper mapper = mock(DeviceInfoMapper.class);
        DevicePowerService svc = service(device, mapper);
        svc.reportPower("CAB-POWER", false, null, NOW);
        assertEquals(DevicePowerService.ReportOutcome.RESTORED_UNLOCKED,
                svc.reportPower("CAB-POWER", true, 95, NOW.plusSeconds(900)));
        assertFalse(device.salesLockedEnabled());
        assertNull(device.getSalesLockReasonCode());
        assertEquals("MAINS", device.getPowerSupplyStatus());
        verify(mapper).clearPowerOutageSince("CAB-POWER");
        verify(mapper).clearSalesLockMeta("CAB-POWER");
    }

    @Test
    void restoreWithSaleForbidden_keepsLock() {
        DeviceInfo device = device();
        device.setSaleForbidden(true);
        DevicePowerService svc = service(device, mock(DeviceInfoMapper.class));
        svc.reportPower("CAB-POWER", false, null, NOW);
        // 断供时未锁（saleForbidden 不等于 salesLocked）会被电源锁上；恢复时禁售在身不解。
        assertEquals(DevicePowerService.ReportOutcome.RESTORED_KEPT_LOCK,
                svc.reportPower("CAB-POWER", true, null, NOW.plusSeconds(300)));
        assertTrue(device.salesLockedEnabled());
    }

    /** 断供中人工解锁后，后续心跳重复上报断供不得立刻重锁；市电恢复再断供是新边沿，重新锁。 */
    @Test
    void manualUnlockDuringOutage_notRelockedOnRepeatReport() {
        DeviceInfo device = device();
        DevicePowerService svc = service(device, mock(DeviceInfoMapper.class));
        svc.reportPower("CAB-POWER", false, null, NOW);
        assertTrue(device.salesLockedEnabled());
        // 运营人工解锁（模拟 DeviceSalesLockService 解锁后的库态）
        device.setSalesLocked(false);
        device.setSalesLockReason(null);
        device.setSalesLockReasonCode(null);
        assertEquals(DevicePowerService.ReportOutcome.RECORDED,
                svc.reportPower("CAB-POWER", false, null, NOW.plusSeconds(300)));
        assertFalse(device.salesLockedEnabled());
        // 市电恢复（未锁，RECORDED）后再断供：新边沿重新自动停售
        svc.reportPower("CAB-POWER", true, null, NOW.plusSeconds(600));
        assertEquals(DevicePowerService.ReportOutcome.OUTAGE_LOCKED,
                svc.reportPower("CAB-POWER", false, null, NOW.plusSeconds(900)));
        assertTrue(device.salesLockedEnabled());
        assertEquals("POWER", device.getSalesLockReasonCode());
    }

    @Test
    void batteryCritical_afterTwentyMinutesOutage_blocksOpenDoor() {
        DeviceInfo device = device();
        DevicePowerService svc = service(device, mock(DeviceInfoMapper.class));
        svc.reportPower("CAB-POWER", false, null, NOW);
        // 断供 19 分钟：估算剩余 11 分钟，不拦（电源锁本身已停售，此闸管人工解锁绕过）。
        assertFalse(DevicePowerService.isBatteryCritical(device, NOW.plusSeconds(19 * 60)));
        // 断供 21 分钟：估算剩余 9 分钟 <10，拦截。
        assertTrue(DevicePowerService.isBatteryCritical(device, NOW.plusSeconds(21 * 60)));
        assertThrows(ResponseStatusException.class,
                () -> DevicePowerService.ensureBatteryNotCritical(device, NOW.plusSeconds(21 * 60)));
        // 市电恢复后不再拦截。
        svc.reportPower("CAB-POWER", true, null, NOW.plusSeconds(22 * 60));
        assertFalse(DevicePowerService.isBatteryCritical(device, NOW.plusSeconds(60 * 60)));
    }

    @Test
    void batteryCritical_lowReportedPercent_blocksEvenEarly() {
        DeviceInfo device = device();
        DevicePowerService svc = service(device, mock(DeviceInfoMapper.class));
        svc.reportPower("CAB-POWER", false, 8, NOW);
        assertTrue(DevicePowerService.isBatteryCritical(device, NOW.plusSeconds(60)));
    }

    @Test
    void invalidBatteryPercent_ignoredNotStored() {
        DeviceInfo device = device();
        DevicePowerService svc = service(device, mock(DeviceInfoMapper.class));
        svc.reportPower("CAB-POWER", false, 150, NOW);
        assertNull(device.getBatteryLevelPercent());
    }
}

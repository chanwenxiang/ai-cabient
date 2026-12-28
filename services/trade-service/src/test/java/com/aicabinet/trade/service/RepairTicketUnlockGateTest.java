package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.RepairTicket;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.RepairTicketEventMapper;
import com.aicabinet.trade.mapper.RepairTicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** H29：维修 DONE 解锁前必须确认同设备没有其它未完结工单。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RepairTicketUnlockGateTest {

    @Mock private RepairTicketMapper ticketMapper;
    @Mock private RepairTicketEventMapper eventMapper;
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private DeviceSalesLockService salesLockService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private DisplaySnapshotHelper displaySnapshotHelper;

    private RepairTicketService service;

    @BeforeEach
    void setUp() {
        service = new RepairTicketService(ticketMapper, eventMapper, deviceInfoMapper,
                permissionService, merchantScopeService, salesLockService, opsExceptionService,
                distributedLockService, null, displaySnapshotHelper);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        lenient().doNothing().when(permissionService).requirePermission(anyLong(), anyString());
        lenient().doNothing().when(merchantScopeService).requireDeviceAccess(anyLong(), anyString());
    }

    private RepairTicket ticket(long id, String deviceId, String status) {
        RepairTicket ticket = new RepairTicket();
        ticket.setTicketId(id);
        ticket.setDeviceId(deviceId);
        ticket.setStatus(status);
        ticket.setCreatedAt(java.time.Instant.now());
        ticket.setUpdatedAt(java.time.Instant.now());
        return ticket;
    }

    private DeviceInfo lockedDevice(String deviceId) {
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId(deviceId);
        device.setSalesLocked(true);
        return device;
    }

    @Test
    void doneWithUnlock_otherOpenTicketExists_deviceStaysLocked() {
        RepairTicket done = ticket(1L, "DEV-H29", "IN_PROGRESS");
        when(ticketMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(done));
        when(deviceInfoMapper.selectById("DEV-H29")).thenReturn(lockedDevice("DEV-H29"));
        // 同设备还有另一张 OPEN 工单
        when(ticketMapper.selectCount(any())).thenReturn(1L);

        var result = service.transition(9L, 1L, "DONE", "修好了", true);

        verify(salesLockService, never()).applySalesLock(anyLong(), any(), anyBoolean(), anyString(), anyBoolean());
        verify(opsExceptionService, never()).resolveSystem(anyString(), anyString(), anyString());
        assertEquals("DONE", done.getStatus(), "自身工单照常完结");
        // 跳过解锁必须如实回给前端，不得再假报「已完成并解锁」
        assertEquals(RepairTicketService.UNLOCK_SKIPPED_OTHER_OPEN, result.unlockResult());
        assertEquals(Boolean.FALSE, result.deviceUnlocked());
    }

    @Test
    void doneWithUnlock_noOtherOpenTicket_deviceUnlocked() {
        RepairTicket done = ticket(2L, "DEV-H29B", "IN_PROGRESS");
        when(ticketMapper.findByIdForUpdate(2L)).thenReturn(Optional.of(done));
        DeviceInfo device = lockedDevice("DEV-H29B");
        when(deviceInfoMapper.selectById("DEV-H29B")).thenReturn(device);
        when(ticketMapper.selectCount(any())).thenReturn(0L);
        when(salesLockService.applySalesLock(eq(9L), eq(device), eq(false), anyString(), eq(true)))
                .thenReturn("LOCAL-test");

        var result = service.transition(9L, 2L, "DONE", "修好了", true);

        verify(salesLockService).applySalesLock(eq(9L), eq(device), eq(false), anyString(), eq(true));
        verify(opsExceptionService).resolveSystem(eq("DEVICE_FAULT"), eq("DEV-H29B"), anyString());
        // 设备未恢复在线（onlineStatus 未置 ONLINE）不得销 DEVICE_OFFLINE 案
        verify(opsExceptionService, never()).resolveSystem(eq("DEVICE_OFFLINE"), anyString(), anyString());
        assertEquals(RepairTicketService.UNLOCK_UNLOCKED, result.unlockResult());
        assertEquals(Boolean.TRUE, result.deviceUnlocked());
    }

    @Test
    void doneWithUnlock_deviceBackOnline_resolvesOfflineException() {
        RepairTicket done = ticket(3L, "DEV-ONLINE", "IN_PROGRESS");
        when(ticketMapper.findByIdForUpdate(3L)).thenReturn(Optional.of(done));
        DeviceInfo device = lockedDevice("DEV-ONLINE");
        device.setOnlineStatus("ONLINE");
        when(deviceInfoMapper.selectById("DEV-ONLINE")).thenReturn(device);
        when(ticketMapper.selectCount(any())).thenReturn(0L);
        when(salesLockService.applySalesLock(eq(9L), eq(device), eq(false), anyString(), eq(true)))
                .thenReturn("LOCAL-test");

        var result = service.transition(9L, 3L, "DONE", "修好了", true);

        verify(opsExceptionService).resolveSystem(eq("DEVICE_OFFLINE"), eq("DEV-ONLINE"), anyString());
        assertEquals(RepairTicketService.UNLOCK_UNLOCKED, result.unlockResult());
    }

    @Test
    void doneWithUnlock_deviceStillOffline_keepsOfflineException() {
        RepairTicket done = ticket(4L, "DEV-OFFLINE", "IN_PROGRESS");
        when(ticketMapper.findByIdForUpdate(4L)).thenReturn(Optional.of(done));
        DeviceInfo device = lockedDevice("DEV-OFFLINE");
        device.setOnlineStatus("OFFLINE");
        when(deviceInfoMapper.selectById("DEV-OFFLINE")).thenReturn(device);
        when(ticketMapper.selectCount(any())).thenReturn(0L);
        when(salesLockService.applySalesLock(eq(9L), eq(device), eq(false), anyString(), eq(true)))
                .thenReturn("LOCAL-test");

        service.transition(9L, 4L, "DONE", "修好了", true);

        verify(opsExceptionService).resolveSystem(eq("DEVICE_FAULT"), eq("DEV-OFFLINE"), anyString());
        verify(opsExceptionService, never()).resolveSystem(eq("DEVICE_OFFLINE"), anyString(), anyString());
    }

    @Test
    void doneWithUnlock_deviceNotFound_reportsSkippedNotSuccess() {
        RepairTicket done = ticket(5L, "DEV-GONE", "IN_PROGRESS");
        when(ticketMapper.findByIdForUpdate(5L)).thenReturn(Optional.of(done));
        when(deviceInfoMapper.selectById("DEV-GONE")).thenReturn(null);

        var result = service.transition(9L, 5L, "DONE", "修好了", true);

        assertEquals("DONE", done.getStatus());
        assertEquals(RepairTicketService.UNLOCK_SKIPPED_DEVICE_NOT_FOUND, result.unlockResult());
        assertEquals(Boolean.FALSE, result.deviceUnlocked());
        verify(salesLockService, never()).applySalesLock(anyLong(), any(), anyBoolean(), anyString(), anyBoolean());
        verify(opsExceptionService, never()).resolveSystem(anyString(), anyString(), anyString());
    }

    @Test
    void doneWithUnlock_deviceNotLocked_reportsAlreadyUnlocked() {
        RepairTicket done = ticket(6L, "DEV-FREE", "IN_PROGRESS");
        when(ticketMapper.findByIdForUpdate(6L)).thenReturn(Optional.of(done));
        DeviceInfo device = new DeviceInfo();
        device.setDeviceId("DEV-FREE");
        device.setSalesLocked(false);
        device.setOnlineStatus("ONLINE");
        when(deviceInfoMapper.selectById("DEV-FREE")).thenReturn(device);
        when(ticketMapper.selectCount(any())).thenReturn(0L);

        var result = service.transition(9L, 6L, "DONE", "修好了", true);

        assertEquals(RepairTicketService.UNLOCK_ALREADY_UNLOCKED, result.unlockResult());
        assertEquals(Boolean.TRUE, result.deviceUnlocked());
        verify(salesLockService, never()).applySalesLock(anyLong(), any(), anyBoolean(), anyString(), anyBoolean());
    }
}

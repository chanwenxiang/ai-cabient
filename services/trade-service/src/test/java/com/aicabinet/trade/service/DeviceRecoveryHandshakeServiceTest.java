package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.JiangyiDevice;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeviceRecoveryHandshakeServiceTest {

    private DeviceInfoMapper devices;
    private JiangyiDeviceMapper jiangyiDevices;
    private ShoppingSessionMapper sessions;
    private DeviceSalesLockService salesLock;
    private OpsExceptionService exceptions;
    private DeviceRecoveryHandshakeService service;
    private DeviceInfo device;

    @BeforeEach
    void setUp() {
        devices = mock(DeviceInfoMapper.class);
        jiangyiDevices = mock(JiangyiDeviceMapper.class);
        sessions = mock(ShoppingSessionMapper.class);
        salesLock = mock(DeviceSalesLockService.class);
        exceptions = mock(OpsExceptionService.class);
        service = new DeviceRecoveryHandshakeService(devices, jiangyiDevices, sessions,
                salesLock, exceptions);
        device = new DeviceInfo();
        device.setDeviceId("CAB-HS");
        device.setSalesLocked(false);
        when(devices.selectById("CAB-HS")).thenReturn(device);
        when(sessions.findByDeviceIdAndStateIn(eq("CAB-HS"), anyList())).thenReturn(List.of());
    }

    @Test
    void doorOpenWithoutActiveSession_locksAndReportsCard() {
        var result = service.handshake("CAB-HS",
                new DeviceRecoveryHandshakeService.HandshakeRequest("open", "close", null));
        assertFalse(result.consistent());
        assertTrue(result.salesLocked());
        verify(salesLock).applySalesLock(eq(0L), eq(device), eq(true), anyString(), eq(true));
        verify(exceptions).report(eq("DEVICE_FAULT"), eq("HIGH"), any(),
                eq("recovery-handshake:CAB-HS"),
                eq(DeviceRecoveryHandshakeService.MISMATCH_TITLE), anyString());
    }

    @Test
    void consistentReport_resolvesCardAndDoesNotLock() {
        JiangyiDevice jiangyi = new JiangyiDevice();
        jiangyi.setTopologyVersion(3);
        when(jiangyiDevices.selectById("CAB-HS")).thenReturn(jiangyi);
        var result = service.handshake("CAB-HS",
                new DeviceRecoveryHandshakeService.HandshakeRequest("close", "close", 3));
        assertTrue(result.consistent());
        assertTrue(result.gaps().isEmpty());
        verify(salesLock, never()).applySalesLock(any(), any(), anyBoolean(), anyString(), anyBoolean());
        verify(exceptions).resolveSystem("DEVICE_FAULT", "recovery-handshake:CAB-HS",
                "设备恢复对账一致，自动关闭不一致待办");
    }

    @Test
    void missingVendorSignals_recordGapsWithoutLocking() {
        var result = service.handshake("CAB-HS", null);
        assertTrue(result.consistent());
        assertEquals(3, result.gaps().size());
        verify(salesLock, never()).applySalesLock(any(), any(), anyBoolean(), anyString(), anyBoolean());
    }

    @Test
    void topologyVersionMismatch_locks() {
        JiangyiDevice jiangyi = new JiangyiDevice();
        jiangyi.setTopologyVersion(5);
        when(jiangyiDevices.selectById("CAB-HS")).thenReturn(jiangyi);
        var result = service.handshake("CAB-HS",
                new DeviceRecoveryHandshakeService.HandshakeRequest("close", "close", 4));
        assertFalse(result.consistent());
        verify(salesLock).applySalesLock(eq(0L), eq(device), eq(true), anyString(), eq(true));
    }

    @Test
    void alreadyLockedDevice_mismatchDoesNotOverwriteOriginalLock() {
        device.setSalesLocked(true);
        device.setSalesLockReasonCode("MAINTENANCE");
        var result = service.handshake("CAB-HS",
                new DeviceRecoveryHandshakeService.HandshakeRequest("open", null, null));
        assertFalse(result.consistent());
        assertTrue(result.salesLocked());
        verify(salesLock, never()).applySalesLock(any(), any(), anyBoolean(), anyString(), anyBoolean());
        verify(exceptions).report(eq("DEVICE_FAULT"), eq("HIGH"), any(), anyString(),
                eq(DeviceRecoveryHandshakeService.MISMATCH_TITLE), anyString());
    }

    @Test
    void invalidStateValue_rejected400NotLocked() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.handshake("CAB-HS",
                        new DeviceRecoveryHandshakeService.HandshakeRequest("ajar", null, null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(salesLock, never()).applySalesLock(any(), any(), anyBoolean(), anyString(), anyBoolean());
    }
}

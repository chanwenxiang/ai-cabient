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
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RepairTicketConcurrencyTest {

    @Mock private RepairTicketMapper ticketMapper;
    @Mock private RepairTicketEventMapper eventMapper;
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private DeviceSalesLockService salesLockService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DistributedLockService distributedLockService;

    private RepairTicketService service;

    @BeforeEach
    void setUp() {
        service = new RepairTicketService(ticketMapper, eventMapper, deviceInfoMapper,
                permissionService, merchantScopeService, salesLockService, opsExceptionService,
                distributedLockService, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void create_whenLockBusy_rejectsWithConflict() {
        when(deviceInfoMapper.selectById("CAB-001")).thenReturn(new DeviceInfo());
        when(distributedLockService.tryLock(
                RepairTicketService.repairDeviceLockKey("CAB-001"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(1L, "CAB-001", "屏幕故障", null, null, null, null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void transition_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                RepairTicketService.ticketLockKey(42L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.transition(1L, 42L, "IN_PROGRESS", "start"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void update_whenTicketNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                RepairTicketService.ticketLockKey(7L), 60L, 5L))
                .thenReturn(true);
        when(ticketMapper.findByIdForUpdate(7L)).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.update(1L, 7L, "title", null, null, null, null));

        verify(distributedLockService).unlock(RepairTicketService.ticketLockKey(7L));
    }

    private RepairTicket ticket(String status) {
        RepairTicket ticket = new RepairTicket();
        ticket.setTicketId(42L);
        ticket.setDeviceId("CAB-001");
        ticket.setTitle("屏幕故障");
        ticket.setStatus(status);
        when(distributedLockService.tryLock(RepairTicketService.ticketLockKey(42L), 60L, 5L))
                .thenReturn(true);
        when(ticketMapper.findByIdForUpdate(42L)).thenReturn(Optional.of(ticket));
        return ticket;
    }

    @Test
    void transition_cancelWithoutReason_isBadRequest() {
        ticket("OPEN");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.transition(1L, 42L, "CANCELLED", " "));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void transition_cancelWithReason_cancelsAndAudits() {
        RepairTicket ticket = ticket("IN_PROGRESS");
        AdminAuditService auditService = org.mockito.Mockito.mock(AdminAuditService.class);
        service.setAuditService(auditService);

        var dto = service.transition(1L, 42L, "CANCELLED", "误报，设备正常");

        assertEquals("CANCELLED", dto.status());
        assertEquals("CANCELLED", ticket.getStatus());
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("REPAIR_TICKET_CANCEL"),
                org.mockito.ArgumentMatchers.eq("REPAIR_TICKET"),
                org.mockito.ArgumentMatchers.eq("42"),
                org.mockito.ArgumentMatchers.contains("误报"));
    }

    @Test
    void transition_cancelAlreadyCancelled_isIdempotent() {
        ticket("CANCELLED");
        var dto = service.transition(1L, 42L, "CANCELLED", "重复取消");
        assertEquals("CANCELLED", dto.status());
        verify(ticketMapper, org.mockito.Mockito.never()).updateById(
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void transition_cancelDone_isConflict() {
        ticket("DONE");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.transition(1L, 42L, "CANCELLED", "已完成还想取消"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }
}

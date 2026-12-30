package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.RepairTicket;
import com.aicabinet.trade.domain.RepairTicketEvent;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.RepairTicketEventMapper;
import com.aicabinet.trade.mapper.RepairTicketMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 商户端维修申请（V665）：来源标记、scope 收窄、防重复、取消门与白名单。 */
@ExtendWith(MockitoExtension.class)
class MerchantRepairTicketServiceTest {

    @Mock private RepairTicketMapper ticketMapper;
    @Mock private RepairTicketEventMapper eventMapper;
    @Mock private DeviceInfoMapper deviceInfoMapper;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private DeviceSalesLockService salesLockService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private DisplaySnapshotHelper displaySnapshotHelper;
    @Mock private MerchantTeamAdminService merchantTeamAdminService;
    @Mock private AdminAuditService auditService;

    private RepairTicketService service;

    @BeforeEach
    void setUp() {
        service = new RepairTicketService(ticketMapper, eventMapper, deviceInfoMapper,
                permissionService, merchantScopeService, salesLockService, opsExceptionService,
                distributedLockService, null, displaySnapshotHelper);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        service.setMerchantTeamAdminService(merchantTeamAdminService);
        service.setAuditService(auditService);
    }

    private void stubCreateHappyPath() {
        when(deviceInfoMapper.selectById("CAB-001")).thenReturn(new DeviceInfo());
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        when(ticketMapper.insert(any(RepairTicket.class))).thenAnswer(inv -> {
            RepairTicket t = inv.getArgument(0);
            t.setTicketId(99L);
            return 1;
        });
    }

    @Test
    void createForMerchant_success_marksMerchantSourceAndNormalizes() {
        stubCreateHappyPath();

        var dto = service.createForMerchant(7L, "CAB-001", " 门锁打不开 ", "door",
                "bogus-priority", "现场已拍照");

        assertEquals("MERCHANT", dto.source());
        assertEquals("OPEN", dto.status());
        assertEquals("门锁打不开", dto.title());
        assertEquals("DOOR", dto.faultType());
        // priority 非法归一 NORMAL，与平台建单同口径
        assertEquals("NORMAL", dto.priority());
        verify(permissionService).requirePermission(7L, "merchant:repair:request");
        verify(merchantScopeService).requireDeviceAccess(7L, "CAB-001");
        ArgumentCaptor<RepairTicket> captor = ArgumentCaptor.forClass(RepairTicket.class);
        verify(ticketMapper).insert(captor.capture());
        assertEquals("MERCHANT", captor.getValue().getSource());
        assertEquals(7L, captor.getValue().getCreatedBy());
    }

    @Test
    void createForMerchant_deviceOutOfScope_rejected() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问"))
                .when(merchantScopeService).requireDeviceAccess(7L, "CAB-999");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createForMerchant(7L, "CAB-999", "门锁故障", "DOOR", null, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(ticketMapper, never()).insert(any());
    }

    @Test
    void createForMerchant_faultTypeOutsideWhitelist_rejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createForMerchant(7L, "CAB-001", "门锁故障", "SCREEN", null, null));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(ticketMapper, never()).insert(any());
    }

    @Test
    void createForMerchant_titleTooShortOrRemarkTooLong_rejected() {
        assertThrows(ResponseStatusException.class,
                () -> service.createForMerchant(7L, "CAB-001", "门", "DOOR", null, null));
        assertThrows(ResponseStatusException.class,
                () -> service.createForMerchant(7L, "CAB-001", "门锁故障", "DOOR", null,
                        "x".repeat(501)));
        verify(ticketMapper, never()).insert(any());
    }

    @Test
    void createForMerchant_duplicateOpenTicket_rejectedInsideLock() {
        when(deviceInfoMapper.selectById("CAB-001")).thenReturn(new DeviceInfo());
        when(distributedLockService.tryLock(
                RepairTicketService.repairDeviceLockKey("CAB-001"), 60L, 5L)).thenReturn(true);
        RepairTicket existing = new RepairTicket();
        existing.setTicketId(42L);
        existing.setDeviceId("CAB-001");
        existing.setTitle("门锁故障");
        existing.setFaultType("DOOR");
        existing.setStatus("IN_PROGRESS");
        when(ticketMapper.selectOne(any())).thenReturn(existing);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createForMerchant(7L, "CAB-001", "门锁故障", "DOOR", "HIGH", null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason() != null && ex.getReason().contains("42"));
        verify(ticketMapper, never()).insert(any());
        verify(distributedLockService).unlock(RepairTicketService.repairDeviceLockKey("CAB-001"));
    }

    @Test
    void listForMerchant_emptyOrNullScope_returnsEmptyNeverAll() {
        when(merchantScopeService.allowedDeviceIds(7L)).thenReturn(Set.of());
        var empty = service.listForMerchant(7L, null, null, 0, 50);
        assertTrue(empty.items().isEmpty());
        assertEquals(0, empty.total());

        // null 在 ops 口径=全局不限，商户入口必须 fail-closed，绝不返回全量
        when(merchantScopeService.allowedDeviceIds(7L)).thenReturn(null);
        var nullScope = service.listForMerchant(7L, "OPEN", null, 0, 50);
        assertTrue(nullScope.items().isEmpty());
        assertEquals(0, nullScope.total());
        verify(ticketMapper, never()).selectPage(any(), any());
    }

    @Test
    void listForMerchant_merchantIdOutOfScope_rejected() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问"))
                .when(merchantScopeService).requireMerchantAccess(7L, "MCH-OTHER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.listForMerchant(7L, null, "MCH-OTHER", 0, 50));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(ticketMapper, never()).selectPage(any(), any());
    }

    @Test
    void listForMerchant_scoped_returnsMerchantTickets() {
        when(merchantScopeService.allowedDeviceIds(7L)).thenReturn(Set.of("CAB-001"));
        RepairTicket ticket = new RepairTicket();
        ticket.setTicketId(5L);
        ticket.setDeviceId("CAB-001");
        ticket.setMerchantId("MCH-1");
        ticket.setTitle("制冷异常");
        ticket.setFaultType("COOLING");
        ticket.setStatus("OPEN");
        ticket.setSource("MERCHANT");
        Page<RepairTicket> page = new Page<>(1, 50);
        page.setRecords(List.of(ticket));
        page.setTotal(1);
        when(ticketMapper.selectPage(any(), any())).thenReturn(page);

        var result = service.listForMerchant(7L, "OPEN", "MCH-1", 0, 50);

        assertEquals(1, result.total());
        assertEquals("MERCHANT", result.items().get(0).source());
        verify(permissionService).requirePermission(7L, "merchant:repair:view");
        verify(merchantScopeService).requireMerchantAccess(7L, "MCH-1");
    }

    private RepairTicket stubTicketForCancel(String status, String source) {
        RepairTicket ticket = new RepairTicket();
        ticket.setTicketId(42L);
        ticket.setDeviceId("CAB-001");
        ticket.setTitle("门锁故障");
        ticket.setStatus(status);
        ticket.setSource(source);
        // 取消限创建人：默认创建人=7，与既有用例操作人一致
        ticket.setCreatedBy(7L);
        when(distributedLockService.tryLock(
                RepairTicketService.ticketLockKey(42L), 60L, 5L)).thenReturn(true);
        when(ticketMapper.findByIdForUpdate(42L)).thenReturn(Optional.of(ticket));
        return ticket;
    }

    @Test
    void cancelForMerchant_openMerchantTicket_cancels() {
        RepairTicket ticket = stubTicketForCancel("OPEN", "MERCHANT");

        var dto = service.cancelForMerchant(7L, 42L, "商户取消维修申请");

        assertEquals("CANCELLED", dto.status());
        assertEquals("MERCHANT", dto.source());
        assertEquals("CANCELLED", ticket.getStatus());
        verify(permissionService).requirePermission(7L, "merchant:repair:request");
        verify(merchantScopeService).requireDeviceAccess(7L, "CAB-001");
        verify(eventMapper).insert(any());
    }

    @Test
    void cancelForMerchant_teammateNonAdmin_forbidden() {
        // 同 scope 队友（8）非创建人（7）且非商户管理员：403，不改状态不写事件
        RepairTicket ticket = stubTicketForCancel("OPEN", "MERCHANT");
        when(merchantTeamAdminService.isMerchantAdmin(8L)).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancelForMerchant(8L, 42L, "队友代取消"));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals("OPEN", ticket.getStatus());
        verify(ticketMapper, never()).updateById(any());
        verify(eventMapper, never()).insert(any());
    }

    @Test
    void cancelForMerchant_merchantAdminProxy_cancelsWithTrace() {
        // 商户管理员（9）代取消创建人（7）的申请：成功，事件注明代取消，审计带双方 id
        stubTicketForCancel("OPEN", "MERCHANT");
        when(merchantTeamAdminService.isMerchantAdmin(9L)).thenReturn(true);

        var dto = service.cancelForMerchant(9L, 42L, "柜机已恢复");

        assertEquals("CANCELLED", dto.status());
        ArgumentCaptor<RepairTicketEvent> eventCaptor =
                ArgumentCaptor.forClass(RepairTicketEvent.class);
        verify(eventMapper).insert(eventCaptor.capture());
        assertEquals("CANCEL", eventCaptor.getValue().getAction());
        assertEquals(9L, eventCaptor.getValue().getOperatorId());
        assertTrue(eventCaptor.getValue().getRemark().startsWith("管理员代取消"));
        verify(auditService).appendLog(eq(9L), eq("MERCHANT_REPAIR_TICKET_CANCEL_BY_ADMIN"),
                eq("REPAIR_TICKET"), eq("42"), org.mockito.ArgumentMatchers.contains("creatorId=7"));
    }

    @Test
    void listForMerchant_canCancel_onlyCreatorOrAdmin() {
        when(merchantScopeService.allowedDeviceIds(8L)).thenReturn(Set.of("CAB-001"));
        RepairTicket others = new RepairTicket();
        others.setTicketId(5L);
        others.setDeviceId("CAB-001");
        others.setStatus("OPEN");
        others.setSource("MERCHANT");
        others.setCreatedBy(7L);
        RepairTicket mine = new RepairTicket();
        mine.setTicketId(6L);
        mine.setDeviceId("CAB-001");
        mine.setStatus("OPEN");
        mine.setSource("MERCHANT");
        mine.setCreatedBy(8L);
        Page<RepairTicket> page = new Page<>(1, 50);
        page.setRecords(List.of(others, mine));
        page.setTotal(2);
        when(ticketMapper.selectPage(any(), any())).thenReturn(page);
        when(merchantTeamAdminService.isMerchantAdmin(8L)).thenReturn(false);

        var asTeammate = service.listForMerchant(8L, null, null, 0, 50);
        assertEquals(Boolean.FALSE, asTeammate.items().get(0).canCancel());
        assertEquals(Boolean.TRUE, asTeammate.items().get(1).canCancel());

        when(merchantTeamAdminService.isMerchantAdmin(8L)).thenReturn(true);
        var asAdmin = service.listForMerchant(8L, null, null, 0, 50);
        assertEquals(Boolean.TRUE, asAdmin.items().get(0).canCancel());
    }

    @Test
    void cancelForMerchant_alreadyCancelled_idempotent() {
        stubTicketForCancel("CANCELLED", "MERCHANT");

        var dto = service.cancelForMerchant(7L, 42L, "商户取消维修申请");

        assertEquals("CANCELLED", dto.status());
        verify(ticketMapper, never()).updateById(any());
        verify(eventMapper, never()).insert(any());
    }

    @Test
    void cancelForMerchant_opsTicketOrNotOpen_rejected() {
        stubTicketForCancel("OPEN", "OPS");
        ResponseStatusException ops = assertThrows(ResponseStatusException.class,
                () -> service.cancelForMerchant(7L, 42L, "取消"));
        assertEquals(HttpStatus.CONFLICT, ops.getStatusCode());

        stubTicketForCancel("IN_PROGRESS", "MERCHANT");
        ResponseStatusException inProgress = assertThrows(ResponseStatusException.class,
                () -> service.cancelForMerchant(7L, 42L, "取消"));
        assertEquals(HttpStatus.CONFLICT, inProgress.getStatusCode());
        verify(ticketMapper, never()).updateById(any());
    }

    @Test
    void cancelForMerchant_deviceOutOfScope_rejected() {
        stubTicketForCancel("OPEN", "MERCHANT");
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问"))
                .when(merchantScopeService).requireDeviceAccess(7L, "CAB-001");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancelForMerchant(7L, 42L, "取消"));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(ticketMapper, never()).updateById(any());
    }

    @Test
    void detailForMerchant_deviceOutOfScope_rejected() {
        RepairTicket ticket = new RepairTicket();
        ticket.setTicketId(42L);
        ticket.setDeviceId("CAB-999");
        ticket.setSource("MERCHANT");
        when(ticketMapper.selectById(42L)).thenReturn(ticket);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问"))
                .when(merchantScopeService).requireDeviceAccess(eq(7L), anyString());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.detailForMerchant(7L, 42L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(eventMapper, never()).selectList(any());
        verify(ticketMapper, never()).selectPage(any(), any());
    }
}

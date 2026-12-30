package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.RepairTicket;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.RepairTicketEventMapper;
import com.aicabinet.trade.mapper.RepairTicketMapper;
import com.aicabinet.trade.support.IdempotencyKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V672 商户维修创建后端幂等键：同键回放、异载荷 409、超长 400、异主体不冲突。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MerchantRepairIdempotencyTest {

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
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        lenient().when(deviceInfoMapper.selectById("CAB-001")).thenReturn(new DeviceInfo());
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L)))
                .thenReturn(true);
    }

    private RepairTicket existing(long creatorId, String fingerprint) {
        RepairTicket ticket = new RepairTicket();
        ticket.setTicketId(42L);
        ticket.setDeviceId("CAB-001");
        ticket.setTitle("门锁故障");
        ticket.setFaultType("DOOR");
        ticket.setPriority("NORMAL");
        ticket.setStatus("OPEN");
        ticket.setSource("MERCHANT");
        ticket.setCreatedBy(creatorId);
        ticket.setIdempotencyKey("repair-key-1");
        ticket.setPayloadFingerprint(fingerprint);
        return ticket;
    }

    private String fingerprint() {
        return IdempotencyKeys.fingerprint("CAB-001", "门锁故障", "DOOR", "NORMAL", null);
    }

    @Test
    void sameKeySamePayload_replaysOriginalWithoutInsert() {
        when(ticketMapper.findByCreatedByAndIdempotencyKey(7L, "repair-key-1"))
                .thenReturn(Optional.of(existing(7L, fingerprint())));

        var dto = service.createForMerchant(7L, "CAB-001", "门锁故障", "DOOR",
                "NORMAL", null, "repair-key-1");

        assertEquals(42L, dto.ticketId());
        verify(ticketMapper, never()).insertIfAbsent(any());
        verify(ticketMapper, never()).insert(any());
        verify(eventMapper, never()).insert(any());
    }

    @Test
    void sameKeyDifferentPayload_conflict409() {
        when(ticketMapper.findByCreatedByAndIdempotencyKey(7L, "repair-key-1"))
                .thenReturn(Optional.of(existing(7L, fingerprint())));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createForMerchant(7L, "CAB-001", "屏幕故障", "DOOR",
                        "NORMAL", null, "repair-key-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(ticketMapper, never()).insertIfAbsent(any());
    }

    @Test
    void overlongKey_badRequest400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createForMerchant(7L, "CAB-001", "门锁故障", "DOOR",
                        "NORMAL", null, "x".repeat(65)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(ticketMapper, never()).insertIfAbsent(any());
    }

    @Test
    void sameKeyDifferentCreator_createsNewTicket() {
        when(ticketMapper.findByCreatedByAndIdempotencyKey(8L, "repair-key-1"))
                .thenReturn(Optional.empty());
        when(ticketMapper.selectOne(any())).thenReturn(null);
        when(ticketMapper.insertIfAbsent(any(RepairTicket.class))).thenAnswer(inv -> {
            RepairTicket ticket = inv.getArgument(0);
            ticket.setTicketId(99L);
            assertEquals("repair-key-1", ticket.getIdempotencyKey());
            assertEquals(fingerprint(), ticket.getPayloadFingerprint());
            return 1;
        });

        var dto = service.createForMerchant(8L, "CAB-001", "门锁故障", "DOOR",
                "NORMAL", null, "repair-key-1");

        assertEquals(99L, dto.ticketId());
    }
}

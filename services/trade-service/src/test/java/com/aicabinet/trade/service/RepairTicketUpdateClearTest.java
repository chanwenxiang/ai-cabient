package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.RepairTicket;
import com.aicabinet.trade.domain.RepairTicketEvent;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.RepairTicketEventMapper;
import com.aicabinet.trade.mapper.RepairTicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 维修工单可空列清空落库 + 流转 remark 长度。
 * 负向漂移：去掉显式 wrapper set 后，清空只改内存实体、updateById 跳 null，
 * 下列 verify(ticketMapper).update(isNull(), any()) 即红。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RepairTicketUpdateClearTest {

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
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                RepairTicket.class);
        service = new RepairTicketService(ticketMapper, eventMapper, deviceInfoMapper,
                permissionService, merchantScopeService, salesLockService, opsExceptionService,
                distributedLockService, null, displaySnapshotHelper);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    private RepairTicket openTicket() {
        RepairTicket ticket = new RepairTicket();
        ticket.setTicketId(1L);
        ticket.setDeviceId("DEV-1");
        ticket.setTitle("柜机故障");
        ticket.setFaultType("制冷异常");
        ticket.setAssignee("张三");
        ticket.setRemark("旧备注");
        ticket.setStatus("OPEN");
        ticket.setPriority("NORMAL");
        when(ticketMapper.findByIdForUpdate(1L)).thenReturn(Optional.of(ticket));
        return ticket;
    }

    @Test
    void update_clearFaultTypeAndAssignee_explicitlySetsNullColumns() {
        RepairTicket ticket = openTicket();

        var dto = service.update(9L, 1L, null, "", "  ", null, "");

        assertNull(ticket.getFaultType());
        assertNull(ticket.getAssignee());
        assertNull(ticket.getRemark());
        assertNull(dto.faultType());
        assertNull(dto.assignee());
        // updateById 跳 null，必须另有 wrapper 显式 set 三列（含 null）才算落库
        verify(ticketMapper).update(isNull(), any());
    }

    @Test
    void transition_remarkOver512_badRequestBeforeMutation() {
        RepairTicket ticket = openTicket();

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.transition(9L, 1L, "IN_PROGRESS", "x".repeat(513), false));

        assertEquals(HttpStatus.BAD_REQUEST, e.getStatusCode());
        assertEquals("OPEN", ticket.getStatus(), "校验失败不得先改状态");
        verify(ticketMapper, never()).updateById(any(RepairTicket.class));
    }

    @Test
    void transition_remarkWithin512_eventRemarkTruncatedTo255() {
        openTicket();

        service.transition(9L, 1L, "IN_PROGRESS", "y".repeat(300), false);

        ArgumentCaptor<RepairTicketEvent> captor = ArgumentCaptor.forClass(RepairTicketEvent.class);
        verify(eventMapper).insert(captor.capture());
        assertTrue(captor.getValue().getRemark().length() <= 255,
                "事件表 remark VARCHAR(255)，超长须截断而非整单 500");
    }
}

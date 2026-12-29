package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.DisputeTicketDto;
import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DisputeMessageMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * listTickets 设备范围回归：全局账号走 pushdown=null 的无范围 search，
 * 与工作台 countByStatus 同源，孤儿会话工单（session 已删）也列得出；
 * 全局传非法 deviceId 返回空页不抛错；域受限仍按集合下推。
 */
@ExtendWith(MockitoExtension.class)
class DisputeServiceListTicketsTest {

    @Mock DisputeTicketMapper disputeRepository;
    @Mock DisputeMessageMapper disputeMessageRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock JiangyiOrderVideoService jiangyiOrderVideoService;
    @Mock FileAttachmentService fileAttachmentService;

    private DisputeService service;

    @BeforeEach
    void setUp() {
        service = new DisputeService(
                disputeRepository, disputeMessageRepository, sessionRepository, orderRepository,
                mock(SettlementService.class), new ObjectMapper(), mock(MinioVideoService.class),
                jiangyiOrderVideoService, mock(AdminAuditService.class),
                mock(RiskControlService.class), permissionService, merchantScopeService,
                mock(MerchantFeaturePackService.class), mock(MerchantPortalGuard.class),
                mock(SkuCatalogMapper.class), mock(DisputeSlaProperties.class),
                mock(UserInfoMapper.class), mock(OpsExceptionService.class),
                fileAttachmentService, mock(RefundPolicyService.class),
                mock(OrderPaymentService.class), mock(DistributedLockService.class),
                mock(SystemConfigService.class), null, mock(SessionService.class),
                mock(CabinetMetrics.class), mock(MerchantSkuPricingService.class));
    }

    private DisputeTicket orphanTicket() {
        DisputeTicket t = new DisputeTicket();
        t.setTicketId("DT-ORPHAN");
        t.setSessionId("S-GONE");
        t.setStatus("OPEN");
        t.setReason("孤儿会话工单");
        t.setCreatedAt(Instant.now());
        return t;
    }

    private void stubDtoAssembly() {
        when(sessionRepository.findById("S-GONE")).thenReturn(Optional.empty());
        when(orderRepository.findBySessionId("S-GONE")).thenReturn(Optional.empty());
        when(disputeMessageRepository.findByTicketIdOrderByCreatedAtAsc("DT-ORPHAN"))
                .thenReturn(List.of());
        when(fileAttachmentService.listDisputeEvidence("DT-ORPHAN")).thenReturn(List.of());
        when(jiangyiOrderVideoService.orderNosWithPlayableVideo(any())).thenReturn(Set.of());
    }

    @Test
    void listTickets_globalScope_includesOrphanTicketCountedByCountByStatus() {
        // 全局账号 pushdown 返回 null（不限），不得物化全表设备集合滤掉孤儿工单
        when(merchantScopeService.pushdownDeviceIds(1L, null)).thenReturn(null);
        when(disputeRepository.countByStatus("OPEN")).thenReturn(1L);
        when(disputeRepository.search(eq("OPEN"), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), any()))
                .thenReturn(new PageImpl<>(List.of(orphanTicket()), PageRequest.of(0, 20), 1));
        stubDtoAssembly();

        PageResult<DisputeTicketDto> result = service.listTickets(1L,
                new DisputeService.DisputeTicketListQuery(0, 20, "OPEN", null, null, null, null, null));

        assertEquals(1, result.total());
        assertEquals(disputeRepository.countByStatus("OPEN"), result.total());
        assertEquals("DT-ORPHAN", result.items().get(0).ticketId());
        verify(disputeRepository, never()).searchByDeviceIds(
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void listTickets_globalIllegalDeviceId_returnsEmptyNotError() {
        when(merchantScopeService.pushdownDeviceIds(1L, "NO-SUCH-DEVICE"))
                .thenReturn(List.of("NO-SUCH-DEVICE"));
        when(disputeRepository.searchByDeviceIds(eq("OPEN"), isNull(),
                eq(List.of("NO-SUCH-DEVICE")), isNull(), isNull(), isNull(), isNull(), any()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PageResult<DisputeTicketDto> result = service.listTickets(1L,
                new DisputeService.DisputeTicketListQuery(
                        0, 20, "OPEN", null, "NO-SUCH-DEVICE", null, null, null));

        assertEquals(0, result.total());
        assertEquals(0, result.items().size());
    }

    @Test
    void listTickets_scopedAccount_stillPushesDeviceSet() {
        when(merchantScopeService.pushdownDeviceIds(2L, null)).thenReturn(Set.of("EG-1"));
        when(disputeRepository.searchByDeviceIds(eq("OPEN"), isNull(), eq(Set.of("EG-1")),
                isNull(), isNull(), isNull(), isNull(), any()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        PageResult<DisputeTicketDto> result = service.listTickets(2L,
                new DisputeService.DisputeTicketListQuery(0, 20, "OPEN", null, null, null, null, null));

        assertEquals(0, result.total());
        verify(disputeRepository, never()).search(any(), any(), any(), any(), any(), any(), any());
    }
}

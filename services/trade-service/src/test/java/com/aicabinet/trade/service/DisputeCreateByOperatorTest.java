package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.ShoppingSession;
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
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 后台手动建争议单（客服代建）钉测：此前后台无建单入口。
 * 成功路须与消费者申诉同状态机（OPEN）+ 审计；已有工单防重复建单；
 * 无定位键/类型非法在查会话前拒绝。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DisputeCreateByOperatorTest {

    @Mock DisputeTicketMapper disputeRepository;
    @Mock DisputeMessageMapper disputeMessageRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock JiangyiOrderVideoService jiangyiOrderVideoService;
    @Mock FileAttachmentService fileAttachmentService;
    @Mock AdminAuditService auditService;
    @Mock RiskControlService riskControlService;
    @Mock SessionService sessionService;

    private DisputeService service;

    @BeforeEach
    void setUp() {
        service = new DisputeService(
                disputeRepository, disputeMessageRepository, sessionRepository, orderRepository,
                mock(SettlementService.class), new ObjectMapper(), mock(MinioVideoService.class),
                jiangyiOrderVideoService, auditService,
                riskControlService, permissionService, merchantScopeService,
                mock(MerchantFeaturePackService.class), mock(MerchantPortalGuard.class),
                mock(SkuCatalogMapper.class), mock(DisputeSlaProperties.class),
                mock(UserInfoMapper.class), mock(OpsExceptionService.class),
                fileAttachmentService, mock(RefundPolicyService.class),
                mock(OrderPaymentService.class), mock(DistributedLockService.class),
                mock(SystemConfigService.class), null, sessionService,
                mock(CabinetMetrics.class), mock(MerchantSkuPricingService.class));
    }

    private ShoppingSession completedSession() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-1");
        session.setUserId(7L);
        session.setDeviceId("EG-1");
        session.setState(SessionState.COMPLETED);
        return session;
    }

    @Test
    void createByOperator_completedSession_createsOpenTicketAndAudits() {
        ShoppingSession session = completedSession();
        when(sessionRepository.findByIdForUpdate("S-1")).thenReturn(Optional.of(session));
        when(sessionRepository.findById("S-1")).thenReturn(Optional.of(session));
        when(disputeRepository.findBySessionId("S-1")).thenReturn(Optional.empty());
        when(orderRepository.findBySessionId("S-1")).thenReturn(Optional.empty());
        when(disputeMessageRepository.findByTicketIdOrderByCreatedAtAsc(any()))
                .thenReturn(List.of());
        when(fileAttachmentService.listDisputeEvidence(any())).thenReturn(List.of());
        AtomicReference<DisputeTicket> saved = new AtomicReference<>();
        when(disputeRepository.save(any(DisputeTicket.class))).thenAnswer(inv -> {
            DisputeTicket ticket = inv.getArgument(0);
            saved.set(ticket);
            return ticket;
        });
        when(disputeRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(saved.get()));

        var dto = service.createByOperator(1L, "S-1", null, "PAYMENT", "客服代建：重复扣款", null);

        assertEquals("OPEN", dto.status());
        assertEquals("PAYMENT", dto.category());
        verify(permissionService).requirePermission(1L, "ops:dispute:resolve");
        verify(merchantScopeService).requireDeviceAccess(1L, "EG-1");
        verify(sessionService).transition(session, SessionState.DISPUTED);
        verify(auditService).appendLog(eq(1L), eq("DISPUTE_CREATE_MANUAL"), eq("DISPUTE"),
                eq(dto.ticketId()), any());
    }

    @Test
    void createByOperator_existingTicket_conflictNoDuplicate() {
        ShoppingSession session = completedSession();
        session.setState(SessionState.DISPUTED);
        DisputeTicket existing = new DisputeTicket();
        existing.setTicketId("DT-9");
        existing.setSessionId("S-1");
        existing.setStatus("OPEN");
        when(sessionRepository.findByIdForUpdate("S-1")).thenReturn(Optional.of(session));
        when(disputeRepository.findBySessionId("S-1")).thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createByOperator(1L, "S-1", null, "OTHER", "再建一张", null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("DT-9"), ex.getReason());
        verify(disputeRepository, never()).save(any(DisputeTicket.class));
    }

    @Test
    void createByOperator_missingKeyOrBadCategory_badRequest() {
        ResponseStatusException noKey = assertThrows(ResponseStatusException.class,
                () -> service.createByOperator(1L, " ", null, "OTHER", "原因", null));
        assertEquals(HttpStatus.BAD_REQUEST, noKey.getStatusCode());

        ResponseStatusException badCategory = assertThrows(ResponseStatusException.class,
                () -> service.createByOperator(1L, "S-1", null, "NOPE", "原因", null));
        assertEquals(HttpStatus.BAD_REQUEST, badCategory.getStatusCode());
        verify(sessionRepository, never()).findByIdForUpdate(any());
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.domain.DisputeMessage;
import com.aicabinet.trade.domain.DisputeSupplementIdempotency;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DisputeMessageMapper;
import com.aicabinet.trade.mapper.DisputeSupplementIdempotencyMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.IdempotencyKeys;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V672 争议补充后端幂等键：同键回放不重复追加、异载荷 409、超长 400、异主体不冲突。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DisputeSupplementIdempotencyTest {

    @Mock DisputeTicketMapper disputeRepository;
    @Mock DisputeMessageMapper disputeMessageRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock SettlementService settlementService;
    @Mock JiangyiOrderVideoService jiangyiOrderVideoService;
    @Mock FileAttachmentService fileAttachmentService;
    @Mock AdminAuditService auditService;
    @Mock OpsExceptionService opsExceptionService;
    @Mock OrderPaymentService orderPaymentService;
    @Mock DistributedLockService distributedLockService;
    @Mock SessionService sessionService;
    @Mock SkuCatalogMapper skuCatalogRepository;
    @Mock DisputeSupplementIdempotencyMapper supplementRepository;

    private DisputeService service;
    private DisputeTicket ticket;

    @BeforeEach
    void setUp() {
        service = new DisputeService(
                disputeRepository, disputeMessageRepository, sessionRepository, orderRepository,
                settlementService, new ObjectMapper(), mock(MinioVideoService.class),
                jiangyiOrderVideoService, auditService,
                mock(RiskControlService.class), mock(PermissionService.class),
                mock(MerchantScopeService.class), mock(MerchantFeaturePackService.class),
                mock(MerchantPortalGuard.class), skuCatalogRepository,
                mock(DisputeSlaProperties.class), mock(UserInfoMapper.class),
                opsExceptionService, fileAttachmentService, mock(RefundPolicyService.class),
                orderPaymentService, distributedLockService, mock(SystemConfigService.class),
                null, sessionService, mock(CabinetMetrics.class), null);
        ReflectionTestUtils.setField(service, "supplementIdempotencyRepository",
                supplementRepository);

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-1");
        session.setUserId(7L);
        session.setDeviceId("EG-1");
        session.setState(SessionState.DISPUTED);

        ticket = new DisputeTicket();
        ticket.setTicketId("DT-1");
        ticket.setSessionId("S-1");
        ticket.setStatus("OPEN");
        ticket.setReason("申诉");
        ticket.setItems("[]");

        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
        lenient().when(disputeRepository.findById("DT-1"))
                .thenAnswer(inv -> Optional.of(ticket));
        lenient().when(disputeRepository.findByIdForUpdate("DT-1"))
                .thenAnswer(inv -> Optional.of(ticket));
        lenient().when(sessionRepository.findById("S-1")).thenReturn(Optional.of(session));
        lenient().when(disputeMessageRepository.findByTicketIdOrderByCreatedAtAsc(any()))
                .thenReturn(List.of());
        lenient().when(fileAttachmentService.listDisputeEvidence(any())).thenReturn(List.of());
        lenient().when(supplementRepository.insertIfAbsent(any(
                        DisputeSupplementIdempotency.class)))
                .thenAnswer(inv -> {
                    DisputeSupplementIdempotency row = inv.getArgument(0);
                    row.setId(1L);
                    return 1;
                });
        lenient().when(disputeMessageRepository.save(any(DisputeMessage.class)))
                .thenAnswer(inv -> {
                    DisputeMessage message = inv.getArgument(0);
                    message.setMessageId(55L);
                    return message;
                });
    }

    private String fingerprint() {
        return IdempotencyKeys.fingerprint("DT-1", "", "补充说明");
    }

    private DisputeSupplementIdempotency credential(long userId, String fingerprint) {
        DisputeSupplementIdempotency row = new DisputeSupplementIdempotency();
        row.setId(1L);
        row.setUserId(userId);
        row.setIdempotencyKey("supplement-key-1");
        row.setTicketId("DT-1");
        row.setPayloadFingerprint(fingerprint);
        row.setMessageId(55L);
        return row;
    }

    @Test
    void sameKeySamePayload_replaysWithoutAppendingAgain() {
        when(supplementRepository.findByUserIdAndIdempotencyKey(7L, "supplement-key-1"))
                .thenReturn(Optional.of(credential(7L, fingerprint())));

        var dto = service.supplementEvidenceByConsumer(7L, "DT-1", List.of(),
                "补充说明", "supplement-key-1");

        assertEquals("DT-1", dto.ticketId());
        verify(disputeMessageRepository, never()).save(any());
        verify(fileAttachmentService, never()).bindEvidenceToDispute(any(), any(), any());
        verify(supplementRepository, never()).insertIfAbsent(any());
    }

    @Test
    void sameKeyDifferentPayload_conflict409WithoutAppending() {
        when(supplementRepository.findByUserIdAndIdempotencyKey(7L, "supplement-key-1"))
                .thenReturn(Optional.of(credential(7L, fingerprint())));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.supplementEvidenceByConsumer(7L, "DT-1", List.of(),
                        "另一段说明", "supplement-key-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(disputeMessageRepository, never()).save(any());
    }

    @Test
    void overlongKey_badRequest400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.supplementEvidenceByConsumer(7L, "DT-1", List.of(),
                        "补充说明", "x".repeat(65)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(disputeMessageRepository, never()).save(any());
    }

    @Test
    void sameKeyDifferentUser_appendsWithOwnCredential() {
        // 另一用户本人争议单：会话归属切到 8 号，同键不冲突、正常追加并落凭证
        ShoppingSession otherSession = new ShoppingSession();
        otherSession.setSessionId("S-1");
        otherSession.setUserId(8L);
        otherSession.setDeviceId("EG-1");
        otherSession.setState(SessionState.DISPUTED);
        when(sessionRepository.findById("S-1")).thenReturn(Optional.of(otherSession));
        when(supplementRepository.findByUserIdAndIdempotencyKey(8L, "supplement-key-1"))
                .thenReturn(Optional.empty());

        var dto = service.supplementEvidenceByConsumer(8L, "DT-1", List.of(),
                "补充说明", "supplement-key-1");

        assertEquals("DT-1", dto.ticketId());
        verify(supplementRepository).insertIfAbsent(any(DisputeSupplementIdempotency.class));
        verify(disputeMessageRepository).save(any(DisputeMessage.class));
    }
}

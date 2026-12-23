package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.AdminAuditLogMapper;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.service.support.OpsExceptionServiceSupport;
import com.aicabinet.trade.storage.MinioVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsExceptionManualResolveTest {

    @Mock OpsExceptionMapper repository;
    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock AdminAuditService auditService;
    @Mock AdminAuditLogMapper auditRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock SettlementService settlementService;
    @Mock DisputeService disputeService;
    @Mock RepairTicketService repairTicketService;
    @Mock DistributedLockService distributedLockService;
    @Mock SessionService sessionService;
    @Mock MinioVideoService minioVideoService;
    @Mock JiangyiOrderVideoService jiangyiOrderVideoService;

    private OpsExceptionService service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().doAnswer(inv -> {
            ShoppingSession s = inv.getArgument(0);
            SessionState t = inv.getArgument(1);
            s.setState(t);
            return null;
        }).when(sessionService).transition(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        OpsExceptionServiceSupport support = new OpsExceptionServiceSupport(
                auditService, auditRepository, sessionRepository, settlementService, disputeService, repairTicketService,
                sessionService, minioVideoService, jiangyiOrderVideoService);
        service = new OpsExceptionService(repository, permissionService, merchantScopeService, support,
                distributedLockService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        org.mockito.Mockito.lenient().when(minioVideoService.presignPlaybackUrl(org.mockito.ArgumentMatchers.any()))
                .thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(jiangyiOrderVideoService.playByOrderNo(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        org.mockito.Mockito.lenient().when(merchantScopeService.isGlobalScope(org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(true);
    }

    @Test
    void manualResolve_keepsChannelHttpOutsideOuterTransaction() throws Exception {
        assertNull(OpsExceptionService.class.getMethod("manualResolve", Long.class, String.class,
                String.class, List.class, String.class, String.class, Boolean.class, Boolean.class)
                .getAnnotation(Transactional.class));
        assertNotNull(OpsExceptionService.class.getMethod("prepareManualResolve", Long.class, String.class,
                String.class, List.class, String.class, String.class).getAnnotation(Transactional.class));
        assertNotNull(OpsExceptionService.class.getMethod("finalizeManualResolve",
                OpsExceptionService.ManualResolvePlan.class, String.class).getAnnotation(Transactional.class));
    }

    @Test
    void manualResolveWaive_closesOpenDisputeTicket() {
        OpsException item = new OpsException();
        item.setExceptionId("EX-TEST-001");
        item.setExceptionType("RECOGNITION_FAILED");
        item.setStatus("OPEN");
        item.setSessionId("S-TEST-001");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-TEST-001");
        session.setState(SessionState.DISPUTED);

        when(repository.findByIdForUpdate("EX-TEST-001")).thenReturn(Optional.of(item));
        when(auditRepository.findByTargetTypeAndTargetIdOrderByCreatedAtAsc("OPS_EXCEPTION", "EX-TEST-001"))
                .thenReturn(List.of());
        when(sessionRepository.findById("S-TEST-001")).thenReturn(Optional.of(session));
        when(settlementService.waiveAndRefund(session)).thenReturn(0);

        service.manualResolve(10001L, "EX-TEST-001", "WAIVE", List.of(),
                "ops-waive-EX-TEST-001", "E2E test", null, true);

        verify(disputeService).closeOpenTicketForSession(eq(10001L), eq("S-TEST-001"), eq("WAIVE"), eq(List.of()));
        verify(auditService).appendLog(eq(10001L), eq("OPS_EXCEPTION_MANUAL_RESOLVE"),
                eq("OPS_EXCEPTION"), eq("EX-TEST-001"),
                org.mockito.ArgumentMatchers.contains("idempotencyKey=ops-waive-EX-TEST-001"));
    }

    @Test
    void manualResolveWithoutVideoAck_isRejectedBeforeMoneyMove() {
        OpsException item = openException("EX-VIDEO-001", "S-VIDEO-001");
        ShoppingSession session = disputedSession("S-VIDEO-001");
        stubManualResolve(item, session);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.manualResolve(10001L, "EX-VIDEO-001", "WAIVE", List.of(),
                        "ops-waive-EX-VIDEO-001", "no video ack", null, null));

        assertTrue(ex.getStatusCode() == HttpStatus.BAD_REQUEST);
        assertTrue(ex.getReason().contains("无录像仍结案"), ex.getReason());
        verify(settlementService, never()).waiveAndRefund(any());
    }

    @Test
    void manualResolveWithBothVideoAckFlags_isRejected() {
        OpsException item = openException("EX-VIDEO-002", "S-VIDEO-002");
        ShoppingSession session = disputedSession("S-VIDEO-002");
        session.setVideoUri("videos/session-002.mp4");
        stubManualResolve(item, session);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.manualResolve(10001L, "EX-VIDEO-002", "WAIVE", List.of(),
                        "ops-waive-EX-VIDEO-002", "both flags", true, true));

        assertTrue(ex.getStatusCode() == HttpStatus.BAD_REQUEST);
        assertTrue(ex.getReason().contains("录像核验冲突"), ex.getReason());
        verify(settlementService, never()).waiveAndRefund(any());
    }

    @Test
    void manualResolveWithSessionVideo_requiresVideoReviewedAndAllowsIt() {
        OpsException item = openException("EX-VIDEO-003", "S-VIDEO-003");
        ShoppingSession session = disputedSession("S-VIDEO-003");
        session.setVideoUri("videos/session-003.mp4");
        stubManualResolve(item, session);
        when(settlementService.waiveAndRefund(session)).thenReturn(0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.manualResolve(10001L, "EX-VIDEO-003", "WAIVE", List.of(),
                        "ops-waive-EX-VIDEO-003", "no video reviewed", null, true));
        assertTrue(ex.getReason().contains("存在录像"), ex.getReason());

        service.manualResolve(10001L, "EX-VIDEO-003", "WAIVE", List.of(),
                "ops-waive-EX-VIDEO-003", "video reviewed", true, null);
        verify(settlementService).waiveAndRefund(session);
    }

    @Test
    void manualResolveWithJiangyiLedgerVideo_requiresVideoReviewed() {
        OpsException item = openException("EX-VIDEO-JY", "S-VIDEO-JY");
        ShoppingSession session = disputedSession("S-VIDEO-JY");
        // 将邑单 shopping_session.video_uri 为空，但视频台账有可播分片
        stubManualResolve(item, session);
        when(jiangyiOrderVideoService.hasPlayableVideo("S-VIDEO-JY")).thenReturn(true);
        when(settlementService.waiveAndRefund(session)).thenReturn(0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.manualResolve(10001L, "EX-VIDEO-JY", "WAIVE", List.of(),
                        "ops-waive-EX-VIDEO-JY", "no video reviewed", null, true));
        assertTrue(ex.getReason().contains("存在录像"), ex.getReason());

        service.manualResolve(10001L, "EX-VIDEO-JY", "WAIVE", List.of(),
                "ops-waive-EX-VIDEO-JY", "video reviewed", true, null);
        verify(settlementService).waiveAndRefund(session);
    }

    @Test
    void manualResolve_videoGateRejection_writesNoSuccessAudit() {
        OpsException item = openException("EX-VIDEO-AUDIT", "S-VIDEO-AUDIT");
        ShoppingSession session = disputedSession("S-VIDEO-AUDIT");
        session.setVideoUri("videos/session-audit.mp4");
        stubManualResolve(item, session);

        assertThrows(ResponseStatusException.class,
                () -> service.manualResolve(10001L, "EX-VIDEO-AUDIT", "WAIVE", List.of(),
                        "ops-waive-EX-VIDEO-AUDIT", "missing video reviewed", null, null));

        org.mockito.Mockito.verifyNoInteractions(auditService);
        verify(settlementService, never()).waiveAndRefund(any());
    }

    private void stubManualResolve(OpsException item, ShoppingSession session) {
        when(repository.findByIdForUpdate(item.getExceptionId())).thenReturn(Optional.of(item));
        when(auditRepository.findByTargetTypeAndTargetIdOrderByCreatedAtAsc("OPS_EXCEPTION", item.getExceptionId()))
                .thenReturn(List.of());
        when(sessionRepository.findById(session.getSessionId())).thenReturn(Optional.of(session));
    }

    private static OpsException openException(String exceptionId, String sessionId) {
        OpsException item = new OpsException();
        item.setExceptionId(exceptionId);
        item.setExceptionType("RECOGNITION_FAILED");
        item.setStatus("OPEN");
        item.setSessionId(sessionId);
        return item;
    }

    private static ShoppingSession disputedSession(String sessionId) {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId(sessionId);
        session.setState(SessionState.DISPUTED);
        return session;
    }
}

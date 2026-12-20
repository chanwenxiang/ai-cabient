package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.event.DomainEventPublisher;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.support.ApiMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A7：异步识别结算主路径遇到非 typed 运行时异常时，必须与同步路径一致地
 * 置 FAILED + 报 SETTLEMENT_FAILED + 记失败指标，不得让异常逃逸而滞留 SETTLING。
 */
@ExtendWith(MockitoExtension.class)
class SessionSettleAsyncFailureTest {

    @Mock private ShoppingSessionMapper repository;
    @Mock private DeviceServiceClient deviceClient;
    @Mock private UserValidationService userValidationService;
    @Mock private DeviceValidationService deviceValidationService;
    @Mock private SettlementService settlementService;
    @Mock private CabinetMetrics cabinetMetrics;
    @Mock private DomainEventPublisher domainEventPublisher;
    @Mock private GravitySettlementHelper gravityHelper;
    @Mock private RestockGravityEvidenceService gravityEvidenceService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private DistributedLockService distributedLockService;

    private SessionService service;

    @BeforeEach
    void setUp() {
        service = new SessionService(repository, deviceClient, userValidationService, deviceValidationService,
                settlementService, cabinetMetrics, domainEventPublisher,
                gravityHelper, null, null, null, null, null, null, null, orderRepository,
                null, distributedLockService, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        SessionSettleService settleService = new SessionSettleService(
                repository, settlementService, cabinetMetrics, opsExceptionService, service);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sessionSettleService", settleService);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    @Test
    void asyncRecognition_runtimeException_transitionsFailedAndReports() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-A7-01");
        session.setUserId(13800138000L);
        session.setDeviceId("CAB-001");
        session.setState(SessionState.RECOGNIZING);
        when(repository.findById("S-A7-01")).thenReturn(Optional.of(session));
        RecognitionOutcome recognition = new RecognitionOutcome("T-1", List.of(), 0.9f, false, "mock", List.of());
        when(settlementService.processRecognitionResult(session, recognition))
                .thenThrow(new IllegalStateException("boom"));

        service.completeAsyncRecognition("S-A7-01", recognition);

        assertEquals(SessionState.FAILED, session.getState());
        assertEquals(ApiMessages.INTERNAL_ERROR, session.getFailReason());
        verify(cabinetMetrics).recordSettlementFailure();
        verify(opsExceptionService).report("SETTLEMENT_FAILED", "HIGH",
                new OpsExceptionService.ExceptionReport.ExceptionRefs("CAB-001", "S-A7-01", null, 13800138000L),
                "订单结算失败", "boom");
    }

    @Test
    void asyncRecognition_success_recordsSuccessMetric() {
        ShoppingSession session = session("S-A7-02");
        when(repository.findById("S-A7-02")).thenReturn(Optional.of(session));
        RecognitionOutcome recognition = new RecognitionOutcome("T-2", List.of(), 0.9f, false, "mock", List.of());
        when(settlementService.processRecognitionResult(session, recognition))
                .thenReturn(OrderReadModelFixtures.sample("O-A7-02", "S-A7-02"));

        service.completeAsyncRecognition("S-A7-02", recognition);

        assertEquals(SessionState.COMPLETED, session.getState());
        verify(cabinetMetrics).recordSettlementSuccess();
    }

    @Test
    void asyncRecognition_disputeRequired_recordsFailureMetric() {
        ShoppingSession session = session("S-A7-03");
        when(repository.findById("S-A7-03")).thenReturn(Optional.of(session));
        RecognitionOutcome recognition = new RecognitionOutcome("T-3", List.of(), 0.5f, false, "mock", List.of());
        when(settlementService.processRecognitionResult(session, recognition))
                .thenThrow(new DisputeRequiredException("需人工审核"));

        service.completeAsyncRecognition("S-A7-03", recognition);

        assertEquals(SessionState.DISPUTED, session.getState());
        verify(cabinetMetrics).recordSettlementFailure();
    }

    @Test
    void devUpload_runtimeException_transitionsFailedAndReports() {
        ShoppingSession session = session("S-A7-04");
        when(repository.findById("S-A7-04")).thenReturn(Optional.of(session));
        RecognitionOutcome recognition = new RecognitionOutcome("T-4", List.of(), 0.9f, false, "mock", List.of());
        when(settlementService.processRecognitionResult(session, recognition, false))
                .thenThrow(new IllegalStateException("dev boom"));

        service.completeDevUploadRecognition("S-A7-04", recognition);

        assertEquals(SessionState.FAILED, session.getState());
        assertEquals(ApiMessages.INTERNAL_ERROR, session.getFailReason());
        verify(cabinetMetrics).recordSettlementFailure();
        verify(opsExceptionService).report("SETTLEMENT_FAILED", "HIGH",
                new OpsExceptionService.ExceptionReport.ExceptionRefs("CAB-001", "S-A7-04", null, 13800138000L),
                "订单结算失败", "dev boom");
    }

    @Test
    void asyncRecognition_runtimeException_alertReportFailureStillTransitionsFailed() {
        ShoppingSession session = session("S-A7-05");
        when(repository.findById("S-A7-05")).thenReturn(Optional.of(session));
        RecognitionOutcome recognition = new RecognitionOutcome("T-5", List.of(), 0.9f, false, "mock", List.of());
        when(settlementService.processRecognitionResult(session, recognition))
                .thenThrow(new IllegalStateException("boom"));
        doThrow(new IllegalStateException("alert down")).when(opsExceptionService).report(
                eq("SETTLEMENT_FAILED"), eq("HIGH"), any(), anyString(), anyString());

        service.completeAsyncRecognition("S-A7-05", recognition);

        assertEquals(SessionState.FAILED, session.getState());
        assertEquals(ApiMessages.INTERNAL_ERROR, session.getFailReason());
        verify(cabinetMetrics).recordSettlementFailure();
    }

    @Test
    void asyncRecognition_pendingOrder_alertReportFailure_keepsCompleted() {
        ShoppingSession session = session("S-A7-06");
        when(repository.findById("S-A7-06")).thenReturn(Optional.of(session));
        RecognitionOutcome recognition = new RecognitionOutcome("T-6", List.of(), 0.9f, false, "mock", List.of());
        when(settlementService.processRecognitionResult(session, recognition))
                .thenReturn(OrderReadModelFixtures.sample("O-A7-06", "S-A7-06", 500, "PENDING"));
        doThrow(new IllegalStateException("alert down")).when(opsExceptionService).report(
                eq("BALANCE_INSUFFICIENT"), eq("HIGH"), any(), anyString(), anyString());

        service.completeAsyncRecognition("S-A7-06", recognition);

        assertEquals(SessionState.COMPLETED, session.getState());
        assertNull(session.getFailReason());
        verify(cabinetMetrics).recordSettlementSuccess();
        verify(cabinetMetrics, never()).recordSettlementFailure();
    }

    @Test
    void syncSettlement_runtimeException_alertReportFailureStillTransitionsFailed() {
        ShoppingSession session = session("S-A7-07");
        when(repository.findById("S-A7-07")).thenReturn(Optional.of(session));
        when(settlementService.settle(session)).thenThrow(new IllegalStateException("sync boom"));
        doThrow(new IllegalStateException("alert down")).when(opsExceptionService).report(
                eq("SETTLEMENT_FAILED"), eq("HIGH"), any(), anyString(), anyString());

        service.settleAfterClose("S-A7-07");

        assertEquals(SessionState.FAILED, session.getState());
        assertEquals(ApiMessages.INTERNAL_ERROR, session.getFailReason());
        verify(cabinetMetrics).recordSettlementFailure();
    }

    private static ShoppingSession session(String id) {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId(id);
        session.setUserId(13800138000L);
        session.setDeviceId("CAB-001");
        session.setState(SessionState.RECOGNIZING);
        return session;
    }
}

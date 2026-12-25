package com.aicabinet.trade.service;

import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.common.dto.VisionResultIngestResponseDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.common.enums.VisionIngestOutcome;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.mockito.stubbing.Answer;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 端侧识别结果直报入站。
 *
 * <p>两条最重要的判据：
 * <ol>
 *   <li>采纳路径必须与 Kafka 通道复用同一个结算方法（断言调用 {@code completeAsyncRecognition}）；
 *       非识别态一律<b>不得</b>再结算一次（断言 {@code never()}）—— 这是重复上报不重复扣款的护栏。</li>
 *   <li>{@code modelVersion} 留空必须被拒（400）—— 留空会绕过结算管线「非生产精度不得静默扣款」的判定。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VisionResultIngestServiceTest {

    @Mock private ShoppingSessionMapper repository;
    @Mock private SessionService sessionService;
    @Mock private CabinetMetrics metrics;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DisputeService disputeService;
    @Mock private com.aicabinet.trade.mapper.RecognitionResultMapper recognitionResultMapper;

    /** 单测内自洽即可（mock 仓库无 DB）；禁止写死历史柜号（lessons #212/#224）。 */
    private static final String DEVICE_ID = "DEV-UT-0001";

    private VisionResultIngestService service;

    @BeforeEach
    void setUp() {
        service = new VisionResultIngestService(repository, sessionService, metrics,
                opsExceptionService, disputeService, recognitionResultMapper,
                new com.fasterxml.jackson.databind.ObjectMapper());
        org.mockito.Mockito.lenient().when(recognitionResultMapper.findBySessionId(any()))
                .thenReturn(Optional.empty());
    }

    // ---------- 采纳路径 ----------

    @Test
    void ingest_recognizing_reusesSharedSettlementAndReportsProcessed() {
        stubFindById("S-OK", SessionState.RECOGNIZING, SessionState.COMPLETED);

        VisionResultIngestResponseDto response = service.ingest(result("S-OK"));

        assertTrue(response.accepted());
        assertEquals(VisionIngestOutcome.PROCESSED, response.outcome());
        assertEquals("COMPLETED", response.sessionState());
        assertEquals("S-OK", response.sessionId());
        verify(sessionService, times(1)).completeAsyncRecognition(eq("S-OK"), any());
    }

    @Test
    void ingest_recognizingButDisputed_reportsProcessedWithDisputedState() {
        stubFindById("S-DSP", SessionState.RECOGNIZING, SessionState.DISPUTED);

        VisionResultIngestResponseDto response = service.ingest(result("S-DSP"));

        assertTrue(response.accepted());
        assertEquals(VisionIngestOutcome.PROCESSED, response.outcome());
        assertEquals("DISPUTED", response.sessionState());
    }

    @Test
    void ingest_mapsRequestIntoRecognitionResult() {
        stubFindById("S-MAP", SessionState.RECOGNIZING, SessionState.COMPLETED);

        service.ingest(new VisionRecognitionResultDto(
                "S-MAP", DEVICE_ID, null, "trace-1",
                List.of(new VisionRecognitionResultDto.Item("SKU-A", 2, 0.93)),
                0.93, false, "QUECTEL-EDGE-1.2", List.of("cola"), "QUECTEL", Instant.now()));

        RecognitionOutcome sent = capturedResult();
        assertEquals("T-S-MAP", sent.taskId(), "taskId 缺省时应与异步链路一致地补 T-<sessionId>");
        assertEquals(1, sent.items().size());
        assertEquals("SKU-A", sent.items().get(0).skuId());
        assertEquals(2, sent.items().get(0).quantity());
        assertEquals(0.93f, sent.items().get(0).confidence(), 0.001f);
        assertEquals("QUECTEL-EDGE-1.2", sent.modelVersion());
        assertEquals(List.of("cola"), sent.detectedClasses());
        assertFalse(sent.needReview());
    }

    @Test
    void ingest_explicitEmptyFlag_isPreserved() {
        stubFindById("S-EXPLICIT-EMPTY", SessionState.RECOGNIZING, SessionState.COMPLETED);
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-EXPLICIT-EMPTY", DEVICE_ID, null, null, List.of(), 0.0, false,
                "jiangyi:verified", List.of(), "JIANGYI", null, true);

        service.ingest(request);

        assertTrue(capturedResult().explicitEmpty());
    }

    @Test
    void ingest_explicitEmptyWithItems_rejected() {
        stubFindById("S-EXPLICIT-BAD", SessionState.RECOGNIZING, SessionState.COMPLETED);
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-EXPLICIT-BAD", DEVICE_ID, null, null,
                List.of(new VisionRecognitionResultDto.Item("SKU-A", 1, 0.99)),
                0.99, false, "jiangyi:verified", List.of(), "JIANGYI", null, true);

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    @Test
    void ingest_explicitEmptyWithNullItems_rejected() {
        stubFindById("S-EXPLICIT-NULL", SessionState.RECOGNIZING, SessionState.COMPLETED);
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-EXPLICIT-NULL", DEVICE_ID, null, null, null, 0.0, false,
                "jiangyi:verified", List.of(), "JIANGYI", null, true);

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    @Test
    void ingest_explicitTaskId_isPreserved() {
        stubFindById("S-TASK", SessionState.RECOGNIZING, SessionState.COMPLETED);
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-TASK", DEVICE_ID, "T-EDGE-9", null, List.of(), 0.0, true,
                "QUECTEL-EDGE-1.2", null, "QUECTEL", null);

        service.ingest(request);

        assertEquals("T-EDGE-9", capturedResult().taskId());
    }

    @Test
    void ingest_nullItemsAndClasses_mapToEmptyCollections() {
        stubFindById("S-NULL", SessionState.RECOGNIZING, SessionState.DISPUTED);
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-NULL", DEVICE_ID, "T-1", null, null, 0.0, true, "QUECTEL-EDGE-1.2", null, null, null);

        service.ingest(request);

        RecognitionOutcome sent = capturedResult();
        assertEquals(List.of(), sent.items());
        assertEquals(List.of(), sent.detectedClasses());
        assertTrue(sent.needReview(), "端侧自认需复核必须原样传给结算（不得被降级为自动扣款）");
    }

    // ---------- 幂等 / 非识别态 ----------

    @Test
    void ingest_completedSession_isNotSettledAgain() {
        ShoppingSession completed = session("S-DONE", SessionState.COMPLETED);
        when(repository.findById("S-DONE")).thenReturn(Optional.of(completed));

        VisionResultIngestResponseDto response = service.ingest(result("S-DONE"));

        assertFalse(response.accepted());
        assertEquals(VisionIngestOutcome.ALREADY_HANDLED, response.outcome());
        assertEquals("COMPLETED", response.sessionState());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    @Test
    void ingest_completedWithContradictoryItems_reportsOpsException() {
        when(repository.findById("S-CONTRA")).thenReturn(
                Optional.of(session("S-CONTRA", SessionState.COMPLETED)));
        com.aicabinet.trade.domain.RecognitionResult settled =
                new com.aicabinet.trade.domain.RecognitionResult();
        settled.setItems("[{\"skuId\":\"SKU-A\",\"quantity\":1,\"confidence\":0.95}]");
        when(recognitionResultMapper.findBySessionId("S-CONTRA"))
                .thenReturn(Optional.of(settled));
        VisionRecognitionResultDto correction = new VisionRecognitionResultDto(
                "S-CONTRA", DEVICE_ID, "T-2", null,
                List.of(new VisionRecognitionResultDto.Item("SKU-A", 3, 0.95)),
                0.95, false, "QUECTEL-EDGE-1.2", List.of(), "QUECTEL", Instant.now());

        VisionResultIngestResponseDto response = service.ingest(correction);

        assertEquals(VisionIngestOutcome.ALREADY_HANDLED, response.outcome());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
        verify(opsExceptionService).report(eq("RECOGNITION_CONTRADICTION"), eq("HIGH"),
                any(), org.mockito.ArgumentMatchers.startsWith("S-CONTRA:"), any(), any());
    }

    @Test
    void ingest_completedWithIdenticalItems_noOpsException() {
        when(repository.findById("S-SAME")).thenReturn(
                Optional.of(session("S-SAME", SessionState.COMPLETED)));
        com.aicabinet.trade.domain.RecognitionResult settled =
                new com.aicabinet.trade.domain.RecognitionResult();
        settled.setItems("[{\"skuId\":\"SKU-A\",\"quantity\":1,\"confidence\":0.95}]");
        when(recognitionResultMapper.findBySessionId("S-SAME"))
                .thenReturn(Optional.of(settled));

        VisionResultIngestResponseDto response = service.ingest(result("S-SAME"));

        assertEquals(VisionIngestOutcome.ALREADY_HANDLED, response.outcome());
        verify(opsExceptionService, never()).report(eq("RECOGNITION_CONTRADICTION"),
                any(), any(), any(), any(), any());
    }

    @Test
    void ingest_settlingAndDisputedAndFailed_areNotSettledAgain() {
        for (SessionState state : List.of(
                SessionState.SETTLING, SessionState.DISPUTED, SessionState.FAILED)) {
            String id = "S-" + state.name();
            when(repository.findById(id)).thenReturn(Optional.of(session(id, state)));

            VisionResultIngestResponseDto response = service.ingest(result(id));

            assertFalse(response.accepted());
            assertEquals(VisionIngestOutcome.ALREADY_HANDLED, response.outcome(), state.name());
        }
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    @Test
    void ingest_shoppingAndWaitingUpload_areTooEarly() {
        for (SessionState state : List.of(
                SessionState.CREATED, SessionState.OPENING,
                SessionState.SHOPPING, SessionState.WAITING_UPLOAD)) {
            String id = "S-" + state.name();
            when(repository.findById(id)).thenReturn(Optional.of(session(id, state)));

            VisionResultIngestResponseDto response = service.ingest(result(id));

            assertFalse(response.accepted());
            assertEquals(VisionIngestOutcome.TOO_EARLY, response.outcome(), state.name());
        }
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    @Test
    void ingest_cancelledSessionWithItems_rescuedIntoDisputeTicket() {
        // 2026-11-12 真机事故兜账 v2（用户拍板半自动）：开门超时误杀后设备补报「用户确实拿了商品」
        // → 自动转争议单（结案时人工确认扣款/免单），响应告知端侧已受理、勿重发
        when(repository.findById("S-CXL")).thenReturn(Optional.of(session("S-CXL", SessionState.CANCELLED)));
        when(disputeService.rescueCancelledSessionWithLateRecognition(eq("S-CXL"), any()))
                .thenReturn(disputeTicket("T-R-1", "S-CXL"));

        VisionResultIngestResponseDto response = service.ingest(result("S-CXL"));

        assertFalse(response.accepted());
        assertEquals(VisionIngestOutcome.ALREADY_HANDLED, response.outcome());
        assertEquals("DISPUTED", response.sessionState());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
        verify(opsExceptionService).report(
                eq("LATE_RECOGNITION"), eq("HIGH"), any(),
                eq("迟到识别已自动转争议单"), any());
    }

    @Test
    void ingest_cancelledSession_rescueLostRace_fallsBackToOpsException() {
        // 并发重复上报落空（会话已被先到的上报救援）⇒ 退回 v1 HIGH 异常留痕，回执仍 CANCELLED
        when(repository.findById("S-CXL")).thenReturn(Optional.of(session("S-CXL", SessionState.CANCELLED)));
        when(disputeService.rescueCancelledSessionWithLateRecognition(eq("S-CXL"), any())).thenReturn(null);

        VisionResultIngestResponseDto response = service.ingest(result("S-CXL"));

        assertFalse(response.accepted());
        assertEquals(VisionIngestOutcome.CANCELLED, response.outcome());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
        verify(opsExceptionService).report(
                eq("LATE_RECOGNITION"), eq("HIGH"), any(),
                eq("终态会话收到带商品识别上报"), any());
    }

    @Test
    void ingest_cancelledSession_rescueFailure_fallsBackToOpsException() {
        // 兜账链故障不得外抛：设备面契约不能让端侧误判「通道坏了」而重发风暴
        when(repository.findById("S-CXL")).thenReturn(Optional.of(session("S-CXL", SessionState.CANCELLED)));
        when(disputeService.rescueCancelledSessionWithLateRecognition(eq("S-CXL"), any()))
                .thenThrow(new RuntimeException("db down"));

        VisionResultIngestResponseDto response = service.ingest(result("S-CXL"));

        assertFalse(response.accepted());
        assertEquals(VisionIngestOutcome.CANCELLED, response.outcome());
        verify(opsExceptionService).report(
                eq("LATE_RECOGNITION"), eq("HIGH"), any(),
                eq("终态会话收到带商品识别上报"), any());
    }

    @Test
    void ingest_terminalSessionWithoutItems_doesNotFlagLateRecognition() {
        // 空商品（用户没拿东西）的迟到上报是纯噪声，不值得开 HIGH 异常、更不该转争议单
        ShoppingSession cancelled = session("S-CXL-EMPTY", SessionState.CANCELLED);
        when(repository.findById("S-CXL-EMPTY")).thenReturn(Optional.of(cancelled));
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-CXL-EMPTY", DEVICE_ID, "T-1", null,
                List.of(), 0.0, false, "QUECTEL-EDGE-1.2", null, "QUECTEL", null);

        VisionResultIngestResponseDto response = service.ingest(request);

        assertFalse(response.accepted());
        verify(opsExceptionService, never()).report(any(), any(), any(), any(), any());
        verify(disputeService, never()).rescueCancelledSessionWithLateRecognition(any(), any());
    }

    @Test
    void ingest_secondDeliveryAfterProcessing_isIdempotent() {
        // 第一次：RECOGNIZING → 结算；第二次：已 COMPLETED → 拒绝重算
        stubFindById("S-IDEM", SessionState.RECOGNIZING, SessionState.COMPLETED);
        assertEquals(VisionIngestOutcome.PROCESSED, service.ingest(result("S-IDEM")).outcome());

        when(repository.findById("S-IDEM")).thenReturn(Optional.of(session("S-IDEM", SessionState.COMPLETED)));
        VisionResultIngestResponseDto second = service.ingest(result("S-IDEM"));

        assertEquals(VisionIngestOutcome.ALREADY_HANDLED, second.outcome());
        verify(sessionService, times(1)).completeAsyncRecognition(eq("S-IDEM"), any());
    }

    // ---------- 入口 fail-closed 校验 ----------

    @Test
    void ingest_blankModelVersion_rejected() {
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-1", DEVICE_ID, "T-1", null, List.of(), 0.9, false, "  ", List.of(), "QUECTEL", null);

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
        assertTrue(thrown.getReason().contains("modelVersion"));
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    @Test
    void ingest_nullModelVersion_rejected() {
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-1", DEVICE_ID, "T-1", null, List.of(), 0.9, false, null, List.of(), "QUECTEL", null);

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
        verify(repository, never()).findById(any());
    }

    @Test
    void ingest_blankSessionId_rejected() {
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                " ", DEVICE_ID, "T-1", null, List.of(), 0.9, false, "v1", List.of(), "QUECTEL", null);

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
        verify(repository, never()).findById(any());
    }

    @Test
    void ingest_blankSkuId_rejected() {
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-1", DEVICE_ID, "T-1", null, List.of(new VisionRecognitionResultDto.Item("  ", 1, 0.9)),
                0.9, false, "v1", List.of(), "QUECTEL", null);

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
        assertTrue(thrown.getReason().contains("skuId"));
    }

    @Test
    void ingest_nonPositiveQuantity_rejected() {
        for (int quantity : new int[]{0, -3}) {
            VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                    "S-1", DEVICE_ID, "T-1", null,
                    List.of(new VisionRecognitionResultDto.Item("SKU-A", quantity, 0.9)),
                    0.9, false, "v1", List.of(), "QUECTEL", null);

            ResponseStatusException thrown =
                    assertThrows(ResponseStatusException.class, () -> service.ingest(request));

            assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
            assertTrue(thrown.getReason().contains("quantity"));
        }
    }

    @Test
    void ingest_unknownSession_returnsNotFound() {
        when(repository.findById("S-NONE")).thenReturn(Optional.empty());

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(result("S-NONE")));

        assertEquals(HttpStatus.NOT_FOUND, thrown.getStatusCode());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    // ---------- 设备绑定（审计 P1-5）----------

    @Test
    void ingest_deviceIdMismatch_rejectedBeforeStateLeak() {
        // 会话属于本测试柜机 DEVICE_ID；他柜（或持 fleet key 的攻击者）以别的 deviceId 上报必须被拒，
        // 且不得向非归属方泄露会话状态（先于 outcome 判定抛出）
        when(repository.findById("S-OK")).thenReturn(Optional.of(session("S-OK", SessionState.RECOGNIZING)));
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-OK", "DEV-UT-OTHER", "T-1", null,
                List.of(new VisionRecognitionResultDto.Item("SKU-A", 1, 0.95)),
                0.95, false, "QUECTEL-EDGE-1.2", null, "QUECTEL", Instant.now());

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    @Test
    void ingest_blankDeviceId_rejected() {
        when(repository.findById("S-OK")).thenReturn(Optional.of(session("S-OK", SessionState.RECOGNIZING)));
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-OK", "  ", "T-1", null,
                List.of(new VisionRecognitionResultDto.Item("SKU-A", 1, 0.95)),
                0.95, false, "QUECTEL-EDGE-1.2", null, "QUECTEL", Instant.now());

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
        verify(sessionService, never()).completeAsyncRecognition(any(), any());
    }

    // ---------- 入参值域（审计 AU-038/AU-039）----------

    @Test
    void ingest_percentFormConfidence_rejected() {
        // 99.0（百分数当小数上报）在结算侧恒高于所有阈值 ⇒ 低置信转人工的闸被整体绕过；
        // 契约（VisionRecognitionResultDto javadoc）写明 0~1，越界必须入口拒，不能静默钳成 1.0
        for (double confidence : new double[]{99.0, 1.0001, -0.5, Double.NaN, Double.POSITIVE_INFINITY}) {
            VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                    "S-1", DEVICE_ID, "T-1", null,
                    List.of(new VisionRecognitionResultDto.Item("SKU-A", 1, confidence)),
                    0.9, false, "QUECTEL-EDGE-1.2", List.of(), "QUECTEL", null);

            ResponseStatusException thrown =
                    assertThrows(ResponseStatusException.class, () -> service.ingest(request));

            assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
            assertTrue(thrown.getReason().contains("confidence"));
        }
    }

    @Test
    void ingest_overallConfidenceOutOfRange_rejected() {
        VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                "S-1", DEVICE_ID, "T-1", null,
                List.of(new VisionRecognitionResultDto.Item("SKU-A", 1, 0.9)),
                100.0, false, "QUECTEL-EDGE-1.2", List.of(), "QUECTEL", null);

        ResponseStatusException thrown =
                assertThrows(ResponseStatusException.class, () -> service.ingest(request));

        assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
    }

    @Test
    void ingest_boundaryConfidenceValues_accepted() {
        // 值域判定不能误伤 0.0/1.0 两个合法端点（0.0 会转人工，1.0 是满置信）
        for (double confidence : new double[]{0.0, 1.0}) {
            stubFindById("S-OK", SessionState.RECOGNIZING, SessionState.COMPLETED);
            VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                    "S-OK", DEVICE_ID, "T-1", null,
                    List.of(new VisionRecognitionResultDto.Item("SKU-A", 1, confidence)),
                    confidence, false, "QUECTEL-EDGE-1.2", List.of(), "QUECTEL", null);

            assertTrue(service.ingest(request).accepted(), "confidence=" + confidence + " 应被受理");
        }
    }

    @Test
    void ingest_quantityAboveEntryCap_rejected() {
        for (int quantity : new int[]{1001, Integer.MAX_VALUE}) {
            VisionRecognitionResultDto request = new VisionRecognitionResultDto(
                    "S-1", DEVICE_ID, "T-1", null,
                    List.of(new VisionRecognitionResultDto.Item("SKU-A", quantity, 0.9)),
                    0.9, false, "QUECTEL-EDGE-1.2", List.of(), "QUECTEL", null);

            ResponseStatusException thrown =
                    assertThrows(ResponseStatusException.class, () -> service.ingest(request));

            assertEquals(HttpStatus.BAD_REQUEST, thrown.getStatusCode());
            assertTrue(thrown.getReason().contains("quantity"));
        }
    }

    // ---------- 辅助 ----------

    private RecognitionOutcome capturedResult() {
        ArgumentCaptor<RecognitionOutcome> captor =
                ArgumentCaptor.forClass(RecognitionOutcome.class);
        verify(sessionService).completeAsyncRecognition(any(), captor.capture());
        return captor.getValue();
    }

    /** 首次 findById 返回 before，之后返回 after（入站会读两次：采纳前状态、结算后终态）。 */
    private void stubFindById(String sessionId, SessionState before, SessionState after) {
        AtomicInteger calls = new AtomicInteger();
        Answer<Optional<ShoppingSession>> answer = invocation ->
                Optional.of(session(sessionId, calls.getAndIncrement() == 0 ? before : after));
        when(repository.findById(sessionId)).thenAnswer(answer);
    }

    private static VisionRecognitionResultDto result(String sessionId) {
        return new VisionRecognitionResultDto(
                sessionId, DEVICE_ID, "T-1", "trace-1",
                List.of(new VisionRecognitionResultDto.Item("SKU-A", 1, 0.95)),
                0.95, false, "QUECTEL-EDGE-1.2", List.of("cola"), "QUECTEL", Instant.now());
    }

    /** 26 参兼容构造（其余展示字段与入站判定无关，留空）。 */
    private static com.aicabinet.common.dto.DisputeTicketDto disputeTicket(String ticketId, String sessionId) {
        return new com.aicabinet.common.dto.DisputeTicketDto(
                ticketId, sessionId, DEVICE_ID, "迟到识别兜账", "OPEN",
                null, null, null, null, null, null, null, null, null,
                null, false, null, null, null, null, null, null, null, null, null, null);
    }

    private static ShoppingSession session(String id, SessionState state) {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId(id);
        session.setUserId(7L);
        session.setDeviceId(DEVICE_ID);
        session.setState(state);
        return session;
    }
}

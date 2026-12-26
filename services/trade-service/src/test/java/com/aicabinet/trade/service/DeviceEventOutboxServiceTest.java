package com.aicabinet.trade.service;

import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.common.dto.VisionResultIngestResponseDto;
import com.aicabinet.common.enums.VisionIngestOutcome;
import com.aicabinet.trade.domain.DeviceEventOutbox;
import com.aicabinet.trade.mapper.DeviceEventOutboxMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 设备事件 outbox 单测（V596）：落库幂等、投递成功标记、失败指数退避、超限死信告警、
 * 不可重试直死。Mapper 被 mock，ON CONFLICT 本身由唯一索引保证（集成层另验）。
 */
class DeviceEventOutboxServiceTest {

    private static final int MAX_RETRY = 3;

    private DeviceEventOutboxMapper mapper;
    private VisionResultIngestService visionIngest;
    private SessionService sessionService;
    private SessionOpenService sessionOpenService;
    private OpsExceptionService opsExceptionService;
    private OpsAlertDispatcher opsAlertDispatcher;
    private JiangyiRecognitionReportService recognitionReportService;
    private ObjectMapper objectMapper;
    private DeviceEventOutboxService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(DeviceEventOutboxMapper.class);
        visionIngest = Mockito.mock(VisionResultIngestService.class);
        sessionService = Mockito.mock(SessionService.class);
        sessionOpenService = Mockito.mock(SessionOpenService.class);
        opsExceptionService = Mockito.mock(OpsExceptionService.class);
        opsAlertDispatcher = Mockito.mock(OpsAlertDispatcher.class);
        recognitionReportService = Mockito.mock(JiangyiRecognitionReportService.class);
        objectMapper = new ObjectMapper().findAndRegisterModules();
        service = new DeviceEventOutboxService(mapper, visionIngest, sessionService,
                sessionOpenService, opsExceptionService, opsAlertDispatcher,
                recognitionReportService, objectMapper,
                MAX_RETRY, 15L, 900L);
        when(mapper.findUnalertedDead()).thenReturn(List.of());
    }

    @Test
    void enqueueIsIdempotentOnBizKey() {
        when(mapper.insertIgnore(any())).thenReturn(1, 0);
        assertTrue(service.enqueue(DeviceEventOutbox.TYPE_OPEN_FAILED,
                "OPEN_FAILED:S1:false", "S1", "D1", "{}"));
        // 同 bizKey 重复入队：ON CONFLICT DO NOTHING 影响 0 行，静默吸收不抛错
        assertFalse(service.enqueue(DeviceEventOutbox.TYPE_OPEN_FAILED,
                "OPEN_FAILED:S1:false", "S1", "D1", "{}"));
    }

    @Test
    void enqueueRejectsUnknownTypeAndOversizePayload() {
        assertThrows(IllegalArgumentException.class, () -> service.enqueue(
                "WHATEVER", "K1", "S1", "D1", "{}"));
        assertThrows(IllegalArgumentException.class, () -> service.enqueue(
                DeviceEventOutbox.TYPE_RECOGNITION, "K1", "S1", "D1",
                "x".repeat(DeviceEventOutboxService.MAX_PAYLOAD_CHARS + 1)));
        verify(mapper, never()).insertIgnore(any());
    }

    @Test
    void recognitionDeliveredMarksSent() throws Exception {
        DeviceEventOutbox row = recognitionRow(0);
        when(mapper.claimDue(eq(1), anyLong())).thenReturn(List.of(row), List.of());
        when(visionIngest.ingest(any())).thenReturn(new VisionResultIngestResponseDto(
                true, VisionIngestOutcome.PROCESSED, null, "S1", null, "COMPLETED"));
        when(mapper.markSent(eq(1L), eq(DeviceEventOutbox.STATUS_PENDING), eq(0))).thenReturn(1);

        assertEquals(1, service.dispatchDue());
        verify(sessionService).handleDoorEvent(any());
        verify(mapper).markSent(1L, DeviceEventOutbox.STATUS_PENDING, 0);
        verify(mapper, never()).markFailedCas(anyLong(), anyString(), anyInt(), any(), anyString(), anyInt());
    }

    @Test
    void tooEarlyBacksOffExponentially() throws Exception {
        DeviceEventOutbox row = recognitionRow(1);
        row.setStatus(DeviceEventOutbox.STATUS_FAILED);
        when(mapper.claimDue(eq(1), anyLong())).thenReturn(List.of(row), List.of());
        when(visionIngest.ingest(any())).thenReturn(new VisionResultIngestResponseDto(
                false, VisionIngestOutcome.TOO_EARLY, null, "S1", null, "SHOPPING"));
        when(mapper.markDeadIfRetryExhaustedCas(eq(1L), eq(DeviceEventOutbox.STATUS_FAILED), eq(1), anyString(), eq(MAX_RETRY))).thenReturn(0);

        Instant before = Instant.now();
        assertEquals(0, service.dispatchDue());

        ArgumentCaptor<Instant> next = ArgumentCaptor.forClass(Instant.class);
        verify(mapper).markFailedCas(eq(1L), eq(DeviceEventOutbox.STATUS_FAILED), eq(1), next.capture(), anyString(), eq(MAX_RETRY));
        // attempt=1 ⇒ base 15s * 2^1 = 30s（容忍执行耗时）
        long delaySeconds = next.getValue().getEpochSecond() - before.getEpochSecond();
        assertTrue(delaySeconds >= 29 && delaySeconds <= 32, "delay=" + delaySeconds);
        verify(mapper, never()).markSent(anyLong(), anyString(), anyInt());
    }

    @Test
    void retryExhaustedBecomesDeadAndAlerts() throws Exception {
        DeviceEventOutbox row = recognitionRow(MAX_RETRY - 1);
        row.setStatus(DeviceEventOutbox.STATUS_FAILED);
        when(mapper.claimDue(eq(1), anyLong())).thenReturn(List.of(row), List.of());
        when(visionIngest.ingest(any())).thenThrow(new IllegalStateException("trade busy"));
        when(mapper.markDeadIfRetryExhaustedCas(eq(1L), eq(DeviceEventOutbox.STATUS_FAILED), eq(MAX_RETRY - 1), anyString(), eq(MAX_RETRY))).thenReturn(1);
        DeviceEventOutbox dead = recognitionRow(MAX_RETRY);
        dead.setStatus(DeviceEventOutbox.STATUS_DEAD);
        dead.setLastError("IllegalStateException: trade busy");
        when(mapper.findUnalertedDead()).thenReturn(List.of(dead));

        assertEquals(0, service.dispatchDue());

        verify(mapper, never()).markFailedCas(anyLong(), anyString(), anyInt(), any(), anyString(), anyInt());
        verify(opsExceptionService).report(eq("DEVICE_EVENT_OUTBOX_DEAD"), eq("HIGH"),
                any(), eq("device-event-outbox:1"), anyString(), anyString());
        verify(opsAlertDispatcher).trySend(eq("DEVICE_EVENT_OUTBOX_DEAD"),
                anyString(), anyString(), any());
        verify(mapper).markDeadAlerted(1L);
    }

    @Test
    void unparsablePayloadGoesStraightToDead() throws Exception {
        DeviceEventOutbox row = recognitionRow(0);
        row.setPayloadJson("not-json");
        when(mapper.claimDue(eq(1), anyLong())).thenReturn(List.of(row), List.of());

        assertEquals(0, service.dispatchDue());
        verify(mapper).markDeadCas(eq(1L), eq(DeviceEventOutbox.STATUS_PENDING), eq(0), anyString());
        verify(visionIngest, never()).ingest(any());
    }

    @Test
    void openFailedDeliveredViaSessionOpenService() {
        DeviceEventOutbox row = new DeviceEventOutbox();
        row.setId(2L);
        row.setEventType(DeviceEventOutbox.TYPE_OPEN_FAILED);
        row.setBizKey("OPEN_FAILED:S2:true");
        row.setSessionId("S2");
        row.setDeviceId("D1");
        row.setStatus(DeviceEventOutbox.STATUS_PENDING);
        row.setPayloadJson("{\"sessionId\":\"S2\",\"reason\":\"拉门失败\","
                + "\"deviceId\":\"D1\",\"pullFailed\":true}");
        when(mapper.claimDue(eq(1), anyLong())).thenReturn(List.of(row), List.of());
        when(mapper.markSent(eq(2L), eq(DeviceEventOutbox.STATUS_PENDING), eq(0))).thenReturn(1);

        assertEquals(1, service.dispatchDue());
        verify(sessionOpenService).markPullFailed("S2", "拉门失败", "D1");
        verify(mapper).markSent(2L, DeviceEventOutbox.STATUS_PENDING, 0);
    }

    @Test
    void recognitionRawDeliveredArchivesRawReport() {
        DeviceEventOutbox row = new DeviceEventOutbox();
        row.setId(3L);
        row.setEventType(DeviceEventOutbox.TYPE_RECOGNITION_RAW);
        row.setBizKey("RECOGNITION_RAW:S3:abc");
        row.setSessionId("S3");
        row.setDeviceId("D1");
        row.setStatus(DeviceEventOutbox.STATUS_PENDING);
        row.setCreatedAt(Instant.now());
        row.setPayloadJson("{\"orderNo\":\"S3\",\"transactionId\":\"TX1\",\"payType\":\"1\","
                + "\"forms\":[{\"classId\":1,\"quantity\":2,\"price\":350}]}");
        when(mapper.claimDue(eq(1), anyLong())).thenReturn(List.of(row), List.of());
        when(mapper.markSent(eq(3L), eq(DeviceEventOutbox.STATUS_PENDING), eq(0))).thenReturn(1);

        assertEquals(1, service.dispatchDue());
        ArgumentCaptor<com.aicabinet.trade.domain.JiangyiRecognitionReport> cap =
                ArgumentCaptor.forClass(com.aicabinet.trade.domain.JiangyiRecognitionReport.class);
        verify(recognitionReportService).archive(cap.capture());
        assertEquals("RAW_INBOX", cap.getValue().getOutcome());
        assertEquals("S3", cap.getValue().getOrderNo());
        assertEquals(1, cap.getValue().getFormCount());
        assertEquals(700L, cap.getValue().getVendorAmountCents());
        verify(visionIngest, never()).ingest(any());
    }

    @Test
    void enqueueAcceptsRecognitionRaw() {
        when(mapper.insertIgnore(any())).thenReturn(1);
        assertTrue(service.enqueue(DeviceEventOutbox.TYPE_RECOGNITION_RAW,
                "RECOGNITION_RAW:S3:abc", "S3", "D1", "{\"orderNo\":\"S3\"}"));
    }

    private DeviceEventOutbox recognitionRow(int retryCount) throws Exception {
        VisionRecognitionResultDto result = new VisionRecognitionResultDto(
                "S1", "D1", null, null,
                List.of(new VisionRecognitionResultDto.Item("SKU-1", 2, 1.0)),
                1.0, false, "jiangyi-v1", null, "JIANGYI", Instant.now(), false);
        DeviceEventOutbox row = new DeviceEventOutbox();
        row.setId(1L);
        row.setEventType(DeviceEventOutbox.TYPE_RECOGNITION);
        row.setBizKey("RECOGNITION:S1:abc");
        row.setSessionId("S1");
        row.setDeviceId("D1");
        row.setStatus(DeviceEventOutbox.STATUS_PENDING);
        row.setRetryCount(retryCount);
        row.setPayloadJson(objectMapper.writeValueAsString(result));
        return row;
    }
}

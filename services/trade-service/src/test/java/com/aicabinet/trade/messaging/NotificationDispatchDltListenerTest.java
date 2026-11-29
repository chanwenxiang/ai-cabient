package com.aicabinet.trade.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.domain.NotificationDispatchOutbox;
import com.aicabinet.trade.mapper.NotificationDispatchOutboxMapper;
import com.aicabinet.trade.service.OpsAlertDispatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.KafkaHeaders;

/**
 * WA-003：DLT 收口——回置 outbox 行 / 缺行仅告警 / 坏 payload fail-open / 处理异常 fail-open。
 * 语义铁律：DLT 消费者自身绝不抛出（否则会被再投 {@code <topic>.DLT.DLT} 无人认领）。
 */
@ExtendWith(MockitoExtension.class)
class NotificationDispatchDltListenerTest {

    private static final String DLT_TOPIC = "aicabinet.notify.dispatch.request.DLT";

    @Mock private NotificationDispatchOutboxMapper outboxRepository;
    @Mock private OpsAlertDispatcher opsAlertDispatcher;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private NotificationDispatchDltListener listener;

    @BeforeEach
    void setUp() {
        listener = new NotificationDispatchDltListener(outboxRepository, objectMapper, opsAlertDispatcher);
    }

    /** DLT 消息 → 找回 SENT 行 → 回置 FAILED（retryCount 保留、错误前缀可辨）+ 恰好一次告警。 */
    @Test
    void sentRow_requeuedToFailedWithDelayAndAlert() throws Exception {
        NotificationDispatchMessage message = message();
        NotificationDispatchOutbox row = row("SENT");
        row.setId(42L);
        when(outboxRepository.findByKey(anyString())).thenReturn(row);
        when(outboxRepository.requeueFromDlt(eq(42L), any(Instant.class), anyString())).thenReturn(1);

        listener.handleDlt(record(objectMapper.writeValueAsString(message)));

        ArgumentCaptor<Instant> nextRetryAt = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<String> error = ArgumentCaptor.forClass(String.class);
        verify(outboxRepository).requeueFromDlt(eq(42L), nextRetryAt.capture(), error.capture());
        // 回置为 5 分钟后重试，错误带 DLT requeue 前缀 + 异常摘要
        assertThat(nextRetryAt.getValue()).isAfter(Instant.now().plusSeconds(240));
        assertThat(error.getValue()).startsWith("DLT requeue: ").contains("wechat api timed out");
        // retryCount 不递增：markFailed 才是递增路径，本收口不走它
        verify(outboxRepository, never()).markFailed(any(), any(Instant.class), anyString());
        verify(outboxRepository, never()).markSent(any());
        verify(opsAlertDispatcher, times(1)).sendAfterCommit(
                eq("NOTIFICATION_DISPATCH_DLT"), anyString(), anyString());
    }

    /** 行缺失 → 仅告警，不触碰任何写路径。 */
    @Test
    void missingRow_alertsOnlyWithoutWrite() throws Exception {
        when(outboxRepository.findByKey(anyString())).thenReturn(null);

        listener.handleDlt(record(objectMapper.writeValueAsString(message())));

        verify(outboxRepository, never()).requeueFromDlt(any(), any(Instant.class), anyString());
        verify(opsAlertDispatcher, times(1)).sendAfterCommit(
                eq("NOTIFICATION_DISPATCH_DLT"), anyString(), anyString());
    }

    /** 行状态非 SENT（PENDING/FAILED 由 outbox 自有重试接管）→ 不回置、仅告警。 */
    @Test
    void nonSentRow_notRequeuedAlertsOnly() throws Exception {
        when(outboxRepository.findByKey(anyString())).thenReturn(row("FAILED"));

        listener.handleDlt(record(objectMapper.writeValueAsString(message())));

        verify(outboxRepository, never()).requeueFromDlt(any(), any(Instant.class), anyString());
        verify(opsAlertDispatcher, times(1)).sendAfterCommit(
                eq("NOTIFICATION_DISPATCH_DLT"), anyString(), anyString());
    }

    /** payload 坏（非 JSON）→ fail-open：不查行、不回置、只告警一次，且绝不抛出。 */
    @Test
    void brokenPayload_failOpenAlertsOnly() {
        assertThatCode(() -> listener.handleDlt(record("not-a-json{")))
                .doesNotThrowAnyException();

        verifyNoInteractions(outboxRepository);
        verify(opsAlertDispatcher, times(1)).sendAfterCommit(
                eq("NOTIFICATION_DISPATCH_DLT"), anyString(), anyString());
    }

    /** 查行抛异常（基础设施故障）→ fail-open：吞掉异常、告警一次，绝不外抛进死信循环。 */
    @Test
    void repositoryFailure_failOpen() throws Exception {
        when(outboxRepository.findByKey(anyString())).thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> listener.handleDlt(record(objectMapper.writeValueAsString(message()))))
                .doesNotThrowAnyException();

        verify(opsAlertDispatcher, times(1)).sendAfterCommit(
                eq("NOTIFICATION_DISPATCH_DLT"), anyString(), anyString());
    }

    /** headers 缺异常信息（异常 getMessage() 为 null 等）→ 摘要退化为 fqcn/unknown，仍回置。 */
    @Test
    void missingExceptionHeader_stillRequeuesWithUnknownSummary() throws Exception {
        NotificationDispatchOutbox row = row("SENT");
        row.setId(7L);
        when(outboxRepository.findByKey(anyString())).thenReturn(row);
        when(outboxRepository.requeueFromDlt(eq(7L), any(Instant.class), anyString())).thenReturn(1);

        ConsumerRecord<String, String> record = record(objectMapper.writeValueAsString(message()));
        record.headers().remove(KafkaHeaders.DLT_EXCEPTION_MESSAGE);

        listener.handleDlt(record);

        ArgumentCaptor<String> error = ArgumentCaptor.forClass(String.class);
        verify(outboxRepository).requeueFromDlt(eq(7L), any(Instant.class), error.capture());
        // message header 缺失时摘要退回异常 fqcn（仍可辨认），不阻塞回置
        assertThat(error.getValue()).startsWith("DLT requeue: ").contains("SocketTimeoutException");
    }

    private static NotificationDispatchMessage message() {
        return new NotificationDispatchMessage("order_paid", 100L, "订单支付成功",
                "订单 O-9 已支付", "ORDER", "O-9",
                java.util.Map.of("orderId", "O-9", "amount", "12.00"), "client-9", "CONSUMER", null);
    }

    private static NotificationDispatchOutbox row(String status) {
        NotificationDispatchOutbox row = new NotificationDispatchOutbox();
        row.setId(1L);
        row.setIdempotencyKey("key-1");
        row.setPayloadJson("{}");
        row.setStatus(status);
        row.setRetryCount(1);
        row.setNextRetryAt(Instant.now());
        row.setCreatedAt(Instant.now());
        row.setUpdatedAt(Instant.now());
        return row;
    }

    /** 构造一条带异常 message header 的 DLT 记录（对齐 DeadLetterPublishingRecoverer 写入的 header 名）。 */
    private static ConsumerRecord<String, String> record(String payload) {
        ConsumerRecord<String, String> record =
                new ConsumerRecord<>(DLT_TOPIC, 0, 0L, "100", payload);
        record.headers().add(new RecordHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE,
                "java.net.SocketTimeoutException: wechat api timed out".getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(KafkaHeaders.DLT_EXCEPTION_FQCN,
                "java.net.SocketTimeoutException".getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC,
                "aicabinet.notify.dispatch.request".getBytes(StandardCharsets.UTF_8)));
        return record;
    }
}

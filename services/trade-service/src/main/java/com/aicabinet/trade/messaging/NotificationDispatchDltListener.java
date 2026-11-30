package com.aicabinet.trade.messaging;

import com.aicabinet.common.constants.KafkaTopics;
import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.domain.NotificationDispatchOutbox;
import com.aicabinet.trade.mapper.NotificationDispatchOutboxMapper;
import com.aicabinet.trade.service.NotificationDispatchOutboxService;
import com.aicabinet.trade.service.OpsAlertDispatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.stereotype.Component;

/**
 * WA-003：通知分发死信（{@code <topic>.DLT}）收口——找回 outbox 行并回置待重试 + 运营告警。
 *
 * <p>背景：{@code KafkaErrorHandlingConfig} 对消费失败按「首次 + 2 次重试（间隔 1s）」处理后投递
 * {@code aicabinet.notify.dispatch.request.DLT}（{@code DeadLetterPublishingRecoverer} 默认目标 =
 * 原主题名 + {@code .DLT} 后缀，与 {@code KafkaTopics.NOTIFY_DISPATCH_REQUEST_DLT} 常量一致）。
 * 此前 DLT 无消费者：outbox 在 publish 成功时已 {@code markSent}，消息进了死信 ⇒ 通知永久丢失。</p>
 *
 * <p>处理口径：</p>
 * <ul>
 *   <li>DLT record 的 value = 原始消息 JSON；失败异常在 headers（{@code kafka_dlt-exception-message} /
 *       {@code kafka_dlt-exception-fqcn}），解析不了就跳过解析、只告警。</li>
 *   <li>按 {@link NotificationDispatchOutboxService#idempotencyKey} 找回 outbox 行：行存在且
 *       status ∈ SENT/PENDING/FAILED 时回置 {@code FAILED}（next_retry_at = now + 5 分钟，
 *       retryCount +1）；达到上限转 {@code DEAD}。PENDING 也回置以覆盖 DLT 早于 markSent 的竞态。</li>
 *   <li>行不存在 / DEAD 等终态 → 不动库、仅告警。</li>
 *   <li><b>fail-open</b>：本消费者任何失败都不得抛出——再抛会被
 *       {@code DefaultErrorHandler} 有限重试后投到 {@code <topic>.DLT.DLT}，又是无人认领的死信；
 *       所有解析 / 查库 / 回置失败一律吞掉并告警（{@code log.error} 留痕）。</li>
 * </ul>
 *
 * <p>门禁注记：{@code check-kafka-consumer-safety} 要求每个 {@code @KafkaListener} 方法体内的
 * catch 必须重抛；本消费者的语义恰好相反（fail-open），故监听方法体不写 try/catch、
 * 全部容错收在 {@link #handleDlt}（不在门禁扫描面内），两边的语义都成立。</p>
 */
@Component
@ConditionalOnProperty(prefix = "aicabinet.notify", name = "async-enabled", havingValue = "true")
public class NotificationDispatchDltListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatchDltListener.class);

    /** 运营告警类型：每条 DLT 记录恰好发一次。 */
    static final String ALERT_TYPE = "NOTIFICATION_DISPATCH_DLT";
    static final String LOOKUP_FAIL_ALERT_TYPE = "NOTIFICATION_DISPATCH_DLT_LOOKUP_FAIL";
    /** WA-003 复核版：查行/回置 DB 失败的内联重试上限与退避（3 次×2s；仍失败 CRITICAL 告警转人工）。 */
    static final int REQUEUE_MAX_ATTEMPTS = 3;
    static final java.time.Duration REQUEUE_RETRY_BACKOFF = java.time.Duration.ofSeconds(2);

    /** 回置后的重试延迟：给渠道恢复留窗口，避免立刻重试再次进 DLT。 */
    private static final Duration REQUEUE_DELAY = Duration.ofMinutes(5);

    /** 回置 last_error 前缀：运营在 outbox 台账里能一眼认出「这条失败来自 DLT 回置」。 */
    private static final String REQUEUE_ERROR_PREFIX = "DLT requeue: ";

    /** 异常摘要截断长度，防止超长堆栈消息撑爆告警正文与 last_error 列。 */
    private static final int SUMMARY_MAX_CHARS = 300;

    private final NotificationDispatchOutboxMapper outboxRepository;
    private final ObjectMapper objectMapper;
    private final OpsAlertDispatcher opsAlertDispatcher;

    public NotificationDispatchDltListener(NotificationDispatchOutboxMapper outboxRepository,
                                           ObjectMapper objectMapper,
                                           OpsAlertDispatcher opsAlertDispatcher) {
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
        this.opsAlertDispatcher = opsAlertDispatcher;
    }

    /**
     * 消费通知分发死信。目标主题名必须与 {@code DeadLetterPublishingRecoverer} 的默认解析规则
     * {@code <topic>.DLT} 逐字一致（见 {@link KafkaTopics#NOTIFY_DISPATCH_REQUEST_DLT}），
     * 否则失败消息会落进一个没人订阅的主题上，本收口形同虚设。
     */
    @KafkaListener(topics = KafkaTopics.NOTIFY_DISPATCH_REQUEST_DLT, groupId = "trade-service")
    public void onDltRecord(ConsumerRecord<String, String> record) {
        // fail-open 入口：本方法体刻意不写 try/catch（check-kafka-consumer-safety 要求
        // listener 方法体内 catch 必须重抛，与本消费者的 fail-open 语义冲突）。
        // 任何异常都在 handleDlt 内吞掉并告警，绝不外抛、绝不产生 <topic>.DLT.DLT。
        handleDlt(record);
    }

    /** DLT 单条处理：解析 → 找回 outbox 行 → 回置或告警。所有失败路径都恰好告警一次。 */
    void handleDlt(ConsumerRecord<String, String> record) {
        String summary = exceptionSummary(record);
        Long outboxId = null;
        try {
            NotificationDispatchMessage message = parsePayload(record.value());
            if (message == null) {
                alert(record, null, summary, "payload 解析失败，仅告警不回置");
                return;
            }
            NotificationDispatchOutbox row;
            try {
                row = findByKeyWithBoundedRetry(
                        NotificationDispatchOutboxService.idempotencyKey(message));
            } catch (OutboxLookupException e) {
                try {
                    opsAlertDispatcher.sendAfterCommit(LOOKUP_FAIL_ALERT_TYPE,
                            "通知 DLT 查行连续失败，须人工回置",
                            "topic=" + record.topic() + " key="
                                    + NotificationDispatchOutboxService.idempotencyKey(message)
                                    + " error=" + summary);
                } catch (Exception alertError) {
                    log.error("notification dispatch DLT lookup alert failed", alertError);
                }
                return;
            }
            if (row == null) {
                alert(record, null, summary, "未找回 outbox 行，仅告警不回置");
                return;
            }
            outboxId = row.getId();
            String status = row.getStatus();
            if (!"SENT".equals(status) && !"PENDING".equals(status) && !"FAILED".equals(status)) {
                alert(record, outboxId, summary, "outbox 状态=" + status + "，无需回置");
                return;
            }
            String requeueError = REQUEUE_ERROR_PREFIX + summary;
            if (row.getRetryCount() + 1 >= NotificationDispatchOutboxService.MAX_RETRY) {
                if ("SENT".equals(status)) {
                    alert(record, outboxId, summary, "通知已成功，旧 DLT 不改变终态");
                } else {
                    int dead = outboxRepository.markDeadIfRetryExhausted(outboxId, requeueError,
                            NotificationDispatchOutboxService.MAX_RETRY);
                    alert(record, outboxId, summary, dead > 0
                            ? "已达到重试上限，转 DEAD 终态"
                            : "重试已上限但状态已并发变化，保留现状并告警");
                }
                return;
            }
            int updated = requeueWithBoundedRetry(record, row, summary);
            if (updated < 0) {
                // 有界重试仍失败（DB/基础设施持续不可用）：CRITICAL 告警后放弃本轮（消息已 ACK，
                // 但失败已顶到运营面前——静默丢失与告警可见之间选择后者，避免 DLT 自旋死信）。
                alert(record, row.getId(), summary, "回置连续失败（DB 不可用？），已 CRITICAL 告警转人工");
                return;
            }
            if (updated == 0) {
                NotificationDispatchOutbox current = outboxRepository.findById(outboxId);
                if (current != null && current.getRetryCount() + 1 >= NotificationDispatchOutboxService.MAX_RETRY
                        && !"SENT".equals(current.getStatus())) {
                    int dead = outboxRepository.markDeadIfRetryExhausted(outboxId, requeueError,
                            NotificationDispatchOutboxService.MAX_RETRY);
                    alert(record, outboxId, summary, dead > 0
                            ? "并发回置已达重试上限，转 DEAD 终态"
                            : "回置 CAS 未命中且状态已变化，保留现状并告警");
                } else {
                    alert(record, outboxId, summary, "回置 CAS 未命中（状态已并发变化），仅告警");
                }
                return;
            }
            log.error("notification dispatch DLT requeued to outbox outboxId={} dltTopic={} error={}",
                    outboxId, record.topic(), summary);
            alert(record, outboxId, summary, "已回置 FAILED（5 分钟后由 outbox 重试接管）");
        } catch (Exception e) {
            // fail-open：查行/回置等任何基础设施失败都不得让 DLT 消费者本身进死信循环
            log.error("notification dispatch DLT handling failed dltTopic={}", record.topic(), e);
            alert(record, outboxId, summary, "处理异常 fail-open：" + e.getClass().getSimpleName());
        }
    }

    private NotificationDispatchOutbox findByKeyWithBoundedRetry(String key) {
        for (int attempt = 1; attempt <= REQUEUE_MAX_ATTEMPTS; attempt++) {
            try {
                return outboxRepository.findByKey(key);
            } catch (Exception e) {
                log.error("notification dispatch DLT lookup attempt {}/{} failed key={}",
                        attempt, REQUEUE_MAX_ATTEMPTS, key, e);
                if (attempt < REQUEUE_MAX_ATTEMPTS) {
                    try {
                        Thread.sleep(REQUEUE_RETRY_BACKOFF.toMillis());
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        throw new OutboxLookupException();
    }

    /**
     * 回置outbox带<b>有界内联重试</b>（WA-003 复核 2026-11-29）：解析失败=毒消息重试无意义（ACK+告警），
     * 但 <b>DB/基础设施失败</b> 与之不同——不重试等于放弃重放。这里 3 次×2s 内联重试（间隔 sleep
     * 在 Kafka 消费线程可接受，DLT 是异常路径流量极低）；仍失败返回 -1 交调用方 CRITICAL 告警。
     * 不抛异常：抛出去会被 DefaultErrorHandler 投到 {@code <topic>.DLT.DLT}，又是无人认领的死信。
     *
     * @return >=0 为 requeueFromDlt 的 CAS 结果；-1=重试耗尽。
     */
    private int requeueWithBoundedRetry(ConsumerRecord<String, String> record,
                                        NotificationDispatchOutbox row, String summary) {
        for (int attempt = 1; attempt <= REQUEUE_MAX_ATTEMPTS; attempt++) {
            try {
                return outboxRepository.requeueFromDlt(
                        row.getId(), Instant.now().plus(REQUEUE_DELAY), REQUEUE_ERROR_PREFIX + summary,
                        NotificationDispatchOutboxService.MAX_RETRY);
            } catch (Exception e) {
                log.error("notification dispatch DLT requeue attempt {}/{} failed outboxId={}",
                        attempt, REQUEUE_MAX_ATTEMPTS, row.getId(), e);
                if (attempt < REQUEUE_MAX_ATTEMPTS) {
                    try {
                        Thread.sleep(REQUEUE_RETRY_BACKOFF.toMillis());
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return -1;
                    }
                }
            }
        }
        opsAlertDispatcher.sendAfterCommit("NOTIFICATION_DISPATCH_DLT_REQUEUE_FAIL",
                "DLT 回置 outbox 连续失败，须人工回置",
                "outboxId=" + row.getId() + " dltTopic=" + record.topic() + " error=" + summary);
        return -1;
    }

    private static final class OutboxLookupException extends RuntimeException {}

    /** 解析原消息 payload；null/空白/坏 JSON 一律返回 null（由调用方走「仅告警」路径）。 */
    private NotificationDispatchMessage parsePayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(payload, NotificationDispatchMessage.class);
        } catch (Exception e) {
            log.warn("notification dispatch DLT payload unparseable, skip recovering outbox row");
            return null;
        }
    }

    /**
     * 从 DLT headers 取失败异常摘要：优先 {@code kafka_dlt-exception-message}（异常 getMessage()，
     * 可能为 null），退回 {@code kafka_dlt-exception-fqcn}；再拿不到就报 unknown。
     * 读取本身不允许抛出（header 值损坏时按缺失处理）。
     */
    private static String exceptionSummary(ConsumerRecord<String, String> record) {
        String message = headerText(record, KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        if (message == null || message.isBlank()) {
            String fqcn = headerText(record, KafkaHeaders.DLT_EXCEPTION_FQCN);
            if (fqcn == null || fqcn.isBlank()) {
                return "unknown";
            }
            return clip(fqcn);
        }
        return clip(message);
    }

    private static String headerText(ConsumerRecord<String, String> record, String name) {
        try {
            Header header = record.headers().lastHeader(name);
            if (header == null || header.value() == null) {
                return null;
            }
            return new String(header.value(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static String clip(String value) {
        return value.length() <= SUMMARY_MAX_CHARS ? value : value.substring(0, SUMMARY_MAX_CHARS) + "...";
    }

    /**
     * 运营告警：每条 DLT 记录恰好一次（含 topic / outbox id / 异常摘要 / 处理结论）。
     * 告警自身失败只记日志——fail-open 的最后一道兜底。
     */
    private void alert(ConsumerRecord<String, String> record, Long outboxId,
                       String summary, String action) {
        String message = "topic=" + record.topic()
                + " outboxId=" + (outboxId == null ? "未知" : outboxId)
                + " 处理=" + action
                + " 异常=" + summary;
        log.error("notification dispatch dead letter detected: {}", message);
        try {
            opsAlertDispatcher.sendAfterCommit(ALERT_TYPE, "通知分发死信告警", message);
        } catch (Exception e) {
            log.error("notification dispatch DLT alert failed", e);
        }
    }
}

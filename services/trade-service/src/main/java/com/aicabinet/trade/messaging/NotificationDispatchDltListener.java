package com.aicabinet.trade.messaging;

import com.aicabinet.common.constants.KafkaTopics;
import com.aicabinet.trade.service.OpsAlertDispatcher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 通知分发死信只告警、不重放：告警失败也不能把同一条死信重新投递回监听器。
 */
@Component
@ConditionalOnProperty(prefix = "aicabinet.notify", name = "async-enabled", havingValue = "true")
public class NotificationDispatchDltListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatchDltListener.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_PAYLOAD_PREVIEW_CHARS = 512;

    /** 仅保留非内容类诊断字段；title/body/smsParams 等可能含用户隐私，绝不进入日志或告警。 */
    private static final Set<String> SAFE_PAYLOAD_FIELDS = Set.of(
            "templateCode", "userId", "bizType", "bizId", "clientMsgId", "audience", "merchantId");

    private final OpsAlertDispatcher opsAlertDispatcher;

    public NotificationDispatchDltListener(OpsAlertDispatcher opsAlertDispatcher) {
        this.opsAlertDispatcher = opsAlertDispatcher;
    }

    @KafkaListener(
            topics = KafkaTopics.NOTIFY_DISPATCH_REQUEST_DLT,
            groupId = "trade-notification-dispatch-dlt")
    public void onDeadLetter(String payload) {
        String preview = payloadPreview(payload);
        int payloadLength = payload == null ? 0 : payload.length();
        log.error("notification dispatch dead letter received; ack without replay, payloadLength={}, payloadPreview={}",
                payloadLength, preview);

        try {
            opsAlertDispatcher.sendAfterCommit(
                    "NOTIFICATION_DLT",
                    "通知分发死信告警",
                    "payloadLength=" + payloadLength + ", payloadPreview=" + preview);
        } catch (Exception alertFailure) {
            // 死信已终止业务重试；告警故障只留痕，不能再次抛给 Kafka 容器触发重投。
            log.error("NOTIFICATION_DLT ops alert dispatch failed; dead letter acknowledged without replay",
                    alertFailure);
        }
    }

    static String payloadPreview(String payload) {
        if (payload == null || payload.isBlank()) {
            return "<empty>";
        }
        try {
            JsonNode root = MAPPER.readTree(payload);
            if (root == null || !root.isObject()) {
                return omittedPayload(payload);
            }
            ObjectNode safe = MAPPER.createObjectNode();
            root.fields().forEachRemaining(entry -> {
                if (SAFE_PAYLOAD_FIELDS.contains(entry.getKey()) && entry.getValue().isValueNode()) {
                    safe.set(entry.getKey(), entry.getValue());
                }
            });
            return truncate(MAPPER.writeValueAsString(safe));
        } catch (Exception parseFailure) {
            // 解析失败本身也是死信成因之一；原始文本可能含隐私，只保留长度与摘要用于关联。
            return omittedPayload(payload);
        }
    }

    private static String omittedPayload(String payload) {
        return truncate("<unparseable or non-object payload omitted; length=" + payload.length()
                + "; sha256=" + sha256Hex(payload) + ">");
    }

    private static String truncate(String value) {
        return value.length() <= MAX_PAYLOAD_PREVIEW_CHARS
                ? value
                : value.substring(0, MAX_PAYLOAD_PREVIEW_CHARS) + "…[truncated]";
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.domain.NotificationDispatchOutbox;
import com.aicabinet.trade.mapper.NotificationDispatchOutboxMapper;
import com.aicabinet.trade.messaging.NotificationDispatchProducer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class NotificationDispatchOutboxService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatchOutboxService.class);
    private static final int BATCH_SIZE = 100;
    /** 逐行 claim 租约秒数（覆盖单行渠道发送；崩溃后到期自动重试）。 */
    static final long CLAIM_LEASE_SECONDS = 90;
    /** WA-022：重试上限，达到后行转 DEAD 终态（不再无限退避重试，需人工排查后重放）。 */
    public static final int MAX_RETRY = 10;

    private final NotificationDispatchOutboxMapper outboxRepository;
    private final ObjectMapper objectMapper;
    private final ExternalNotificationDispatcher externalDispatcher;
    private final NotifyChannelSwitchService channelSwitch;
    private final ObjectProvider<NotificationDispatchProducer> producerProvider;
    private final DistributedLockService distributedLockService;

    public NotificationDispatchOutboxService(NotificationDispatchOutboxMapper outboxRepository,
                                             ObjectMapper objectMapper,
                                             ExternalNotificationDispatcher externalDispatcher,
                                             NotifyChannelSwitchService channelSwitch,
                                             ObjectProvider<NotificationDispatchProducer> producerProvider,
                                             DistributedLockService distributedLockService) {
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
        this.externalDispatcher = externalDispatcher;
        this.channelSwitch = channelSwitch;
        this.producerProvider = producerProvider;
        this.distributedLockService = distributedLockService;
    }

    public String enqueue(NotificationDispatchMessage message) {
        String key = idempotencyKey(message);
        Instant now = Instant.now();
        NotificationDispatchOutbox row = new NotificationDispatchOutbox();
        row.setIdempotencyKey(key);
        row.setPayloadJson(toJson(message));
        row.setStatus("PENDING");
        row.setRetryCount(0);
        row.setNextRetryAt(now);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        outboxRepository.insertIgnore(row);
        return key;
    }

    public int dispatchDue() {
        int sent = 0;
        // 第10轮批次2：逐行 claim 替代普通 SELECT，多实例同轮不重复投递；
        // dispatchRow 内行锁+重读仍作第二道防线（手动 dispatchNow/ByKey 路径）。
        for (int i = 0; i < BATCH_SIZE; i++) {
            List<NotificationDispatchOutbox> claimed =
                    outboxRepository.claimDue(1, CLAIM_LEASE_SECONDS);
            if (claimed == null || claimed.isEmpty()) {
                break;
            }
            if (dispatchNow(claimed.get(0).getId())) {
                sent++;
            }
        }
        return sent;
    }

    public boolean dispatchNow(Long id) {
        if (id == null) {
            return false;
        }
        NotificationDispatchOutbox row = outboxRepository.findById(id);
        if (row == null || !isDispatchable(row.getStatus())) {
            // DEAD 是终态：自动/手动 dispatch 都不得重放（人工重放须先显式回置状态）
            return false;
        }
        return dispatchRow(row);
    }

    public boolean dispatchByKey(String key) {
        NotificationDispatchOutbox row = outboxRepository.findByKey(key);
        if (row == null || !isDispatchable(row.getStatus())) {
            return false;
        }
        return dispatchRow(row);
    }

    public boolean hasOutbox(String key) {
        return outboxRepository.findByKey(key) != null;
    }

    /**
     * 运营手动重试（消息记录 FAILED 行）：按幂等键找 outbox 行，DEAD/FAILED 先显式
     * 回置（清重试预算）再立即投递。返回 NOT_FOUND（无 outbox 行，直发/Kafka 路径
     * 无 payload 可重放，调用方 fail-closed）/ SENT（已送达，勿重复发）/
     * DISPATCHED（本次投递成功）/ FAILED（本次仍失败，已回 outbox 自动重试）。
     */
    public String manualRetryByKey(String key) {
        if (key == null || key.isBlank()) {
            return "NOT_FOUND";
        }
        NotificationDispatchOutbox row = outboxRepository.findByKey(key.trim());
        if (row == null) {
            return "NOT_FOUND";
        }
        // 与关闭/自动投递共用 notify:outbox:{id} 锁串行（Redisson 可重入，
        // dispatchRow 内再取同锁只增计数）：回置与投递之间不被关闭插队成
        // 「已回 PENDING 又被关、却回报 FAILED 待自动重试」的假状态。
        String lockKey = outboxLockKey(row.getId());
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            return "BUSY";
        }
        try {
            NotificationDispatchOutbox current = outboxRepository.findById(row.getId());
            if (current == null) {
                return "NOT_FOUND";
            }
            if ("SENT".equals(current.getStatus())) {
                return "SENT";
            }
            if ("CLOSED".equals(current.getStatus())) {
                return "CLOSED";
            }
            if ("DEAD".equals(current.getStatus()) || "FAILED".equals(current.getStatus())) {
                if (outboxRepository.resetForManualRetry(current.getId()) == 0) {
                    NotificationDispatchOutbox reread = outboxRepository.findById(current.getId());
                    if (reread == null) {
                        return "NOT_FOUND";
                    }
                    if ("SENT".equals(reread.getStatus())) {
                        return "SENT";
                    }
                    if ("CLOSED".equals(reread.getStatus())) {
                        return "CLOSED";
                    }
                    current = reread;
                } else {
                    current = outboxRepository.findById(current.getId());
                }
            }
            if (current == null || !isDispatchable(current.getStatus())) {
                return "FAILED";
            }
            return dispatchRow(current) ? "DISPATCHED" : "FAILED";
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    /**
     * 运营关闭失败消息时同步停投 outbox（高危4）：此前只关 notification_log，
     * outbox PENDING/FAILED 行仍被 dispatchDue 自动重试投递，关闭形同虚设。
     * 与投递共用 notify:outbox:{id} 锁：在途投递先完成（可能 SENT）关闭再判定，
     * 关闭先完成则投递重读 CLOSED 不再发送。返回 NOT_FOUND（无 outbox 行，
     * 直发行可直接关 log）/ SENT（实际已送达，调用方须拒绝关闭）/
     * CLOSED（本次停投）/ ALREADY_CLOSED / BUSY（投递中，稍后重试）。
     */
    public String closeByKey(String key, String reason) {
        if (key == null || key.isBlank()) {
            return "NOT_FOUND";
        }
        NotificationDispatchOutbox row = outboxRepository.findByKey(key.trim());
        if (row == null) {
            return "NOT_FOUND";
        }
        String lockKey = outboxLockKey(row.getId());
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            return "BUSY";
        }
        try {
            NotificationDispatchOutbox current = outboxRepository.findById(row.getId());
            if (current == null) {
                return "NOT_FOUND";
            }
            if ("SENT".equals(current.getStatus())) {
                return "SENT";
            }
            if ("CLOSED".equals(current.getStatus())) {
                return "ALREADY_CLOSED";
            }
            String error = "运营关闭停止投递" + (reason == null || reason.isBlank()
                    ? "" : "：" + reason.trim());
            return outboxRepository.markClosedCas(current.getId(), truncate(error)) > 0
                    ? "CLOSED" : "BUSY";
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private static String outboxLockKey(Long id) {
        return String.format("notify:outbox:%d", id);
    }

    public boolean dispatchDirect(NotificationDispatchMessage message) {
        try {
            return externalDispatcher.dispatchSuccessful(message);
        } catch (com.aicabinet.trade.messaging.NotifyClaimBusyException busy) {
            // WA-024 残留收口（2026-11-30）：dispatchDirect 只在 enqueue 失败时走——没有
            // outbox 行可重试，吞掉 busy 就是永久丢失。等 2s 重试一次（holder 此间要么
            // 成功删键/alreadySent 收敛，要么失败释放键）；仍 busy ⇒ error 显式留痕丢弃。
            try {
                Thread.sleep(2000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
            try {
                return externalDispatcher.dispatchSuccessful(message);
            } catch (com.aicabinet.trade.messaging.NotifyClaimBusyException busyAgain) {
                log.error("notification direct dispatch dropped: claim busy twice and no outbox row "
                        + "to retry userId={} template={}", message.userId(), message.templateCode());
                return false;
            }
        } catch (Exception e) {
            log.warn("direct notification dispatch failed userId={} template={}",
                    message.userId(), message.templateCode(), e);
            return false;
        }
    }

    private boolean dispatchRow(NotificationDispatchOutbox row) {
        Long id = row.getId();
        String lockKey = outboxLockKey(id);
        if (!distributedLockService.tryLock(lockKey, 60, 0)) {
            return false;
        }
        try {
            NotificationDispatchOutbox current = outboxRepository.findById(id);
            if (current == null || !isDispatchable(current.getStatus())) {
                return false;
            }
            row = current;
            String expectedStatus = row.getStatus();
            int expectedRetryCount = row.getRetryCount();
            NotificationDispatchMessage message = objectMapper.readValue(row.getPayloadJson(),
                    NotificationDispatchMessage.class);
            boolean success;
            if (channelSwitch.asyncEnabled()) {
                NotificationDispatchProducer producer = producerProvider.getIfAvailable();
                if (producer != null) {
                    producer.publish(message);
                    success = true;
                } else {
                    success = externalDispatcher.dispatchSuccessful(message);
                }
            } else {
                success = externalDispatcher.dispatchSuccessful(message);
            }
            if (success) {
                return outboxRepository.markSent(id, expectedStatus, expectedRetryCount) > 0;
            }
            markFailed(row, "外部渠道发送失败");
            return false;
        } catch (Exception e) {
            markFailed(row, e.getClass().getSimpleName() + ":" + e.getMessage());
            log.warn("notification outbox dispatch failed id={} retryCount={}", id, row.getRetryCount(), e);
            return false;
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private void markFailed(NotificationDispatchOutbox row, String error) {
        // WA-022：达到重试上限转 DEAD 终态，不再安排下次重试；error 留档便于人工排查。
        // 第10轮批次2：快照 CAS（status+retry_count），晚到失败不覆盖他人结论。
        if (row.getRetryCount() + 1 >= MAX_RETRY) {
            int dead = outboxRepository.markDeadCas(row.getId(), row.getStatus(),
                    row.getRetryCount(), truncate(error));
            if (dead == 0) {
                log.warn("notification outbox markDead CAS lost id={}", row.getId());
            } else {
                log.error("notification outbox reached max retry, marked DEAD id={} retryCount={} error={}",
                        row.getId(), row.getRetryCount(), error);
            }
            return;
        }
        long delayMinutes = Math.min(1L << Math.min(row.getRetryCount(), 6), 360);
        Instant nextRetryAt = Instant.now().plus(Duration.ofMinutes(delayMinutes));
        int failed = outboxRepository.markFailedCas(row.getId(), row.getStatus(),
                row.getRetryCount(), nextRetryAt, truncate(error));
        if (failed == 0) {
            log.warn("notification outbox markFailed CAS lost id={}", row.getId());
        }
    }

    /** 可投递状态：仅 PENDING/FAILED；SENT/DEAD/CLOSED 为终态吸收。 */
    private static boolean isDispatchable(String status) {
        return "PENDING".equals(status) || "FAILED".equals(status);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 1000 ? value : value.substring(0, 1000);
    }

    private String toJson(NotificationDispatchMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize notification dispatch", e);
        }
    }

    public static String idempotencyKey(NotificationDispatchMessage message) {
        if ("refund_success".equals(message.templateCode())
                && message.clientMsgId() != null && !message.clientMsgId().isBlank()) {
            return message.clientMsgId().trim();
        }
        String raw = String.format("%s|%s|%s|%s|%s|%s",
                nullToEmpty(message.audience()),
                nullToEmpty(message.userId()),
                nullToEmpty(message.merchantId()),
                nullToEmpty(message.templateCode()),
                nullToEmpty(message.bizType()),
                nullToEmpty(message.bizId()));
        if (message.bizId() == null || message.bizId().isBlank()) {
            raw = String.format("%s|%s|%s", raw,
                    nullToEmpty(message.title()), nullToEmpty(message.body()));
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String nullToEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}

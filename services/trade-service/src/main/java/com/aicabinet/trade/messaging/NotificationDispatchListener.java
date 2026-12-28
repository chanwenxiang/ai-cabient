package com.aicabinet.trade.messaging;

import com.aicabinet.common.constants.KafkaTopics;
import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.service.ExternalNotificationDispatcher;
import com.aicabinet.trade.service.NotificationDispatchOutboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.LongConsumer;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** 消费通知分发队列并执行微信订阅消息 / 短信外呼。 */
@Component
@ConditionalOnProperty(prefix = "aicabinet.notify", name = "async-enabled", havingValue = "true")
public class NotificationDispatchListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatchListener.class);

    private static final String DEDUPE_KEY_PREFIX = "aicabinet:notify:dispatch:";
    private static final Duration PROCESSING_TTL = Duration.ofMinutes(5);
    private static final Duration DONE_TTL = Duration.ofHours(24);

    /** WA-021：BUSY 时另一实例仍在处理同一消息，改为有界等待重查（每 2s 一次，最多 30 次 ≈ 60s）再放弃。 */
    static final Duration BUSY_WAIT_INTERVAL = Duration.ofSeconds(2);
    static final int BUSY_MAX_WAIT_ATTEMPTS = 30;

    /** 仅 DONE 视为重复；PROCESSING 未过期返回 2 让 Kafka 重试，崩溃后 TTL 到期可重新抢占。旧版字面 1 允许重抢，由渠道 SENT 日志兜底防双发。 */
    private static final String CLAIM_LUA =
            "local value = redis.call('GET', KEYS[1]) "
            + "if not value then "
            + "  redis.call('SET', KEYS[1], ARGV[1] .. '|PROCESSING', 'PX', ARGV[2]) return 1 end "
            + "if value == '1' then "
            + "  redis.call('SET', KEYS[1], ARGV[1] .. '|PROCESSING', 'PX', ARGV[2]) return 1 end "
            + "if string.sub(value, -5) == '|DONE' then return 0 end "
            + "return 2";

    /** owner 校验后原子转为 DONE 并延长 TTL，避免 CAS 与过期设置之间崩溃。 */
    private static final String MARK_DONE_LUA =
            "if redis.call('GET', KEYS[1]) == ARGV[1] .. '|PROCESSING' then "
            + "  redis.call('SET', KEYS[1], ARGV[1] .. '|DONE', 'PX', ARGV[2]) return 1 end "
            + "return 0";

    /** 仅当前 owner 可释放，避免旧请求删除新请求的处理槽。 */
    private static final String RELEASE_LUA =
            "if redis.call('GET', KEYS[1]) == ARGV[1] .. '|PROCESSING' then "
            + "  return redis.call('DEL', KEYS[1]) end "
            + "return 0";

    private final ExternalNotificationDispatcher dispatcher;
    private final ObjectMapper objectMapper;
    private final RedissonClient redisson;
    /** 等待间隔睡眠（毫秒）；仅单测注入 no-op 实现，生产走 Thread.sleep。 */
    private final LongConsumer sleeper;

    public NotificationDispatchListener(ExternalNotificationDispatcher dispatcher,
                                        ObjectMapper objectMapper,
                                        RedissonClient redisson) {
        this(dispatcher, objectMapper, redisson, NotificationDispatchListener::sleepMillis);
    }

    NotificationDispatchListener(ExternalNotificationDispatcher dispatcher,
                                 ObjectMapper objectMapper,
                                 RedissonClient redisson,
                                 LongConsumer sleeper) {
        this.dispatcher = dispatcher;
        this.objectMapper = objectMapper;
        this.redisson = redisson;
        this.sleeper = sleeper;
    }

    @KafkaListener(topics = KafkaTopics.NOTIFY_DISPATCH_REQUEST, groupId = "trade-service")
    public void onMessage(String payload) {
        // 消息重复修复（lane D）：去重键此前是整包 payload 哈希——同一逻辑消息只要正文/
        // 短信参数字段序/金额渲染有任何差异（如 outbox 重投时参数重组装），哈希就不同，
        // DONE 槽拦不住、外部渠道真重发。改用与 outbox 入队同一语义幂等键
        // （audience/userId/merchantId/template/bizType/bizId 不可变字段派生，
        // refund_success 用 clientMsgId），与 enqueue/DLT 查行口径一致。
        // payload 不可解析时回退整包哈希占槽，再按原语义抛错进 DLT（毒消息不静默吞）。
        ParsedPayload parsedPayload = parsePayload(payload);
        NotificationDispatchMessage parsed = parsedPayload.message();
        Exception parseFailure = parsedPayload.failure();
        String key = DEDUPE_KEY_PREFIX + (parsed != null
                ? NotificationDispatchOutboxService.idempotencyKey(parsed)
                : sha256Hex(payload));
        String owner = UUID.randomUUID().toString();
        Claim claim;
        try {
            claim = claim(key, owner);
        } catch (Exception e) {
            throw new IllegalStateException("notification dispatch claim failed", e);
        }
        if (claim == Claim.DONE) {
            log.info("notification dispatch duplicated, skip sha256={}", sha256Hex(payload));
            return;
        }
        if (claim == Claim.BUSY) {
            // WA-021：BUSY 说明另一实例仍在处理同一条消息（PROCESSING 槽 5min TTL 未过期）。
            // 旧逻辑直接抛错，Kafka 约 2 秒内的重投会继续撞 PROCESSING，3 次后进 DLT 造成通知丢失。
            // 改为有界等待重查：每 2 秒重新 claim 一次，最多 30 次（约 60 秒）；
            // 期间槽位变 DONE 则按重复消息跳过；变 ACQUIRED 则用新 owner 接管继续处理；
            // 超过 60 秒仍 BUSY 才保持原抛错语义（交给 Kafka 后续重试 / DLT）。
            BusyWaitResult waited = waitBusyClaim(key);
            claim = waited.claim();
            if (claim == Claim.DONE) {
                log.info("notification dispatch duplicated after busy wait, skip sha256={}", sha256Hex(payload));
                return;
            }
            if (claim == Claim.BUSY) {
                throw new IllegalStateException("notification dispatch still processing sha256=" + sha256Hex(payload));
            }
            owner = waited.owner();
        }
        try {
            if (parseFailure != null) {
                throw parseFailure;
            }
            dispatcher.dispatch(parsed);
            markDone(key, owner);
        } catch (NotifyClaimBusyException e) {
            // WA-024：声明锁被并发发送方持有 ⇒ dispatch 未实际发送即抛。绝不 markDone——
            // release 本实例的 Kafka 去重槽后原样上抛，交给 Kafka 按既有重试语义重投：
            // 下轮要么持锁方已 DONE（claim=DONE 跳过）要么槽位已释放（补发）；
            // 若持锁方仍持锁则再次走到这里继续重投，直至既有重试/DLT 语义兜底。
            release(key, owner);
            log.warn("notification dispatch claim busy (concurrent sender holds lock), requeue sha256={}",
                    sha256Hex(payload));
            throw e;
        } catch (Exception e) {
            release(key, owner);
            log.error("failed to process notification dispatch sha256={}", sha256Hex(payload), e);
            if (e instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("notification dispatch failed", e);
        }
    }

    /** 解析消息体：失败不在此抛出（需先按回退哈希占 Dedupe 槽再进 DLT），由 onMessage 统一重抛。 */
    private ParsedPayload parsePayload(String payload) {
        try {
            return new ParsedPayload(objectMapper.readValue(payload, NotificationDispatchMessage.class), null);
        } catch (Exception e) {
            return new ParsedPayload(null, e);
        }
    }

    private record ParsedPayload(NotificationDispatchMessage message, Exception failure) {}

    private Claim claim(String key, String owner) {
        Long result = eval(CLAIM_LUA, key, owner, String.valueOf(PROCESSING_TTL.toMillis()));
        if (result != null && result == 1) {
            return Claim.ACQUIRED;
        }
        if (result != null && result == 0) {
            return Claim.DONE;
        }
        return Claim.BUSY;
    }

    /**
     * WA-021 有界等待：对 BUSY 槽位每 {@link #BUSY_WAIT_INTERVAL} 重新 claim 一次，最多 {@link #BUSY_MAX_WAIT_ATTEMPTS} 次。
     * 每次重 claim 使用新的 owner UUID；等待期间变 DONE 返回 {@code claim=DONE}（调用方按重复消息跳过），
     * 变 ACQUIRED 返回 {@code claim=ACQUIRED} 及新 owner；Redis 访问失败按仍 BUSY 继续等待，最终超时返回 {@code claim=BUSY}。
     */
    private BusyWaitResult waitBusyClaim(String key) {
        for (int attempt = 1; attempt <= BUSY_MAX_WAIT_ATTEMPTS; attempt++) {
            sleeper.accept(BUSY_WAIT_INTERVAL.toMillis());
            String owner = UUID.randomUUID().toString();
            try {
                Claim claim = claim(key, owner);
                if (claim != Claim.BUSY) {
                    return new BusyWaitResult(claim, owner);
                }
            } catch (Exception e) {
                log.warn("notification dispatch busy wait re-claim failed, attempt={}/{}", attempt, BUSY_MAX_WAIT_ATTEMPTS, e);
            }
        }
        return new BusyWaitResult(Claim.BUSY, null);
    }

    private static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("notification dispatch busy wait interrupted", e);
        }
    }

    /** BUSY 等待结果：{@code claim=ACQUIRED} 时 {@code owner} 为本次接管的新 owner，其余情况为 null。 */
    private record BusyWaitResult(Claim claim, String owner) {
    }

    private void markDone(String key, String owner) {
        Long result = eval(MARK_DONE_LUA, key, owner, String.valueOf(DONE_TTL.toMillis()));
        if (result == null || result != 1) {
            throw new IllegalStateException("notification dispatch lost dedupe ownership");
        }
    }

    private void release(String key, String owner) {
        try {
            eval(RELEASE_LUA, key, owner);
        } catch (Exception releaseError) {
            // key 本身已是 sha256Hex(payload) 的结果，直接打 key 便于用日志反查 Redis 里的去重槽（WA-028）。
            log.error("failed to release dispatch dedupe key sha256={}", key, releaseError);
        }
    }

    private Long eval(String lua, String key, Object... values) {
        return redisson.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE, lua, RScript.ReturnType.INTEGER, List.of(key), values);
    }

    private enum Claim { ACQUIRED, DONE, BUSY }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

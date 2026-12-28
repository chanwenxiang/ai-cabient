package com.aicabinet.jiangyi.outbox;

import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 设备事件 durable outbox 入队客户端（V596，P2 识别/开门通知）。
 *
 * <p><b>链路</b>：gateway 直发 trade 失败（识别 edge-results 未受理/异常、开门失败通知异常）
 * → 本类入队 trade {@code device_event_outbox}（DB 为系统记录，trade 定时投递/退避/死信告警）
 * → 若入队本身也失败（trade 不可达正是直发失败的常见成因），先暂存 Redis
 * （hash + ZSET，与 {@code CommandTracker} 同款形态，survive gateway 重启），
 * 定时补入队，成功后删除暂存。设备回包语义不变：入队/暂存均为 fire-and-forget，
 * 失败只记日志，设备仍回 200（防固件无退避重试风暴的既有取舍）。</p>
 *
 * <p><b>幂等键只用不可变业务元素</b>：识别 = {@code RECOGNITION:{sessionId}:{items哈希}}
 * （二次甄别 items 不同 ⇒ 不同键，不会被首报失败行吞掉；occurredAt 等可变字段不入键）；
 * 开门失败 = {@code OPEN_FAILED:{sessionId}:{pullFailed}}（reason 文案可变，不入键）。
 * trade 侧唯一索引 + ON CONFLICT DO NOTHING，重复入队静默吸收。</p>
 *
 * <p><b>暂存不丢弃</b>：补入队失败按指数退避重试；暂存超过告警阈值（默认 6h）仍未入队
 * 则经既有运营告警通道（trade ops-alerts）提醒一次并继续重试，不设丢弃上限——
 * 死信裁定在 trade DB 侧，gateway 暂存只负责把事件送进 DB。</p>
 */
@Component
public class DeviceEventOutboxClient {

    private static final Logger log = LoggerFactory.getLogger(DeviceEventOutboxClient.class);

    public static final String TYPE_RECOGNITION = "RECOGNITION";
    public static final String TYPE_OPEN_FAILED = "OPEN_FAILED";
    /** 归一化前原始识别报文 inbox（V611）：入口先持久化原文，trade 投递落留档台账。 */
    public static final String TYPE_RECOGNITION_RAW = "RECOGNITION_RAW";
    /**
     * U-D1/U-D2 本地持久队列类型：trade device_event_outbox 只收 RECOGNITION/
     * OPEN_FAILED/RECOGNITION_RAW（未知类型入队恒 400），门事件/识别超时转发失败
     * 不能伪装成既有类型入队。复用本类 Redis 暂存（hash+ZSET，survive 重启、退避、
     * 超阈值告警），flush 时由 gateway 直接重投 trade 对应端点，不进 trade outbox 表。
     */
    public static final String TYPE_DOOR_EVENT = "DOOR_EVENT";
    public static final String TYPE_RECOGNIZE_TIMEOUT = "RECOGNIZE_TIMEOUT";
    /** 录像上报转发失败本地重投：trade 无此 outbox 类型，flush 时直投 order-video-report。 */
    public static final String TYPE_ORDER_VIDEO = "ORDER_VIDEO";

    private static final String KEY_STAGING_DUE = "jiangyi:outbox:staging:due";
    private static final String KEY_STAGING_PREFIX = "jiangyi:outbox:staging:";
    /** 暂存原子写入（第16轮）：此前 putIfAbsent(payload)+putAll(其余字段)+expire+zadd
     * 四步非原子，进程在中间崩溃/被 flush 抢先读到只有 payload 的半成品 hash ⇒
     * eventType 为空入队 trade 恒被拒、退避重试永不成功（毒丸）。Lua 一次写全：
     * 已存在同 bizKey 暂存保留首份（幂等），但仍刷新 due 让补入队尽快发生。 */
    private static final org.springframework.data.redis.core.script.RedisScript<Long> STAGE =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                    "if redis.call('hexists', KEYS[1], 'payloadJson') == 0 then "
                            + "redis.call('hset', KEYS[1], 'payloadJson', ARGV[1], "
                            + "'eventType', ARGV[2], 'bizKey', ARGV[3], 'sessionId', ARGV[4], "
                            + "'deviceId', ARGV[5], 'attempts', '0', 'createdAt', ARGV[6], "
                            + "'alerted', 'false'); "
                            + "redis.call('pexpire', KEYS[1], ARGV[7]); end; "
                            + "redis.call('zadd', KEYS[2], ARGV[8], ARGV[3]); return 1",
                    Long.class);
    /** 暂存 hash 存活时长：远超告警阈值，避免运营未处置前被 TTL 清掉（7 天）。 */
    private static final Duration STAGING_TTL = Duration.ofDays(7);
    private static final int FLUSH_PAGE_SIZE = 100;

    private final TradeInternalClient tradeInternalClient;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final long stagingAlertAfterMs;

    public DeviceEventOutboxClient(TradeInternalClient tradeInternalClient,
                                   StringRedisTemplate redis,
                                   ObjectMapper objectMapper,
                                   @Value("${aicabinet.jiangyi.outbox.staging-alert-after-ms:21600000}")
                                   long stagingAlertAfterMs) {
        this.tradeInternalClient = tradeInternalClient;
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.stagingAlertAfterMs = stagingAlertAfterMs;
    }

    /** 识别结果直发未受理时入队（payload 为归一化后的 VisionRecognitionResultDto 原文）。 */
    public void enqueueRecognition(VisionRecognitionResultDto result) {
        try {
            String payload = objectMapper.writeValueAsString(result);
            enqueue(TYPE_RECOGNITION, recognitionBizKey(result),
                    result.sessionId(), result.deviceId(), payload);
        } catch (Exception e) {
            log.error("jiangyi outbox recognition enqueue failed sessionId={}",
                    result == null ? null : result.sessionId(), e);
        }
    }

    /**
     * 原始识别报文入队（V611 inbox）：必须在归一化/映射解析<b>之前</b>调用——
     * 归一化抛异常、映射未命中、trade 不可达时原文都已持久化（DB 或 Redis 暂存），
     * trade 定时投递落留档台账，失败退避/死信告警，不再只剩 finally 里一次
     * fire-and-forget 留档。永不抛异常，不改变设备回包与结算时序。
     *
     * @param rawJson 原始请求体 JSON（orderNo/transactionId/payType/forms 原样）
     */
    public void enqueueRecognitionRaw(String sessionId, String deviceId, String rawJson) {
        try {
            if (rawJson == null || rawJson.isBlank()) {
                return;
            }
            enqueue(TYPE_RECOGNITION_RAW, recognitionRawBizKey(sessionId, deviceId, rawJson),
                    sessionId, deviceId, rawJson);
        } catch (Exception e) {
            log.error("jiangyi outbox recognition-raw enqueue failed sessionId={}", sessionId, e);
        }
    }

    /** 开门失败通知直发异常时入队。 */
    public void enqueueOpenFailed(String sessionId, String reason, String deviceId,
                                  boolean pullFailed) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sessionId", sessionId);
            payload.put("reason", reason);
            payload.put("deviceId", deviceId);
            payload.put("pullFailed", pullFailed);
            enqueue(TYPE_OPEN_FAILED, openFailedBizKey(sessionId, pullFailed),
                    sessionId, deviceId, objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            log.error("jiangyi outbox open-failed enqueue failed sessionId={}", sessionId, e);
        }
    }

    /** U-D1：门 OPEN/CLOSED 转发 trade 失败（非 4xx 永久拒绝）→ 本地持久队列重投。 */
    public void enqueueDoorEvent(String sessionId, String deviceId, DoorState doorState,
                                 long occurredAtMs) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sessionId", sessionId);
            payload.put("deviceId", deviceId);
            payload.put("doorState", doorState.name());
            payload.put("occurredAtMs", occurredAtMs);
            stage(TYPE_DOOR_EVENT, doorEventBizKey(sessionId, doorState), sessionId, deviceId,
                    objectMapper.writeValueAsString(payload), 1_000L);
        } catch (Exception e) {
            log.error("jiangyi outbox door-event stage failed sessionId={} state={}",
                    sessionId, doorState, e);
        }
    }

    /** U-D2：recognize-timeout 转发失败 → 本地持久队列重投（争议单成因不丢）。 */
    public void enqueueRecognizeTimeout(String sessionId, String deviceId, String cause,
                                        String vendorDetail) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sessionId", sessionId);
            payload.put("deviceId", deviceId);
            payload.put("cause", cause);
            payload.put("vendorDetail", vendorDetail);
            stage(TYPE_RECOGNIZE_TIMEOUT,
                    recognizeTimeoutBizKey(sessionId, cause, vendorDetail), sessionId, deviceId,
                    objectMapper.writeValueAsString(payload), 1_000L);
        } catch (Exception e) {
            log.error("jiangyi outbox recognize-timeout stage failed sessionId={} cause={}",
                    sessionId, cause, e);
        }
    }

    /**
     * 录像上报直发 trade 失败 → Redis 暂存重投（退避+超阈值运营告警，与门事件同通道）。
     * 幂等键只用不可变元素（订单+片号+地址内容哈希）：同片重报同键吸收，地址更正换键不被吞。
     * 返回是否已暂存；false 表示 Redis 也不可达，调用方须留失败标记日志（只剩日志兜底）。
     */
    public boolean enqueueOrderVideo(String deviceId, String orderNo, Integer serialNum,
                                     Integer videoQuantity, java.util.List<String> videoUrls) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("deviceId", deviceId);
            payload.put("orderNo", orderNo);
            payload.put("serialNum", serialNum);
            payload.put("videoQuantity", videoQuantity);
            payload.put("videoUrls", videoUrls == null ? java.util.List.of() : videoUrls);
            String bizKey = orderVideoBizKey(orderNo, serialNum, videoUrls);
            boolean staged = stage(TYPE_ORDER_VIDEO, bizKey, orderNo, deviceId,
                    objectMapper.writeValueAsString(payload), 1_000L);
            log.warn("jiangyi outbox order-video staged={} bizKey={} orderNo={} serial={}",
                    staged, bizKey, orderNo, serialNum);
            return staged;
        } catch (Exception e) {
            log.error("jiangyi outbox order-video stage failed orderNo={} serial={}",
                    orderNo, serialNum, e);
            return false;
        }
    }

    static String orderVideoBizKey(String orderNo, Integer serialNum,
                                   java.util.List<String> videoUrls) {
        String urls = videoUrls == null ? "" : String.join(",", videoUrls);
        return TYPE_ORDER_VIDEO + ":" + bizScope(orderNo) + ":"
                + (serialNum == null ? "auto" : serialNum) + ":" + sha256Hex16(urls);
    }

    static String doorEventBizKey(String sessionId, DoorState doorState) {
        return TYPE_DOOR_EVENT + ":" + bizScope(sessionId) + ":" + doorState.name();
    }

    static String recognizeTimeoutBizKey(String sessionId, String cause, String vendorDetail) {
        return TYPE_RECOGNIZE_TIMEOUT + ":" + bizScope(sessionId) + ":"
                + (cause == null ? "" : cause) + ":"
                + sha256Hex16(vendorDetail == null ? "" : vendorDetail);
    }

    private static boolean isLocalType(String eventType) {
        return TYPE_DOOR_EVENT.equals(eventType) || TYPE_RECOGNIZE_TIMEOUT.equals(eventType)
                || TYPE_ORDER_VIDEO.equals(eventType);
    }

    /** 入队 trade DB；失败暂存 Redis 待补入队。永不抛异常（不改变设备回包语义）。 */
    void enqueue(String eventType, String bizKey, String sessionId, String deviceId,
                 String payloadJson) {
        try {
            tradeInternalClient.enqueueDeviceEventOutbox(eventType, bizKey, sessionId, deviceId,
                    payloadJson);
            log.warn("jiangyi outbox enqueued to trade type={} bizKey={}", eventType, bizKey);
        } catch (Exception e) {
            log.warn("jiangyi outbox enqueue to trade failed, staging in redis type={} bizKey={}: {}",
                    eventType, bizKey, e.getMessage());
            stage(eventType, bizKey, sessionId, deviceId, payloadJson, 15_000L);
        }
    }

    private boolean stage(String eventType, String bizKey, String sessionId, String deviceId,
                          String payloadJson, long delayMs) {
        try {
            long now = System.currentTimeMillis();
            redis.execute(STAGE, java.util.List.of(stagingKey(bizKey), KEY_STAGING_DUE),
                    payloadJson, eventType, bizKey,
                    sessionId == null ? "" : sessionId,
                    deviceId == null ? "" : deviceId,
                    String.valueOf(now), String.valueOf(STAGING_TTL.toMillis()),
                    String.valueOf(now + delayMs));
            return true;
        } catch (Exception e) {
            // trade 与 Redis 双不可达：最后防线只剩日志 + watchdog 兜底（既有行为，不劣化）
            log.error("jiangyi outbox staging failed type={} bizKey={} — event only in log/watchdog",
                    eventType, bizKey, e);
            return false;
        }
    }

    /** 定时把 Redis 暂存补入队 trade DB；失败指数退避，超阈值告警一次后继续重试。 */
    @Scheduled(fixedDelayString = "${aicabinet.jiangyi.outbox.flush-delay-ms:30000}")
    public void flushStaging() {
        Set<String> due;
        try {
            due = redis.opsForZSet().rangeByScore(KEY_STAGING_DUE, 0,
                    System.currentTimeMillis(), 0, FLUSH_PAGE_SIZE);
        } catch (Exception e) {
            log.warn("jiangyi outbox staging flush skipped: {}", e.getMessage());
            return;
        }
        if (due == null || due.isEmpty()) {
            return;
        }
        for (String bizKey : due) {
            flushOne(bizKey);
        }
    }

    private void flushOne(String bizKey) {
        String key = stagingKey(bizKey);
        Map<Object, Object> fields;
        try {
            fields = redis.opsForHash().entries(key);
        } catch (Exception e) {
            log.warn("jiangyi outbox staging read failed bizKey={}: {}", bizKey, e.getMessage());
            return;
        }
        if (fields == null || fields.isEmpty()) {
            // hash 已过期/被清：出队避免 ZSET 悬空成员每轮空转
            redis.opsForZSet().remove(KEY_STAGING_DUE, bizKey);
            return;
        }
        String eventType = str(fields.get("eventType"));
        String sessionId = str(fields.get("sessionId"));
        String deviceId = str(fields.get("deviceId"));
        String payloadJson = str(fields.get("payloadJson"));
        if (eventType.isBlank() || payloadJson.isBlank()) {
            // 存量半成品暂存（原子化前的崩溃窗口）：入队恒被 trade 拒，死信出队
            // 防毒丸每轮空转；原文只剩日志（payload 长度留痕，不打全量）。
            log.error("jiangyi outbox staging poison (blank type/payload) bizKey={} "
                    + "payloadLen={} dead-letter evict", bizKey, payloadJson.length());
            redis.delete(key);
            redis.opsForZSet().remove(KEY_STAGING_DUE, bizKey);
            return;
        }
        try {
            deliverStaged(eventType, bizKey, sessionId, deviceId, payloadJson); 
            redis.delete(key);
            redis.opsForZSet().remove(KEY_STAGING_DUE, bizKey);
            log.info("jiangyi outbox staging flushed to trade type={} bizKey={}", eventType, bizKey);
        } catch (Exception e) {
            long attempts = parseLong(str(fields.get("attempts"))) + 1;
            long createdAt = parseLong(str(fields.get("createdAt")));
            try {
                redis.opsForHash().put(key, "attempts", String.valueOf(attempts));
                redis.opsForZSet().add(KEY_STAGING_DUE, bizKey,
                        System.currentTimeMillis() + backoffMs(attempts));
            } catch (Exception redisEx) {
                log.warn("jiangyi outbox staging reschedule failed bizKey={}: {}",
                        bizKey, redisEx.getMessage());
            }
            log.warn("jiangyi outbox staging flush failed bizKey={} attempt={}: {}",
                    bizKey, attempts, e.getMessage());
            if (!"true".equals(str(fields.get("alerted")))
                    && createdAt > 0
                    && System.currentTimeMillis() - createdAt > stagingAlertAfterMs) {
                tradeInternalClient.postOpsAlert("DEVICE_EVENT_OUTBOX_STAGING_STUCK",
                        deviceId.isEmpty() ? null : deviceId,
                        "设备事件 outbox 暂存超 " + (stagingAlertAfterMs / 3_600_000L)
                                + "h 未能入队 trade type=" + eventType + " bizKey=" + bizKey
                                + " sessionId=" + sessionId + " attempts=" + attempts);
                try {
                    redis.opsForHash().put(key, "alerted", "true");
                } catch (Exception redisEx) {
                    log.warn("jiangyi outbox staging alert mark failed bizKey={}", bizKey, redisEx);
                }
            }
        }
    }

    /**
     * 暂存投递：trade outbox 类型补入队 DB；本地类型（U-D1/U-D2）直接重投对应端点。
     * 4xx = trade 永久拒绝（会话已终局/TOO_EARLY 等幂等场景），视为已投递出队，
     * 不无限重试成毒丸；5xx/网络异常抛出走既有退避+超阈值告警。
     */
    private void deliverStaged(String eventType, String bizKey, String sessionId,
                               String deviceId, String payloadJson) throws Exception {
        if (!isLocalType(eventType)) {
            tradeInternalClient.enqueueDeviceEventOutbox(eventType, bizKey,
                    sessionId.isEmpty() ? null : sessionId,
                    deviceId.isEmpty() ? null : deviceId, payloadJson);
            return;
        }
        JsonNode payload = objectMapper.readTree(payloadJson);
        try {
            if (TYPE_DOOR_EVENT.equals(eventType)) {
                tradeInternalClient.doorEvent(new DoorEventRequest(
                        payload.path("sessionId").asText(null),
                        payload.path("deviceId").asText(null),
                        DoorState.valueOf(payload.path("doorState").asText()),
                        payload.path("occurredAtMs").asLong(System.currentTimeMillis())));
            } else if (TYPE_ORDER_VIDEO.equals(eventType)) {
                java.util.List<String> urls = new java.util.ArrayList<>();
                for (JsonNode node : payload.path("videoUrls")) {
                    urls.add(node.isNull() ? "" : node.asText(""));
                }
                tradeInternalClient.orderVideoReport(
                        payload.path("deviceId").asText(null),
                        payload.path("orderNo").asText(null),
                        payload.path("serialNum").isNull() || payload.path("serialNum").isMissingNode()
                                ? null : payload.path("serialNum").asInt(),
                        payload.path("videoQuantity").isNull()
                                || payload.path("videoQuantity").isMissingNode()
                                ? null : payload.path("videoQuantity").asInt(),
                        urls);
            } else {
                tradeInternalClient.recognizeTimeout(
                        payload.path("sessionId").asText(null),
                        payload.path("deviceId").asText(null),
                        payload.path("cause").asText(null),
                        payload.path("vendorDetail").isNull()
                                ? null : payload.path("vendorDetail").asText(null));
            }
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            if (!e.getStatusCode().is4xxClientError()) {
                throw e;
            }
            log.warn("jiangyi outbox local deliver permanently rejected type={} bizKey={} status={} — evict",
                    eventType, bizKey, e.getStatusCode());
        }
    }

    /** 退避：15s 起翻倍，封顶 15min。 */
    static long backoffMs(long attempts) {
        long shift = Math.min(Math.max(attempts - 1, 0), 10);
        return Math.min(900_000L, 15_000L << shift);
    }

    static String recognitionBizKey(VisionRecognitionResultDto result) {
        String items = result.items() == null ? "" : result.items().stream()
                .map(item -> item.skuId() + "x" + item.quantity())
                .sorted()
                .collect(Collectors.joining(","));
        return TYPE_RECOGNITION + ":" + bizScope(result.sessionId()) + ":"
                + sha256Hex16(items + "|explicitEmpty=" + result.explicitEmpty());
    }

    /** sessionId 设备自报长度不可信：超 100 改哈希，保 biz_key 不超列宽 160
     * （此前 RECOGNITION/OPEN_FAILED 两键未做，超长单号入队恒失败+暂存毒丸）。 */
    private static String bizScope(String sessionId) {
        String scope = sessionId == null ? "" : sessionId.trim();
        return scope.length() > 100 ? sha256Hex16(scope) : scope;
    }

    /**
     * 原始报文幂等键只用不可变元素：会话（空单号时退设备）+ 原文内容哈希。
     * 同报文重报同键（幂等吸收）；更正/二次甄别原文不同 ⇒ 不同键，不被首报吞掉。
     * 到达时刻等可变字段不入键。sessionId 超长时改用其哈希，保证不超 biz_key 列宽 160。
     */
    static String recognitionRawBizKey(String sessionId, String deviceId, String rawJson) {
        String scope = sessionId != null && !sessionId.isBlank() ? sessionId.trim()
                : "device:" + (deviceId == null ? "unknown" : deviceId.trim());
        if (scope.length() > 100) {
            scope = sha256Hex16(scope);
        }
        return TYPE_RECOGNITION_RAW + ":" + scope + ":" + sha256Hex16(rawJson);
    }

    static String openFailedBizKey(String sessionId, boolean pullFailed) {
        return TYPE_OPEN_FAILED + ":" + bizScope(sessionId) + ":" + pullFailed;
    }

    /** Redis key 不直接拼设备自报 sessionId（键空间注入面），对 bizKey 取哈希。 */
    private static String stagingKey(String bizKey) {
        return KEY_STAGING_PREFIX + sha256Hex16(bizKey) + sha256Hex16("staging:" + bizKey);
    }

    private static String sha256Hex16(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String str(Object value) {
        return value == null ? "" : value.toString();
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}

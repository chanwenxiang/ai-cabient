package com.aicabinet.device.service;
import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.constants.SessionTimeouts;
import com.aicabinet.device.util.SafeKeyParts;

import com.aicabinet.device.client.TradeServiceClient;
import com.aicabinet.device.metrics.DeviceMqttMetrics;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
public class DeviceCommandTracker {
    private static final String LATE_FAILED_ACK = "LATE_FAILED_ACK";
    private static final String DUPLICATE_ACK = "DUPLICATE_ACK";
    private static final String LATE_ACK = "LATE_ACK";
    private static final String STATUS_PENDING = "PENDING";
    private static final String TIMEOUT = "TIMEOUT";
    private static final String ACKED = "ACKED";

    /** H54：OPEN_DOOR ACK 超时通知 trade 置失败的原因文案。 */
    private static final String OPEN_DOOR_ACK_TIMEOUT_REASON = "开门指令确认超时";
    /** 批次B：设备显式 ACK 失败通知 trade 置失败的原因文案。 */
    private static final String OPEN_DOOR_ACK_FAILED_REASON = "开门指令被设备拒绝";

    private static final Logger log = LoggerFactory.getLogger(DeviceCommandTracker.class);
    /** ACK 判死阈值（ms）。默认 = SessionTimeouts 地板 70s，见 resolveAckTimeoutMs。 */
    private final long ackTimeoutMs;
    private static final int MAX_RECENT_COMMANDS = 500;
    /**
     * 过期扫描的分批参数（P3-r19-30）。
     *
     * <p>单批 200 条：一次 ZREM + HGETALL 往返约 1~2ms，200 条 ~ 0.4s，远小于 5s 调度间隔。
     * 每轮最多 5 批 = 1000 条/轮 = 12000 条/分钟；即使停机一天积压 17 万条，也能在一轮
     * 调度周期内收敛，而单轮最长占用约 2s（不超过调度间隔，不会自我堆积）。
     */
    private static final int EXPIRE_SCAN_BATCH = 200;
    private static final int EXPIRE_SCAN_MAX_BATCHES = 5;
    private static final String KEY_PREFIX = "aicabinet:device-cmd:";
    /** 待 ACK 命令索引：score = publishedAtMs，超时用 ZRANGEBYSCORE（B-20，避免全量 SCAN） */
    private static final String PENDING_ZSET = KEY_PREFIX + "pending-z";
    private static final long KEY_TTL_SECONDS = 3600L;
    /** 开门 session 幂等 claim 租约：覆盖 HTTP 响应丢失重试窗 + ACK 判死窗。 */
    static final long OPEN_DOOR_CLAIM_TTL_SECONDS = 180L;
    private static final String OPEN_DOOR_CLAIM_PREFIX = KEY_PREFIX + "open-door-session:";
    /** 本地回退模式的 session claim（value=commandId|deviceId|state|expireAtMs）。 */
    private final Map<String, String> localOpenDoorClaims = new ConcurrentHashMap<>();

    private static final RedisScript<String> ACK_STATE_SCRIPT = new DefaultRedisScript<>("""
            local status = redis.call('HGET', KEYS[1], 'status')
            local registeredDevice = redis.call('HGET', KEYS[1], 'deviceId')
            local expectedDevice = ARGV[1]
            if expectedDevice ~= '' and registeredDevice ~= '' and registeredDevice ~= expectedDevice then
              return 'MISMATCH'
            end
            local success = ARGV[2]
            local now = ARGV[3]
            local commandId = ARGV[4]
            local ttl = ARGV[5]
            if not status then
              -- 批次B：未知 commandId 不建 hash（此前 HSET+EXPIRE 使任意伪造 commandId
              -- 都能在 Redis 落一个 1h TTL 的键，洪泛即内存放大）。只回 UNKNOWN 计数告警。
              return 'UNKNOWN'
            end
            if status == 'PENDING' then
              local nextStatus = success == '1' and 'ACKED' or 'FAILED'
              redis.call('HSET', KEYS[1], 'status', nextStatus, 'success', success, 'updatedAtMs', now)
              redis.call('ZREM', KEYS[2], commandId)
              return nextStatus
            end
            if status == 'TIMEOUT' then
              local nextStatus = success == '1' and 'LATE_ACK' or 'LATE_FAILED_ACK'
              redis.call('HSET', KEYS[1], 'status', nextStatus, 'success', success, 'updatedAtMs', now)
              redis.call('ZREM', KEYS[2], commandId)
              return nextStatus
            end
            -- U-D7 终态吸收：ACKED/FAILED/LATE_* 等终态不被重复/迟到 ACK 覆写
            -- （此前覆写成 DUPLICATE_ACK 丢失原始结论与 success）；只回 DUPLICATE_ACK
            -- 信号供调用方记日志，hash 原样保留。
            redis.call('ZREM', KEYS[2], commandId)
            return 'DUPLICATE_ACK'
            """, String.class);

    private static final RedisScript<String> TIMEOUT_STATE_SCRIPT = new DefaultRedisScript<>("""
            local status = redis.call('HGET', KEYS[1], 'status')
            if status ~= 'PENDING' then
              return '0'
            end
            redis.call('HSET', KEYS[1], 'status', 'TIMEOUT', 'success', '0', 'updatedAtMs', ARGV[2])
            redis.call('EXPIRE', KEYS[1], ARGV[3])
            redis.call('ZREM', KEYS[2], ARGV[1])
            local sessionId = redis.call('HGET', KEYS[1], 'sessionId')
            return '1|' .. (sessionId or '')
            """, String.class);

    private final Map<String, PendingCommand> pending = new ConcurrentHashMap<>();
    private final Map<String, CommandStatus> recent = new ConcurrentHashMap<>();
    /**
     * WA-062 残留收口（2026-11-30）：ZREM 抢占成功、回补（ZADD）也失败时的本地兜底——
     * 成员已不在 zset、状态仍 PENDING，没有这张表命令就永久丢失（超时不回调）。
     * 每轮扫描开头 drain 重试；JVM 崩溃时表内条目随进程丢失（残窗=崩溃概率，有界 500 条封顶）。
     */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lostClaims = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int LOST_CLAIMS_MAX = 500;
    private final DeviceMqttMetrics metrics;
    private final StringRedisTemplate redis;
    private final TradeServiceClient tradeServiceClient;
    private final boolean localFallbackAllowed;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "device-command-timeout");
        t.setDaemon(true);
        return t;
    });

    /**
     * 超时通知专用线程池（R19-18）。
     *
     * <p>原实现用 {@code CompletableFuture.runAsync} 的 <b>commonPool</b>：它同时供并行流使用，
     * 且并行度 = CPU-1。命令超时是「突发批量」场景（一次 MQTT 抖动可同时过期上千条），
     * 上千个 HTTP 回调会把 commonPool 占满，连带拖慢同一 JVM 内所有并行流，而且队列无界
     * ⇒ 堆积到 OOM 之前没有任何信号。
     *
     * <p>这里换成有界池：core=1 / max=2 / 队列 256，拒绝策略 CallerRuns（压回调度线程，
     * 形成背压而不丢通知）。丢通知的代价是「会话靠 trade 侧兜底清扫才置失败」，
     * 比 OOM 更可接受的是排队，但比静默丢弃更可接受的是慢一点。
     */
    private final ExecutorService notifier = new ThreadPoolExecutor(
            1, 2, 60L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256),
            r -> {
                Thread t = new Thread(r, "device-cmd-notify");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.CallerRunsPolicy());

    /** 本地模式（单元测试 / 无 Redis 环境）。 */
    public DeviceCommandTracker(DeviceMqttMetrics metrics) {
        this(metrics, null, null);
    }

    /** 兼容构造（无开门超时回调）。 */
    DeviceCommandTracker(DeviceMqttMetrics metrics, StringRedisTemplate redis) {
        this(metrics, redis, null);
    }

    DeviceCommandTracker(DeviceMqttMetrics metrics, StringRedisTemplate redis,
                         TradeServiceClient tradeServiceClient) {
        this(metrics, redis, tradeServiceClient, true);
    }

    /** Redis 模式：命令状态跨实例共享；生产/预发禁止本地回退。 */
    @Autowired
    public DeviceCommandTracker(DeviceMqttMetrics metrics, StringRedisTemplate redis,
                                TradeServiceClient tradeServiceClient, Environment environment) {
        this(metrics, redis, tradeServiceClient, !isStrictProfile(environment),
                resolveAckTimeoutMs(environment));
    }

    DeviceCommandTracker(DeviceMqttMetrics metrics, StringRedisTemplate redis,
                         TradeServiceClient tradeServiceClient, boolean localFallbackAllowed) {
        this(metrics, redis, tradeServiceClient, localFallbackAllowed,
                SessionTimeouts.WATCHDOG_OPEN_TIMEOUT_MS_FLOOR);
    }

    DeviceCommandTracker(DeviceMqttMetrics metrics, StringRedisTemplate redis,
                         TradeServiceClient tradeServiceClient, boolean localFallbackAllowed,
                         long ackTimeoutMs) {
        this.metrics = metrics;
        this.redis = redis;
        this.tradeServiceClient = tradeServiceClient;
        this.localFallbackAllowed = localFallbackAllowed;
        this.ackTimeoutMs = ackTimeoutMs;
        executor.scheduleWithFixedDelay(this::expireCommands, 5, 5, TimeUnit.SECONDS);
    }

    /**
     * ACK 判死阈值解析 + 地板断言。
     *
     * <p>🔴 2026-12-12：原硬编码 15s 早于 trade 的 60s 会话过期窗口 45s，且超时走
     * {@code openDoorFailed} ⇒ 会话置 FAILED（兜账 v2 只救 CANCELLED）⇒ 弱网真开门被误杀成资损。
     * 现与将邑 watchdog 同口径：默认取 {@link SessionTimeouts#WATCHDOG_OPEN_TIMEOUT_MS_FLOOR}（70s），
     * 可由 {@code aicabinet.device.ack-timeout-ms} 覆盖；低于地板在构造期直接失败（启动失败优于静默资损）。
     */
    private static long resolveAckTimeoutMs(Environment environment) {
        long configured = environment.getProperty("aicabinet.device.ack-timeout-ms", Long.class,
                SessionTimeouts.WATCHDOG_OPEN_TIMEOUT_MS_FLOOR);
        if (configured < SessionTimeouts.WATCHDOG_OPEN_TIMEOUT_MS_FLOOR) {
            throw new IllegalStateException("aicabinet.device.ack-timeout-ms=" + configured
                    + " 低于地板 " + SessionTimeouts.WATCHDOG_OPEN_TIMEOUT_MS_FLOOR + "ms：会先于 trade 的 "
                    + SessionTimeouts.TRADE_OPENING_EXPIRE_SECONDS
                    + "s 会话过期处置生效，弱网真开门会被误判 FAILED（兜账只救 CANCELLED）");
        }
        return configured;
    }

    private static boolean isStrictProfile(Environment environment) {
        for (String profile : environment.getActiveProfiles()) {
            if ("prod".equalsIgnoreCase(profile) || "staging".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return false;
    }

    /** 开门 session claim 结果：claimed=true 本次抢到可下发；false 且 commandId 非空
     *  = 同 session 已有 claim；commandId 空 = 同 session 已绑其它设备，冲突。
     *  U-D11：publishStarted=false 表示既有 claim 尚未成功发布（首次发布抛错未封），
     *  重试须以同一 commandId 补发；true（PUBLISHING/PUBLISHED）只回既有 commandId。 */
    public record OpenDoorClaim(boolean claimed, String commandId, boolean publishStarted) {
        /** 存量构造形态：默认已发布（不补发），与旧语义一致。 */
        public OpenDoorClaim(boolean claimed, String commandId) {
            this(claimed, commandId, true);
        }
    }

    private static final RedisScript<String> CLAIM_OPEN_DOOR_SCRIPT = new DefaultRedisScript<>("""
            local existing = redis.call('GET', KEYS[1])
            if existing then
              return 'EXISTING|' .. existing
            end
            redis.call('SET', KEYS[1], ARGV[1] .. '|' .. ARGV[2] .. '|CLAIMED', 'PX', ARGV[3])
            return 'CLAIMED|' .. ARGV[1]
            """, String.class);

    private static final RedisScript<Long> OPEN_DOOR_CLAIM_TRANSITION_SCRIPT =
            new DefaultRedisScript<>("""
                    local existing = redis.call('GET', KEYS[1])
                    if not existing then return 0 end
                    local prefix = ARGV[1] .. '|'
                    if string.sub(existing, 1, #prefix) ~= prefix then return 0 end
                    local state = string.match(existing, '|([^|]*)$')
                    if ARGV[2] == 'RELEASE' then
                      if state ~= 'CLAIMED' then return 0 end
                      return redis.call('DEL', KEYS[1])
                    end
                    -- U-D11 三态：CLAIMED --BEGIN--> PUBLISHING --PUBLISHED--> PUBLISHED
                    -- PUBLISHING --REVERT（发布抛错）--> CLAIMED，重试可同 commandId 补发
                    local nextState = nil
                    if ARGV[2] == 'BEGIN' and state == 'CLAIMED' then nextState = 'PUBLISHING' end
                    if ARGV[2] == 'REVERT' and state == 'PUBLISHING' then nextState = 'CLAIMED' end
                    if ARGV[2] == 'PUBLISHED' and state ~= 'PUBLISHED' then nextState = 'PUBLISHED' end
                    if not nextState then return 0 end
                    local ttl = redis.call('PTTL', KEYS[1])
                    local deviceId = string.match(existing, '^[^|]*|([^|]*)|')
                    local value = ARGV[1] .. '|' .. (deviceId or '') .. '|' .. nextState
                    if ttl and ttl > 0 then
                      redis.call('SET', KEYS[1], value, 'PX', ttl)
                    else
                      redis.call('SET', KEYS[1], value, 'PX', ARGV[3])
                    end
                    return 1
                    """, Long.class);

    private static String openDoorClaimKey(String sessionId) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sessionId.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return OPEN_DOOR_CLAIM_PREFIX + java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * 以 sessionId 为幂等键抢占开门下发权（第10轮批次2）：trade HTTP 响应丢失
     * 重试时同 session 只下发一条 OPEN_DOOR，重复请求返回首次 commandId。
     * 严格模式 Redis 不可用即抛错拒绝下发（无 claim 不开门，同 recordPublished 口径）。
     */
    public OpenDoorClaim claimOpenDoor(String sessionId, String deviceId, String commandId) {
        String key = openDoorClaimKey(sessionId);
        if (redis == null && !localFallbackAllowed) {
            throw new IllegalStateException("redis command store not configured");
        }
        if (redis != null) {
            try {
                String result = redis.execute(CLAIM_OPEN_DOOR_SCRIPT, List.of(key),
                        commandId, nz(deviceId),
                        String.valueOf(OPEN_DOOR_CLAIM_TTL_SECONDS * 1000L));
                return parseOpenDoorClaim(result, deviceId, commandId);
            } catch (Exception e) {
                if (!localFallbackAllowed) {
                    throw new IllegalStateException("redis open-door claim unavailable", e);
                }
                log.warn("redis open-door claim failed, fallback local: {}", e.toString());
            }
        }
        long now = System.currentTimeMillis();
        String value = commandId + "|" + nz(deviceId) + "|CLAIMED|"
                + (now + OPEN_DOOR_CLAIM_TTL_SECONDS * 1000L);
        while (true) {
            String existing = localOpenDoorClaims.putIfAbsent(key, value);
            if (existing == null) {
                return new OpenDoorClaim(true, commandId, false);
            }
            String[] parts = existing.split("\\|", -1);
            long expireAt = parts.length > 3 ? parseLongOrZero(parts[3]) : 0L;
            if (expireAt <= now && localOpenDoorClaims.replace(key, existing, value)) {
                return new OpenDoorClaim(true, commandId, false);
            }
            if (expireAt > now) {
                return parseOpenDoorClaim("EXISTING|" + existing, deviceId, commandId);
            }
        }
    }

    private OpenDoorClaim parseOpenDoorClaim(String result, String deviceId, String commandId) {
        if (result == null || result.isBlank()) {
            throw new IllegalStateException("redis open-door claim returned empty");
        }
        if (result.startsWith("CLAIMED|")) {
            return new OpenDoorClaim(true, commandId, false);
        }
        // EXISTING|commandId|deviceId|state[|expireAtMs]
        String[] parts = result.split("\\|", -1);
        if (parts.length >= 3 && nz(deviceId).equals(parts[2])) {
            boolean publishStarted = parts.length < 4 || !"CLAIMED".equals(parts[3]);
            log.info("open-door duplicate session claim existing commandId={} publishStarted={}",
                    parts[1], publishStarted);
            return new OpenDoorClaim(false, parts[1], publishStarted);
        }
        log.warn("open-door session claim conflict existingDevice={} callerDevice={}",
                parts.length >= 3 ? parts[2] : null, deviceId);
        return new OpenDoorClaim(false, null);
    }

    private static long parseLongOrZero(String value) {
        try {
            return Long.parseLong(value);
        } catch (Exception e) {
            return 0L;
        }
    }

    /** U-D11：发布成功才封 PUBLISHED，后续重试只回既有 commandId。 */
    public void markOpenDoorPublished(String sessionId, String commandId) {
        transitionOpenDoorClaim(sessionId, commandId, "PUBLISHED");
    }

    /** U-D11：CLAIMED→PUBLISHING 原子抢发布权；false=已有发布在途/已发布，不得补发。 */
    public boolean tryBeginOpenDoorPublish(String sessionId, String commandId) {
        return transitionOpenDoorClaim(sessionId, commandId, "BEGIN");
    }

    /** U-D11：发布抛错 PUBLISHING→CLAIMED 解封，重试以同一 commandId 补发。 */
    public void revertOpenDoorPublish(String sessionId, String commandId) {
        transitionOpenDoorClaim(sessionId, commandId, "REVERT");
    }

    /** 发布前失败（登记失败）释放 claim，允许 trade 重试真正下发。仅 CLAIMED 可释放。 */
    public void releaseOpenDoorClaim(String sessionId, String commandId) {
        transitionOpenDoorClaim(sessionId, commandId, "RELEASE");
    }

    private boolean transitionOpenDoorClaim(String sessionId, String commandId, String action) {
        if (sessionId == null || sessionId.isBlank() || commandId == null) {
            return false;
        }
        String key = openDoorClaimKey(sessionId);
        if (redis != null) {
            try {
                Long result = redis.execute(OPEN_DOOR_CLAIM_TRANSITION_SCRIPT, List.of(key),
                        commandId, action,
                        String.valueOf(OPEN_DOOR_CLAIM_TTL_SECONDS * 1000L));
                return result != null && result > 0;
            } catch (Exception e) {
                if (!localFallbackAllowed) {
                    // claim 仍在 Redis 且 TTL 有界：转态失败至多让重试回既有 commandId
                    // 或等 TTL，不双发；只告警不掩盖发布结果。
                    log.warn("open-door claim transition failed action={}: {}", action, e.toString());
                    return false;
                }
                log.warn("redis open-door claim transition failed, fallback local: {}", e.toString());
            }
        }
        boolean[] transitioned = {false};
        localOpenDoorClaims.computeIfPresent(key, (k, existing) -> {
            if (!existing.startsWith(commandId + "|")) {
                return existing;
            }
            String next = switch (action) {
                case "RELEASE" -> existing.contains("|CLAIMED|") ? null : existing;
                case "BEGIN" -> existing.replace("|CLAIMED|", "|PUBLISHING|");
                case "REVERT" -> existing.replace("|PUBLISHING|", "|CLAIMED|");
                default -> existing.replace("|CLAIMED|", "|PUBLISHED|")
                        .replace("|PUBLISHING|", "|PUBLISHED|");
            };
            transitioned[0] = next == null || !next.equals(existing);
            return next;
        });
        return transitioned[0];
    }

    public void recordPublished(String commandId, String deviceId, String sessionId) {
        long now = Instant.now().toEpochMilli();
        CommandStatus status = new CommandStatus(commandId, deviceId, sessionId, STATUS_PENDING, null, now, null);
        if (redis == null && !localFallbackAllowed) {
            throw new IllegalStateException("redis command store not configured");
        }
        if (redis != null) {
            try {
                writeStatus(status);
                metrics.recordCommandPublished();
                return;
            } catch (Exception e) {
                if (!localFallbackAllowed) {
                    throw new IllegalStateException("redis command publish unavailable", e);
                }
                log.warn("redis command publish failed, fallback local: {}", e.toString());
            }
        }
        pending.put(commandId, new PendingCommand(deviceId, sessionId, now));
        recent.put(commandId, status);
        trimRecent();
        metrics.recordCommandPublished();
    }

    public void recordAck(String commandId, boolean success) {
        recordAck(commandId, success, null);
    }

    /**
     * H55：带来源设备校验的 ACK。expectedDeviceId 来自 ACK topic（cabinet/{deviceId}/evt），
     * 与命令登记的 deviceId 不一致时 warn + 忽略（返回 false），命令保持 PENDING。
     */
    public boolean recordAck(String commandId, boolean success, String expectedDeviceId) {
        return recordAck(commandId, success, expectedDeviceId, null);
    }

    /** U-D4：ackSessionId 为 ACK 报文自带 sessionId（可空）；迟到 ACK 通知前须与登记一致。 */
    public boolean recordAck(String commandId, boolean success, String expectedDeviceId,
                             String ackSessionId) {
        // commandId 是设备可控串，会被原样拼进 Redis key；未知 commandId 的 ACK 也会 HSET+EXPIRE
        // （见 ACK_STATE_SCRIPT 的 `if not status` 分支）⇒ 不合白名单的 ACK 一律不落 Redis。
        if (!SafeKeyParts.isSafe(commandId)) {
            log.warn("device ACK dropped: unsafe commandId len={}",
                    commandId == null ? -1 : commandId.length());
            return false;
        }
        if (redis == null && !localFallbackAllowed) {
            throw new IllegalStateException("redis command store not configured");
        }
        if (redis != null) {
            try {
                return recordAckRedis(commandId, success, expectedDeviceId, ackSessionId);
            } catch (Exception e) {
                if (!localFallbackAllowed) {
                    throw new IllegalStateException("redis command ack unavailable", e);
                }
                log.warn("redis command ack failed, fallback local: {}", e.toString());
            }
        }
        return recordAckLocal(commandId, success, expectedDeviceId, ackSessionId);
    }

    private boolean recordAckLocal(String commandId, boolean success, String expectedDeviceId,
                                   String ackSessionId) {
        PendingCommand command = pending.remove(commandId);
        if (command != null) {
            if (deviceMismatch(command.deviceId(), expectedDeviceId)) {
                pending.put(commandId, command);  // 归还：正确来源的重发 ACK 仍可被接受
                log.warn("ACK deviceId mismatch, ignored commandId={} registered={} from={}",
                        commandId, command.deviceId(), expectedDeviceId);
                return false;
            }
            recordPendingAck(commandId, command, success);
            return true;
        }
        CommandStatus existing = recent.get(commandId);
        if (existing != null && deviceMismatch(existing.deviceId(), expectedDeviceId)) {
            log.warn("ACK deviceId mismatch, ignored commandId={} registered={} from={}",
                    commandId, existing.deviceId(), expectedDeviceId);
            return false;
        }
        return handleMissingPendingAck(commandId, success, ackSessionId);
    }

    /** H55：expectedDeviceId 无法解析（null/blank/unknown）时不做校验；两者都非空才比对。 */
    private static boolean deviceMismatch(String registeredDeviceId, String expectedDeviceId) {
        if (expectedDeviceId == null || expectedDeviceId.isBlank() || "unknown".equals(expectedDeviceId)) {
            return false;
        }
        return registeredDeviceId != null && !registeredDeviceId.isBlank()
                && !registeredDeviceId.equals(expectedDeviceId);
    }

    private boolean handleMissingPendingAck(String commandId, boolean success, String ackSessionId) {
        CommandStatus existing = recent.get(commandId);
        if (existing != null && isTerminal(existing.status())) {
            recordRepeatedAck(commandId, existing, success, ackSessionId);
            return true;
        }
        // 批次B：未知 commandId 只计数告警，不落 recent（与 Redis 路径不建 hash 对齐，防洪泛放大）
        metrics.recordCommandAckUnknown();
        log.warn("received ACK for unknown commandId={} success={}", commandId, success);
        return false;
    }

    private void recordRepeatedAck(String commandId, CommandStatus existing, boolean success,
                                   String ackSessionId) {
        log.info("received repeated ACK commandId={} previousStatus={} success={}",
                commandId, existing.status(), success);
        // U-D7 终态吸收：仅 TIMEOUT 可被迟到 ACK 推进为 LATE_*（迟到信号本身有处置
        // 语义）；ACKED/FAILED/LATE_* 等终态原样保留，不被重复 ACK 覆写结论。
        if (!TIMEOUT.equals(existing.status())) {
            return;
        }
        String status = success ? LATE_ACK : LATE_FAILED_ACK;
        CommandStatus updated = new CommandStatus(commandId, existing.deviceId(),
                existing.sessionId(), status, success, existing.publishedAtMs(),
                Instant.now().toEpochMilli());
        recent.put(commandId, updated);
        trimRecent();
        if (LATE_ACK.equals(status)) {
            notifyLateAckAsync(commandId, updated, ackSessionId);
        }
    }

    private void recordPendingAck(String commandId, PendingCommand command, boolean success) {
        recent.put(commandId, new CommandStatus(commandId, command.deviceId(), command.sessionId(),
                success ? ACKED : CabinetConstants.ORDER_STATUS_FAILED, success, command.createdAtMs(),
                Instant.now().toEpochMilli()));
        trimRecent();
        if (success) {
            metrics.recordCommandAckSuccess();
        } else {
            metrics.recordCommandAckFailure();
            // 批次B：设备显式 ACK 失败即时通知 trade 置会话失败（此前只等 ACK 超时/兜底清扫，
            // 会话在 OPENING 多挂最长一个超时窗口）。与超时通知同通道同幂等口径。
            notifyOpenDoorFailedAsync(command.sessionId(), OPEN_DOOR_ACK_FAILED_REASON);
        }
        log.info("device command ACK commandId={} device={} session={} success={}",
                commandId, command.deviceId(), command.sessionId(), success);
    }

    /**
     * WA-062：过期扫描任务体的<b>顶层兜底</b>。JDK {@code scheduleWithFixedDelay} 契约是
     * 任务抛出异常后周期执行被<b>永久取消</b>——此前 prod/staging（严格模式）Redis 瞬断时
     * 本方法抛 {@code IllegalStateException}，一次抖动后命令永不过期、超时不回调 trade，
     * 且无任何恢复路径。现在任何一轮失败只记 error 日志（带根因），本轮放弃、下一轮照常；
     * 「未配置 Redis」这类配置错误同样只刷日志，不再让调度线程自杀。
     *
     * <p>包级可见与 {@link #expireCommandsRedis} 同理：供单测直接驱动一轮扫描，钉住
     * 「任务体不得向外抛」这一 JDK 契约判据。</p>
     */
    void expireCommands() {
        try {
            if (redis == null && !localFallbackAllowed) {
                throw new IllegalStateException("redis command store not configured");
            }
            if (redis != null) {
                try {
                    expireCommandsRedis();
                    return;
                } catch (Exception e) {
                    if (!localFallbackAllowed) {
                        throw new IllegalStateException("redis command expiry unavailable", e);
                    }
                    log.warn("redis command expiry failed, fallback local: {}", e.toString());
                }
            }
            expireCommandsLocal();
        } catch (RuntimeException e) {
            // 顶层兜底（WA-062）：只记日志不打断调度；下一轮自动重试。刷 error 而非 warn，
            // 严格模式下 Redis 持续不可用（命令超时不再回调 trade）必须有人看见。
            Throwable cause = e.getCause();
            log.error("device command expiry sweep failed this round, next round continues: {}{}",
                    e, cause == null ? "" : " / root cause: " + cause);
        }
    }

    private void expireCommandsLocal() {
        long now = Instant.now().toEpochMilli();
        Iterator<Map.Entry<String, PendingCommand>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PendingCommand> entry = it.next();
            PendingCommand command = entry.getValue();
            if (now - command.createdAtMs() >= ackTimeoutMs) {
                it.remove();
                expirePendingCommand(entry.getKey(), command, now);
            }
        }
    }

    /** 超时共性处理：记指标 + 置 TIMEOUT + （OPEN_DOOR）异步通知 trade。 */
    private void expirePendingCommand(String commandId, PendingCommand command, long now) {
        metrics.recordCommandAckTimeout();
        recent.put(commandId, new CommandStatus(commandId, command.deviceId(), command.sessionId(),
                TIMEOUT, false, command.createdAtMs(), now));
        trimRecent();
        log.warn("device command ACK timeout commandId={} device={} session={}",
                commandId, command.deviceId(), command.sessionId());
        notifyOpenDoorTimeoutAsync(command.sessionId());
    }

    void forceExpireForTest(String commandId) {
        PendingCommand command = pending.remove(commandId);
        if (command == null) {
            return;
        }
        expirePendingCommand(commandId, command, Instant.now().toEpochMilli());
    }

    /**
     * H54：OPEN_DOOR 是唯一携带 sessionId 的命令类型；其 ACK 超时立即异步回调 trade
     * 把会话置为失败（不等 trade 侧 90s 兜底清扫）。HTTP 失败仅 warn，不影响 tracker 状态。
     */
    private void notifyOpenDoorTimeoutAsync(String sessionId) {
        notifyOpenDoorFailedAsync(sessionId, OPEN_DOOR_ACK_TIMEOUT_REASON);
    }

    /** U-D5：通知重试次数（命令已摘除 pending，无重试则 trade 抖动即丢通知）。 */
    private static final int NOTIFY_MAX_ATTEMPTS = 4;

    private void notifyOpenDoorFailedAsync(String sessionId, String reason) {
        if (tradeServiceClient == null || sessionId == null || sessionId.isBlank()) {
            return;
        }
        notifier.execute(() -> {
            // U-D5：显式 ACK 失败/超时通知退避重试；耗尽回落运营告警，信号不静默丢。
            Exception last = null;
            for (int attempt = 1; attempt <= NOTIFY_MAX_ATTEMPTS; attempt++) {
                try {
                    tradeServiceClient.openDoorFailed(sessionId, reason);
                    return;
                } catch (Exception e) {
                    last = e;
                    log.warn("notify open-door failed attempt={}/{} session={} reason={}: {}",
                            attempt, NOTIFY_MAX_ATTEMPTS, sessionId, reason, e.toString());
                    if (!sleepBeforeRetry(attempt)) {
                        break;
                    }
                }
            }
            log.error("notify open-door failed exhausted session={} reason={}", sessionId, reason, last);
            try {
                tradeServiceClient.notifyOpsAlert("DEVICE_OPEN_DOOR_FAILED_NOTIFY_EXHAUSTED",
                        "开门失败通知 trade 重试耗尽需人工对账 sessionId=" + sessionId
                                + " reason=" + reason, "");
            } catch (Exception alertError) {
                log.warn("notify open-door-failed alert failed session={}: {}",
                        sessionId, alertError.toString());
            }
        });
    }

    /** 退避 200/400/800ms；被中断返回 false 停止重试。 */
    private static boolean sleepBeforeRetry(int attempt) {
        if (attempt >= NOTIFY_MAX_ATTEMPTS) {
            return false;
        }
        try {
            Thread.sleep(200L << (attempt - 1));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 迟到成功 ACK 处置（2026-12-24 拍板）：命令已判 TIMEOUT 并通知 trade 置失败，
     * 设备却迟到回成功——门可能已物理打开。转 trade 争议单人工处置（不自动复活/补扣）；
     * 转争议调用失败时回落运营告警，信号不丢。
     */
    private void notifyLateAckAsync(String commandId, CommandStatus existing, String ackSessionId) {
        // U-D4：仅登记 session 非空、且 ACK 自带 sessionId（若有）与登记一致才通知。
        // 无 session 命令（调温/运维）迟到 ACK 此前以 null session 调 trade 转争议，
        // 必然失败再回落运营告警 = 虚假告警；session 不符同理不通知。
        if (existing.sessionId() == null || existing.sessionId().isBlank()
                || (ackSessionId != null && !ackSessionId.isBlank()
                        && !ackSessionId.equals(existing.sessionId()))) {
            log.info("late ACK without matching session, no dispute notify commandId={} device={} session={} ackSession={}",
                    commandId, existing.deviceId(), existing.sessionId(), ackSessionId);
            return;
        }
        log.warn("late ACK success after timeout commandId={} device={} session={} — needs manual reconciliation",
                commandId, existing.deviceId(), existing.sessionId());
        if (tradeServiceClient == null) {
            return;
        }
        notifier.execute(() -> {
            Exception last = null;
            for (int attempt = 1; attempt <= NOTIFY_MAX_ATTEMPTS; attempt++) {
                try {
                    tradeServiceClient.lateAck(existing.sessionId(), commandId, existing.deviceId());
                    return;
                } catch (Exception e) {
                    last = e;
                    if (!sleepBeforeRetry(attempt)) {
                        break;
                    }
                }
            }
            {
                Exception e = last;
                log.warn("notify late-ack dispute failed commandId={}: {}, fallback ops alert",
                        commandId, String.valueOf(e));
                try {
                    tradeServiceClient.notifyOpsAlert("DEVICE_LATE_ACK",
                            "开门指令超时判死后收到迟到成功ACK，转争议失败需人工对账 commandId=" + commandId
                                    + " sessionId=" + existing.sessionId(),
                            existing.deviceId());
                } catch (Exception alertError) {
                    log.warn("notify late-ack alert failed commandId={}: {}",
                            commandId, alertError.toString());
                }
            }
        });
    }

    public CommandStatus getStatus(String commandId) {
        if (redis == null && !localFallbackAllowed) {
            throw new IllegalStateException("redis command store not configured");
        }
        if (redis != null) {
            try {
                CommandStatus status = readStatus(commandId);
                if (status != null) {
                    return status;
                }
            } catch (Exception e) {
                log.warn("redis command status read failed, fallback local: {}", e.toString());
            }
        }
        CommandStatus status = recent.get(commandId);
        if (status != null) {
            return status;
        }
        PendingCommand command = pending.get(commandId);
        if (command == null) {
            return null;
        }
        return new CommandStatus(commandId, command.deviceId(), command.sessionId(),
                STATUS_PENDING, null, command.createdAtMs(), null);
    }

    private void trimRecent() {
        if (recent.size() <= MAX_RECENT_COMMANDS) {
            return;
        }
        recent.entrySet().stream()
                .sorted(Map.Entry.comparingByValue((a, b) ->
                        Long.compare(nullToZero(a.updatedAtMs()), nullToZero(b.updatedAtMs()))))
                .limit((long) recent.size() - MAX_RECENT_COMMANDS)
                .map(Map.Entry::getKey)
                .toList()
                .forEach(recent::remove);
    }

    private static long nullToZero(Long value) {
        return value != null ? value : 0L;
    }

    private static boolean isTerminal(String status) {
        return ACKED.equals(status)
                || CabinetConstants.ORDER_STATUS_FAILED.equals(status)
                || TIMEOUT.equals(status)
                || DUPLICATE_ACK.equals(status)
                || LATE_ACK.equals(status)
                || LATE_FAILED_ACK.equals(status);
    }

    private boolean recordAckRedis(String commandId, boolean success, String expectedDeviceId,
                                   String ackSessionId) {
        long now = Instant.now().toEpochMilli();
        String nextStatus = redis.execute(ACK_STATE_SCRIPT,
                List.of(KEY_PREFIX + commandId, PENDING_ZSET),
                nz(expectedDeviceId), success ? "1" : "0", String.valueOf(now), commandId,
                String.valueOf(KEY_TTL_SECONDS));
        if (nextStatus == null) {
            throw new IllegalStateException("redis command ack state unconfirmed");
        }
        if ("MISMATCH".equals(nextStatus)) {
            log.warn("ACK deviceId mismatch, ignored commandId={} from={}", commandId, expectedDeviceId);
            return false;
        }
        if ("UNKNOWN".equals(nextStatus)) {
            // 批次B：未知 commandId 未建 hash，只计数告警
            metrics.recordCommandAckUnknown();
            log.warn("received ACK for unknown commandId={} success={}", commandId, success);
            return false;
        }
        if (ACKED.equals(nextStatus)) {
            metrics.recordCommandAckSuccess();
        } else if (CabinetConstants.ORDER_STATUS_FAILED.equals(nextStatus)) {
            metrics.recordCommandAckFailure();
        }
        CommandStatus current = readStatus(commandId);
        if (current == null) {
            log.warn("received ACK commandId={} success={} status={}", commandId, success, nextStatus);
            return true;
        }
        if (CabinetConstants.ORDER_STATUS_FAILED.equals(nextStatus)) {
            // 批次B：显式 ACK 失败即时通知 trade（与本地路径同口径）
            notifyOpenDoorFailedAsync(current.sessionId(), OPEN_DOOR_ACK_FAILED_REASON);
        }
        if (LATE_ACK.equals(nextStatus)) {
            notifyLateAckAsync(commandId, current, ackSessionId);
        }
        if (isTerminal(nextStatus) && !ACKED.equals(nextStatus)
                && !CabinetConstants.ORDER_STATUS_FAILED.equals(nextStatus)) {
            log.info("received repeated ACK commandId={} success={} status={}",
                    commandId, success, nextStatus);
        } else {
            log.info("device command ACK commandId={} device={} session={} success={} status={}",
                    commandId, current.deviceId(), current.sessionId(), success, nextStatus);
        }
        return true;
    }

    /** 包级可见：供 `DeviceCommandTrackerTest` 直接驱动一轮扫描（调度间隔 5s 不适合做单测）。 */
    void expireCommandsRedis() {
        long now = Instant.now().toEpochMilli();
        long cutoff = now - ackTimeoutMs;
        // P3-r19-30（2026-11-12）：原来 rangeByScore 不带 limit，一次把**全部**到期成员拉成
        // Set<String>。正常运行到期命令很少（ACK 超时是异常路径），但 Redis 里出现积压时
        // 这个调用会变成「一次性 N 条 + N 次 ZREM + N 次 HGETALL」的同步阻塞，全压在这条
        // 5s 调度线程上：积压 1 万条 ⇒ 单轮几十秒，看门狗自己先超时。
        // 积压的来源很现实：device-service 停机一天后重启，zset 里全是过期待确认。
        // 改为分批：每轮最多 MAX_BATCHES 批、每批 BATCH 条（默认 1000 条/轮），剩余留给
        // 下轮。被抢占（ZREM 返回 0）的成员已不在 zset 里，所以下一批不会重复取到同一批，
        // 不存在「整批抢不到 ⇒ 死循环」。
        drainLostClaims(cutoff, now);
        for (int round = 0; round < EXPIRE_SCAN_MAX_BATCHES; round += 1) {
            Set<String> expiredIds = redis.opsForZSet()
                    .rangeByScore(PENDING_ZSET, 0, cutoff, 0, EXPIRE_SCAN_BATCH);
            if (expiredIds == null || expiredIds.isEmpty()) {
                return;
            }
            for (String commandId : expiredIds) {
                // R19-18：多实例（device-service 可横向扩）会各自 rangeByScore 到**同一批**到期命令，
                // 原实现「读到就读状态、写 TIMEOUT、通知 trade」⇒ 同一会话被 N 个实例重复
                // openDoorFailed。trade 侧 CAS 能挡住重复入账，但重复 HTTP + 重复告警都是噪音。
                // 这里用 ZREM 的返回值当**抢占令牌**：只有真正把成员从 zset 删掉的那个实例（返回 1）
                // 才处置；其余实例返回 0，直接跳过。处置后 writeStatus 仍会 remove，等价幂等。
                // WA-062 复核版（2026-11-29）：抢占后处理若因 Redis 瞬断失败（readStatus/writeStatus
                // 抛异常），成员必须 ZADD 回补（按原 publishedAt 评分保持到期态）——否则命令已不在
                // zset、状态仍 PENDING ⇒ 永不超时、trade 永不收到回调，瞬断窗口内静默丢命令。
                Long claimed = redis.opsForZSet().remove(PENDING_ZSET, commandId);
                if (claimed == null || claimed == 0L) {
                    continue;
                }
                CommandStatus status = null;
                try {
                    status = readStatus(commandId);
                } catch (Exception e) {
                    retainLostClaim(commandId, cutoff);
                    continue;
                }
                if (status == null) {
                    log.error("claimed command hash lost, conservative timeout without callback commandId={}", commandId);
                    try {
                        processExpiry(new CommandStatus(commandId, "", "", STATUS_PENDING, null, now, now), now);
                    } catch (Exception e) {
                        retainLostClaim(commandId, cutoff);
                    }
                    continue;
                }
                if (!STATUS_PENDING.equals(status.status())) {
                    // 已被 ACK / 已被别的实例处置过：zset 成员已摘除，无需再做任何事。
                    continue;
                }
                try {
                    processExpiry(status, now);
                } catch (Exception e) {
                    retainLostClaim(commandId, status.publishedAtMs());
                    continue;
                }
            }
            if (expiredIds.size() < EXPIRE_SCAN_BATCH) {
                return; // 本批未取满 = 已扫到尾部
            }
        }
        log.info("device command expiry scan hit per-round cap({}x{}), remaining due items deferred to next round",
                EXPIRE_SCAN_MAX_BATCHES, EXPIRE_SCAN_BATCH);
    }

    /**
     * WA-062 复核版：抢占（ZREM）成功但后续处理失败时，把成员按原到期评分回补进 zset，
     * 下一轮扫描重新处置。回补失败只 warn（Redis 已在瞬断，下一轮 rangeByScore 会再次看见——
     * 此时若 Redis 尚未恢复，该成员已被 ZREM 删除 ⇒ <b>有丢失窗口</b>——由
     * {@link #retainLostClaim} 落入本地 lostClaims 表兜底，不可只依赖「下一轮重扫」。
     *
     * @return true=回补成功；false=回补也失败（调用方须转 lostClaims）。
     */
    private boolean restoreExpiryClaim(String commandId, long publishedAtMs) {
        try {
            // Redis ZADD 返回 false 表示成员原本已存在、评分被更新，不是回补失败；
            // 只有 null/异常才无法确认成员已回到扫描面。
            Boolean added = redis.opsForZSet().add(PENDING_ZSET, commandId, publishedAtMs);
            if (added == null) {
                log.warn("device command expiry claim restore unconfirmed commandId={}", commandId);
                return false;
            }
            log.warn("device command expiry claim restored for retry commandId={} added={}", commandId, added);
            return true;
        } catch (Exception e) {
            log.warn("device command expiry claim restore failed commandId={}: {}",
                    commandId, e.toString());
            return false;
        }
    }

    /**
     * 回补失败时的本地兜底：登记进有界 lostClaims（{@link #LOST_CLAIMS_MAX} 封顶，
     * 超限丢弃最旧并 error 留痕），下一轮 {@link #drainLostClaims} 重试处置。
     */
    private void retainLostClaim(String commandId, long score) {
        if (!restoreExpiryClaim(commandId, score)) {
            if (lostClaims.size() >= LOST_CLAIMS_MAX) {
                String eldest = lostClaims.keySet().iterator().next();
                lostClaims.remove(eldest);
                log.error("lostClaims overflow, dropped eldest commandId={} (command timeout lost, needs manual check)", eldest);
            }
            lostClaims.put(commandId, score);
            log.error("device command expiry claim moved to lostClaims for local retry commandId={}", commandId);
        }
    }

    /**
     * WA-062：本地 lostClaims 只负责把命令送回 Redis 扫描面，不直接处置。
     *
     * 超时处理始终由 zset 的 ZREM 抢占链唯一授权，避免本地表与其它实例同时回调。
     * Redis 持续不可达时保留本地条目；恢复后回补成功即删除本地条目，随后本轮扫描统一处理。
     *
     *
     * <p>架构性残余：JVM 崩溃会丢失本地表，表满（500）丢弃最旧；两者均有 error 留痕。
     */
    private void drainLostClaims(long cutoff, long now) {
        if (lostClaims.isEmpty()) {
            return;
        }
        for (var it = lostClaims.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (restoreExpiryClaim(entry.getKey(), Math.min(entry.getValue(), cutoff))) {
                it.remove();
            }
        }
    }

    /** 超时处置公共尾：写 TIMEOUT 状态 + 计数 + 告警日志 + 异步回调 trade。 */
    private void processExpiry(CommandStatus status, long now) {
        String result = redis.execute(TIMEOUT_STATE_SCRIPT,
                List.of(KEY_PREFIX + status.commandId(), PENDING_ZSET),
                status.commandId(), String.valueOf(now), String.valueOf(KEY_TTL_SECONDS));
        if (result == null || !result.startsWith("1|")) {
            return;
        }
        metrics.recordCommandAckTimeout();
        log.warn("device command ACK timeout commandId={} device={} session={}",
                status.commandId(), status.deviceId(), status.sessionId());
        notifyOpenDoorTimeoutAsync(result.substring(2));
    }

    private void writeStatus(CommandStatus status) {
        String key = KEY_PREFIX + status.commandId();
        redis.opsForHash().putAll(key, Map.of(
                "commandId", status.commandId(),
                "deviceId", nz(status.deviceId()),
                "sessionId", nz(status.sessionId()),
                "status", nz(status.status()),
                "success", status.success() == null ? "" : String.valueOf(status.success()),
                "publishedAtMs", status.publishedAtMs() == null ? "" : String.valueOf(status.publishedAtMs()),
                "updatedAtMs", status.updatedAtMs() == null ? "" : String.valueOf(status.updatedAtMs())));
        redis.expire(key, Duration.ofSeconds(KEY_TTL_SECONDS));
        if (STATUS_PENDING.equals(status.status()) && status.publishedAtMs() != null) {
            redis.opsForZSet().add(PENDING_ZSET, status.commandId(), status.publishedAtMs());
        } else {
            redis.opsForZSet().remove(PENDING_ZSET, status.commandId());
        }
    }

    private CommandStatus readStatus(String commandId) {
        return readStatusByKey(KEY_PREFIX + commandId);
    }

    private CommandStatus readStatusByKey(String key) {
        Map<Object, Object> hash = redis.opsForHash().entries(key);
        if (hash.isEmpty()) {
            return null;
        }
        String commandId = (String) hash.get("commandId");
        if (commandId == null || commandId.isBlank()) {
            return null;
        }
        return new CommandStatus(
                commandId,
                nullable(hash, "deviceId"),
                nullable(hash, "sessionId"),
                nullable(hash, "status"),
                nullableBoolean(hash, "success"),
                nullableLong(hash, "publishedAtMs"),
                nullableLong(hash, "updatedAtMs"));
    }

    private static String nullable(Map<Object, Object> hash, String field) {
        String value = (String) hash.get(field);
        return value == null || value.isBlank() ? null : value;
    }

    private static Boolean nullableBoolean(Map<Object, Object> hash, String field) {
        String value = nullable(hash, field);
        return value == null ? null : Boolean.parseBoolean(value);
    }

    private static Long nullableLong(Map<Object, Object> hash, String field) {
        String value = nullable(hash, field);
        return value == null ? null : Long.parseLong(value);
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    @PreDestroy
    public void stop() {
        executor.shutdownNow();
        notifier.shutdownNow();
    }

    private record PendingCommand(String deviceId, String sessionId, long createdAtMs) {}

    public record CommandStatus(String commandId, String deviceId, String sessionId,
                                String status, Boolean success, Long publishedAtMs, Long updatedAtMs) {}
}

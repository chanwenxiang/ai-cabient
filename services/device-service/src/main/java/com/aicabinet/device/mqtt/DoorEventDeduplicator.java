package com.aicabinet.device.mqtt;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 开门事件去重：优先 Redis（多实例共享），Redis 不可用时回退本地内存去重。
 *
 * <p>M11：键的写入与检查分离——{@link #seen} 只读检查（不写键），
 * {@link #mark} 在**转发成功后**才写键。先写后转发的旧做法在 crash 窗口会丢事件
 * （键已写、事件未转发，重投被误判为重复）；失败不 mark，重投后 seen=false 可再次处理。</p>
 */
@Component
public class DoorEventDeduplicator {

    private static final Logger log = LoggerFactory.getLogger(DoorEventDeduplicator.class);
    private static final long TTL_MS = 60_000;
    private static final Duration TTL = Duration.ofMillis(TTL_MS);
    private static final String KEY_PREFIX = "aicabinet:door-dedup:";

    private final ConcurrentHashMap<String, Long> recent = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private volatile boolean redisAvailable = true;

    /** 无 Redis 环境（如单元测试）时的本地去重模式。 */
    public DoorEventDeduplicator() {
        this(null);
    }

    /** 生产环境：Spring 注入 Redis。 */
    @Autowired
    public DoorEventDeduplicator(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 只读检查该事件是否已成功转发过（不写键，crash 窗口安全）。 */
    public boolean seen(String sessionId, String doorState, String fingerprint) {
        if (sessionId == null || doorState == null) {
            return false;
        }
        String key = dedupKey(sessionId, doorState, fingerprint);
        // U-D6：本地 mark 双写兜底，Redis 故障期只落本地；恢复后只查 Redis 会漏掉
        // 本地已转发记录 → 重复转发。本地命中（TTL 内）即已见，先查本地。
        if (localSeen(key)) {
            return true;
        }
        if (redis != null) {
            try {
                Boolean exists = redis.hasKey(key);
                if (!redisAvailable) {
                    redisAvailable = true;
                    log.info("redis door-event dedup recovered");
                }
                return Boolean.TRUE.equals(exists);
            } catch (Exception e) {
                if (redisAvailable) {
                    redisAvailable = false;
                    log.warn("redis door-event dedup unavailable, fallback to local: {}", e.toString());
                }
            }
        }
        return localSeen(key);
    }

    /** 转发成功后写幂等键（M11：只处理过的事件才去重）。 */
    public void mark(String sessionId, String doorState, String fingerprint) {
        if (sessionId == null || doorState == null) {
            return;
        }
        String key = dedupKey(sessionId, doorState, fingerprint);
        if (redis != null) {
            try {
                redis.opsForValue().set(key, "1", TTL);
            } catch (Exception e) {
                log.warn("redis door-event dedup mark failed, fallback to local: {}", e.toString());
            }
        }
        long now = System.currentTimeMillis();
        recent.put(key, now);
        // 批次A：本地表是 Redis 的双写兜底，但原先只有 localSeen（Redis 故障路径）才淘汰，
        // Redis 正常时 mark 只增不减 → 堆缓慢泄漏。mark 侧按同一阈值机会式淘汰过期键，
        // 表大小由此收敛到「阈值 + 一个 TTL 窗口内的 mark 数」。
        evictExpired(now);
    }

    private static String dedupKey(String sessionId, String doorState, String fingerprint) {
        String suffix = sessionId + ":" + doorState + ":" + (fingerprint != null ? fingerprint : "");
        return KEY_PREFIX + suffix;
    }

    // ── A6：同 session+同门状态 转发滑动窗口上限 ─────────────────────────────
    // 去重键含设备可控 eventSeq（重投幂等所必需），改值即可绕过 60s 去重刷重复转发
    // （trade 侧状态机兜底，但告警噪音）。此处加第二层限流：同 (sessionId, doorState)
    // 在窗口内的**转发次数**（含不同 eventSeq）超上限即拒绝转发。阈值取 30/60s——
    // 正常开关门翻转远低于此（≥0.5 次/秒持续 1 分钟必为异常/伪造），宽松阈值不误伤。
    // 本地内存窗口（实例级）；多实例部署各自限 N，可接受（N 已远高于合法频率）。
    private static final int RATE_LIMIT_PER_WINDOW = 30;
    /** 窗口键条数超过该值即触发一次过期清理（与 recent / claimLocal 的「按阈值清理」同款）。 */
    private static final int FORWARD_WINDOWS_EVICT_THRESHOLD = 1024;

    private final ConcurrentHashMap<String, ArrayDeque<Long>> forwardWindows = new ConcurrentHashMap<>();

    /**
     * 转发前领取窗口名额：同 (sessionId, doorState) 60s 内超过 30 次返回 false
     * （调用方应丢弃该事件并 ACK，记 {@code rate_limited} 指标）。
     */
    public boolean tryAcquireForwardSlot(String sessionId, String doorState) {
        if (sessionId == null || doorState == null) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (forwardWindows.size() > FORWARD_WINDOWS_EVICT_THRESHOLD) {
            evictStaleForwardWindows(now);
        }
        ArrayDeque<Long> window = forwardWindows.computeIfAbsent(
                sessionId + ":" + doorState, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() > TTL_MS) {
                window.pollFirst();
            }
            if (window.size() >= RATE_LIMIT_PER_WINDOW) {
                return false;
            }
            window.addLast(now);
            return true;
        }
    }

    /**
     * 清掉窗口内名额已全部过期的键：这张表原先只 {@code computeIfAbsent} 插入、从不 remove，
     * 设备每换一个新 sessionId 就永久多一个键（本地堆缓慢泄漏）。
     *
     * <p>包级可见且带 {@code now} 参数：供同包测试用「未来的 now」驱动淘汰，无需真等 60s。
     *
     * @return 被清掉的键数
     */
    int evictStaleForwardWindows(long now) {
        int evicted = 0;
        Iterator<Map.Entry<String, ArrayDeque<Long>>> it = forwardWindows.entrySet().iterator();
        while (it.hasNext()) {
            ArrayDeque<Long> window = it.next().getValue();
            synchronized (window) {
                while (!window.isEmpty() && now - window.peekFirst() > TTL_MS) {
                    window.pollFirst();
                }
                if (window.isEmpty()) {
                    it.remove();
                    evicted++;
                }
            }
        }
        return evicted;
    }

    private boolean localSeen(String key) {
        long now = System.currentTimeMillis();
        evictExpired(now);
        Long previous = recent.get(key);
        return previous != null && now - previous < TTL_MS;
    }

    // ── §04#18：转发前 in-flight 抢占（堵「先看后写」的并发双转发） ─────────────────
    // 报告 §04#18（P2）：seen() 是「读」，mark() 是转发成功后的「写」，两者之间的窗口里，
    // broker 重投/双实例同时收到同一条事件时双方都 seen()=false ⇒ 同一门磁事件被转发两次。
    // 修法：转发前以 SET NX PX 抢占一个 in-flight 键（独立于「已完成」去重键），抢不到说明
    // 已有一份在途，直接 ACK 丢弃；转发结束（成功 mark 或失败）再按 token 条件释放。
    // 为什么 Crash 不会丢事件：in-flight 键带 TTL，进程崩溃后自然过期，重投仍可再次抢占并转发。
    private static final Duration INFLIGHT_TTL = Duration.ofMinutes(2);
    private static final String INFLIGHT_MARK = KEY_PREFIX + "inflight:";
    private static final RedisScript<Long> RELEASE_IF_OWNER = defaultReleaseScript();

    private static RedisScript<Long> defaultReleaseScript() {
        return new DefaultRedisScript<>(
                "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) "
                        + "else return 0 end",
                Long.class);
    }

    /** in-flight 抢占凭据：释放时必须原样带回，避免把别人的抢占删掉。 */
    public record ForwardClaim(String token) {}

    private final ConcurrentHashMap<String, String> inflightLocal = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> inflightLocalAt = new ConcurrentHashMap<>();

    /**
     * 转发前抢占 in-flight 键。返回 empty = 已有另一份投递在转发，调用方应直接 ACK 丢弃。
     *
     * <p>NULL 参数（缺 session/doorState）不参与抢占，返回一个本地 token 让调用方逻辑直通。
     */
    public java.util.Optional<ForwardClaim> tryClaimForward(String sessionId, String doorState, String fingerprint) {
        String token = java.util.UUID.randomUUID().toString();
        if (sessionId == null || doorState == null) {
            return java.util.Optional.of(new ForwardClaim(token));
        }
        String key = INFLIGHT_MARK + sessionId + ":" + doorState + ":"
                + (fingerprint != null ? fingerprint : "");
        // U-D6：Redis 故障期本地抢占的 in-flight，恢复后只查 Redis 会放行第二份。
        // 先原子抢本地（镜像），抢不到即已有在途；Redis 抢占失败再归还本地镜像。
        if (!claimLocal(key, token)) {
            return java.util.Optional.empty();
        }
        if (redis != null) {
            try {
                Boolean claimed = redis.opsForValue().setIfAbsent(key, token, INFLIGHT_TTL);
                if (!redisAvailable) {
                    redisAvailable = true;
                    log.info("redis door-event inflight recovered");
                }
                if (!Boolean.TRUE.equals(claimed)) {
                    if (inflightLocal.remove(key, token)) {
                        inflightLocalAt.remove(key);
                    }
                    return java.util.Optional.empty();
                }
                return java.util.Optional.of(new ForwardClaim(token)); 
            } catch (Exception e) {
                if (redisAvailable) {
                    redisAvailable = false;
                    log.warn("redis door-event inflight unavailable, fallback to local: {}", e.toString());
                }
            }
        }
        // 本地镜像已抢到（Redis 缺席/故障回退）：本地抢占即为凭据
        return java.util.Optional.of(new ForwardClaim(token));
    }

    /** 转发结束（成功/失败/提交被拒）释放 in-flight 抢占；token 不匹配时不动别人的键。 */
    public void releaseForward(String sessionId, String doorState, String fingerprint, ForwardClaim claim) {
        if (claim == null || sessionId == null || doorState == null) {
            return;
        }
        String key = INFLIGHT_MARK + sessionId + ":" + doorState + ":"
                + (fingerprint != null ? fingerprint : "");
        if (redis != null) {
            try {
                redis.execute(RELEASE_IF_OWNER, java.util.List.of(key), claim.token());
            } catch (Exception e) {
                log.warn("redis door-event inflight release failed: {}", e.toString());
            }
        }
        if (inflightLocal.remove(key, claim.token())) {
            inflightLocalAt.remove(key);
        }
    }

    /** U-D6：检查+写入须原子——此前两线程可同时通过 prev 检查双双抢占成功。 */
    private boolean claimLocal(String key, String token) {
        synchronized (inflightLocal) {
            return claimLocalLocked(key, token);
        }
    }

    private boolean claimLocalLocked(String key, String token) {
        long now = System.currentTimeMillis();
        Long prev = inflightLocalAt.get(key);
        if (prev != null && now - prev < INFLIGHT_TTL.toMillis()) {
            return false;
        }
        if (inflightLocal.size() > 256) {
            // 批次A：过期清理必须双表同步——原先只清 inflightLocalAt，inflightLocal 的
            // 过期 token 永不移除（同键重抢占会覆盖，但换新键即永久多一条）。
            inflightLocalAt.entrySet().removeIf(e -> {
                boolean expired = now - e.getValue() >= INFLIGHT_TTL.toMillis();
                if (expired) {
                    inflightLocal.remove(e.getKey());
                }
                return expired;
            });
        }
        inflightLocal.put(key, token);
        inflightLocalAt.put(key, now);
        return true;
    }

    private void evictExpired(long now) {
        if (recent.size() < 256) {
            return;
        }
        Iterator<Map.Entry<String, Long>> it = recent.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue() > TTL_MS) {
                it.remove();
            }
        }
    }
}

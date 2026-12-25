package com.aicabinet.jiangyi.tracker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 将邑指令/阶段追踪（CB-022，方案 §4.1/§4.5）：Redis hash（元数据）+ ZSET（超时队列）。
 *
 * <p>三组 pending（score = 登记时刻 epoch 毫秒，watchdog 按 cutoff 扫描）：</p>
 * <ul>
 *   <li>{@code open}：开门指令已下发——15s 未收到 lockStatus/doorStatus 回执 → open-failed；</li>
 *   <li>{@code close}：door-event CLOSED 已转发——300s 无识别结果 → recognize-timeout；</li>
 *   <li>{@code doing}：设备进入大模型复核——10min 无二次甄别 → recognize-timeout；</li>
 *   <li>{@code model}：模型部署已下发——10min 无回执 → push-failed；同设备 NX 标记最多一条。</li>
 * </ul>
 *
 * <p>OPEN 另按设备维护 1 分钟 TTL 的最近会话 ZSET，供空 orderNo 的维护态拒绝报文反查；
 * 不影响 ACK 出队与 watchdog 语义。</p>
 *
 * <p>hash 只存非敏感元数据（deviceId/identifier/issuedAt/status），不落会话金额。
 * 单 gateway 实例下 ZSET 扫描量极小；多实例由 watchdog 侧 Redis 锁互斥。</p>
 */
@Component
public class CommandTracker {

    private static final Logger log = LoggerFactory.getLogger(CommandTracker.class);

    private static final String KEY_OPEN = "jiangyi:cmd:open:pending";
    private static final String KEY_OPEN_RECENT_PREFIX = "jiangyi:cmd:open:recent:";
    private static final String KEY_CLOSE = "jiangyi:cmd:close:pending";
    private static final String KEY_DOING = "jiangyi:cmd:doing:pending";
    private static final String KEY_MODEL = "jiangyi:cmd:model:pending";
    private static final String KEY_MODEL_DEVICE_PREFIX = "jiangyi:cmd:model:device:";
    private static final Duration MODEL_DEVICE_TTL = Duration.ofHours(2);
    /** pending hash 的存活时长（与旧实现一致：2 小时）。 */
    private static final Duration HASH_TTL = Duration.ofHours(2);
    /** OPEN 的「最近会话」反查索引存活时长（与旧实现一致：1 分钟）。 */
    private static final Duration OPEN_RECENT_TTL = Duration.ofMinutes(1);
    private static final RedisScript<Long> REGISTER_MODEL = new DefaultRedisScript<>(
            "local ok = redis.call('set', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[5]); "
                    + "if not ok then return 0 end; "
                    + "redis.call('zadd', KEYS[2], ARGV[4], ARGV[1]); "
                    + "redis.call('hset', KEYS[3], 'deviceId', ARGV[2], 'identifier', ARGV[3], "
                    + "'issuedAt', ARGV[4], 'status', 'PENDING'); "
                    + "redis.call('expire', KEYS[3], 7200); return 1",
            Long.class);
    private static final RedisScript<Long> COMPLETE_MODEL = new DefaultRedisScript<>(
            "if redis.call('hget', KEYS[1], 'deviceId') ~= ARGV[1] then return 0 end; "
                    + "if redis.call('get', KEYS[3]) ~= ARGV[2] then return -1 end; "
                    + "redis.call('zrem', KEYS[2], ARGV[2]); "
                    + "redis.call('hset', KEYS[1], 'status', 'ACKED'); "
                    + "redis.call('del', KEYS[3]); return 1",
            Long.class);
    private static final RedisScript<Long> COMPLETE_MODEL_BY_DEVICE = new DefaultRedisScript<>(
            "local session = redis.call('get', KEYS[1]); "
                    + "if not session then return 0 end; "
                    + "local hkey = ARGV[2] .. session; "
                    + "if redis.call('hget', hkey, 'deviceId') ~= ARGV[1] then return -1 end; "
                    + "redis.call('zrem', KEYS[2], session); "
                    + "redis.call('hset', hkey, 'status', 'ACKED'); "
                    + "redis.call('del', KEYS[1]); return 1",
            Long.class);
    private static final RedisScript<Long> EVICT_MODEL = new DefaultRedisScript<>(
            "local marker = redis.call('hget', KEYS[1], 'deviceId'); "
                    + "if marker and redis.call('get', KEYS[3]) == ARGV[1] then "
                    + "redis.call('del', KEYS[3]) end; "
                    + "redis.call('zrem', KEYS[2], ARGV[1]); redis.call('del', KEYS[1]); return 1",
            Long.class);
    private static final RedisScript<Long> EVICT_OPEN_IF_PULL_FAILED_UNCHANGED = new DefaultRedisScript<>(
            "if redis.call('exists', KEYS[1]) == 0 then "
                    + "redis.call('zrem', KEYS[2], ARGV[1]); return 1 end; "
                    + "local current = redis.call('hget', KEYS[1], 'pullFailed') or 'false'; "
                    + "if current ~= ARGV[2] then return 0 end; "
                    + "redis.call('zrem', KEYS[2], ARGV[1]); "
                    + "if KEYS[3] ~= '' then redis.call('zrem', KEYS[3], ARGV[1]) end; "
                    + "redis.call('del', KEYS[1]); return 1",
            Long.class);
    private static final RedisScript<Long> REGISTER_PENDING = new DefaultRedisScript<>(
            // 报告 §04#17（P2）：register 原先对 OPEN/CLOSE/DOING 是「无脑 hset」——同一 sessionId
            // 换一台设备再登记，会把别人柜机正在等的回执记录整条覆盖（deviceId/identifier/issuedAt
            // 全被改写），原设备到点收不到回执、被覆盖方则永不出队（幽灵 pending 直到 watchdog 判超时）。
            // 这里把「读 owner → 比对 → 写」放进一段 Lua：Redis 单线程执行，两步之间没有并发窗口，
            // 因此不会出现「查的时候是我的、写的时候换人了」的交错。owner 不同 ⇒ 返回 0 拒绝登记，
            // 调用方（OpenDoorController 等）保持既有 fail-soft 语义（不登记、不抛错）。
            "local owner = redis.call('hget', KEYS[1], 'deviceId'); "
                    + "if owner and owner ~= ARGV[2] then return 0 end; "
                    + "redis.call('zadd', KEYS[2], ARGV[3], ARGV[1]); "
                    + "if KEYS[3] ~= '' then "
                    + "redis.call('zadd', KEYS[3], ARGV[3], ARGV[1]); "
                    + "redis.call('pexpire', KEYS[3], ARGV[5]); "
                    + "end; "
                    + "redis.call('hset', KEYS[1], 'deviceId', ARGV[2], 'identifier', ARGV[4], "
                    + "'issuedAt', ARGV[3], 'status', 'PENDING', 'pullFailed', 'false'); "
                    + "redis.call('pexpire', KEYS[1], ARGV[6]); return 1",
            Long.class);
    private static final String HASH_FMT = "jiangyi:cmd:%s:%s";
    private static final java.util.regex.Pattern SAFE_SESSION_KEY =
            java.util.regex.Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

    public enum Kind { OPEN, CLOSE, DOING, MODEL }

    private final StringRedisTemplate redis;

    public CommandTracker(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 登记待回执阶段；MODEL 以设备 NX 标记保证同设备最多一个 pending。
     * 非 MODEL 三类（OPEN/CLOSE/DOING）在 Redis 内原子校验 owner：同一 sessionId 已被<b>另一台设备</b>
     * 登记时返回 false，不覆盖原记录（§04#17）。
     */
    public boolean register(Kind kind, String sessionId, String deviceId, String identifier) {
        if (!isSafeSessionKey(sessionId)) {
            // AU-061：body.orderNo 固件不可信——直接 format 进 Redis key 会被注入
            // 空白/冒号/超长串污染键空间；非法字符集或超 64 字符一律不登记（trade 侧自会拒绝该订单）。
            log.warn("jiangyi tracker register SKIPPED (unsafe key) kind={} len={}",
                    kind, sessionId == null ? -1 : sessionId.length());
            return false;
        }
        if (kind == Kind.MODEL) {
            if (deviceId == null || deviceId.isBlank()) {
                log.warn("jiangyi tracker MODEL register REJECTED blank deviceId deploymentId={}", sessionId);
                return false;
            }
            String now = String.valueOf(System.currentTimeMillis());
            Long registered = redis.execute(REGISTER_MODEL,
                    List.of(modelDeviceKey(deviceId), zsetKey(kind), hashKey(kind, sessionId)),
                    sessionId, deviceId, identifier, now, String.valueOf(MODEL_DEVICE_TTL.toMillis()));
            if (registered == null || registered != 1L) {
                log.warn("jiangyi tracker MODEL register REJECTED deviceId={} deploymentId={}",
                        deviceId, sessionId);
                return false;
            }
            log.info("jiangyi tracker registered kind=MODEL sessionId={} deviceId={}", sessionId, deviceId);
            return true;
        }
        if (deviceId == null || deviceId.isBlank()) {
            // 历史实现用 Map.of 写 hash，deviceId=null 会直接 NPE（500）；这里显式 fail-soft 拒绝。
            log.warn("jiangyi tracker register REJECTED blank deviceId kind={} deploymentId={}", kind, sessionId);
            return false;
        }
        long now = System.currentTimeMillis();
        String recentKey = kind == Kind.OPEN ? openRecentKey(deviceId) : "";
        Long registered = redis.execute(REGISTER_PENDING,
                List.of(hashKey(kind, sessionId), zsetKey(kind), recentKey),
                sessionId, deviceId.trim(), String.valueOf(now),
                identifier == null ? "" : identifier,
                String.valueOf(OPEN_RECENT_TTL.toMillis()),
                String.valueOf(HASH_TTL.toMillis()));
        if (registered == null || registered != 1L) {
            // §04#17：该 sessionId 已有别的设备在等回执 ⇒ 拒绝登记，不改写、不覆盖。
            log.warn("jiangyi tracker register REJECTED kind={} sessionId={} caller={} (owned by another device)",
                    kind, sessionId, deviceId);
            return false;
        }
        log.info("jiangyi tracker registered kind={} sessionId={} deviceId={}",
                kind, sessionId, deviceId);
        return true;
    }

    /**
     * 阶段完成（回执到达）：hash 置 ACKED 并出队。
     * AU-061：仅登记时的目标设备可撤销——伪造他人 orderNo 的回执不得腰斩其兜底登记；
     * 无主 hash 一律拒绝（顺带修复 complete 在无登记时凭空建无 TTL hash 的键泄漏）。
     */
    public boolean complete(Kind kind, String sessionId, String deviceId) {
        if (!isSafeSessionKey(sessionId)) {
            log.warn("jiangyi tracker complete SKIPPED (unsafe key) kind={} len={}",
                    kind, sessionId == null ? -1 : sessionId.length());
            return false;
        }
        String hkey = hashKey(kind, sessionId);
        if (kind == Kind.MODEL) {
            if (deviceId == null || deviceId.isBlank()) {
                return false;
            }
            Long completed = redis.execute(COMPLETE_MODEL,
                    List.of(hkey, zsetKey(kind), modelDeviceKey(deviceId)), deviceId, sessionId);
            if (completed != null && completed == 1L) {
                log.info("jiangyi tracker completed kind=MODEL sessionId={}", sessionId);
                return true;
            }
            log.warn("jiangyi tracker complete REJECTED kind=MODEL sessionId={} caller={}",
                    kind, sessionId, deviceId);
            return false;
        }
        Object owner = redis.opsForHash().get(hkey, "deviceId");
        if (owner == null || !owner.toString().equals(deviceId)) {
            log.warn("jiangyi tracker complete REJECTED kind={} sessionId={} caller={} owner={}",
                    kind, sessionId, deviceId, owner);
            return false;
        }
        redis.opsForZSet().remove(zsetKey(kind), sessionId);
        redis.opsForHash().put(hkey, "status", "ACKED");
        log.info("jiangyi tracker completed kind={} sessionId={}", kind, sessionId);
        return true;
    }

    /**
     * 按设备完成待回执。MODEL 只读取设备 NX 标记指向的那一条部署，
     * 真机空 msgContent 回执因此不会误确认同设备的历史/其它部署。
     */
    public int completeByDevice(Kind kind, String deviceId) {
        if (kind == Kind.MODEL) {
            if (deviceId == null || deviceId.isBlank()) {
                return 0;
            }
            Long completed = redis.execute(COMPLETE_MODEL_BY_DEVICE,
                    List.of(modelDeviceKey(deviceId), zsetKey(kind)), deviceId, "jiangyi:cmd:model:");
            return completed != null && completed == 1L ? 1 : 0;
        }
        if (deviceId == null || deviceId.isBlank()) {
            return 0;
        }
        // P3 看门狗扫描无界：此前 due(MAX) 把全部 pending 拉回内存再逐条比对。
        // 改分批分页扫描（每批 DUE_PAGE_SIZE），先收集本设备条目再 complete——
        // complete 会删 ZSET 成员，边扫边删会让 offset 跳过条目。
        java.util.List<String> mine = new java.util.ArrayList<>();
        long offset = 0;
        while (true) {
            List<Pending> page = due(kind, Long.MAX_VALUE, offset, DUE_PAGE_SIZE);
            if (page.isEmpty()) {
                break;
            }
            for (Pending p : page) {
                if (deviceId.equals(p.deviceId())) {
                    mine.add(p.sessionId());
                }
            }
            if (page.size() < DUE_PAGE_SIZE) {
                break;
            }
            offset += page.size();
        }
        int done = 0;
        for (String sessionId : mine) {
            if (complete(kind, sessionId, deviceId)) {
                done++;
            }
        }
        return done;
    }

    /**
     * 取设备最近一次开门会话，用于 orderNo 为空的「正在使用中/维护态」报文关联。
     * 只认 lookback 内的登记，避免迟到报文误杀后来新开的会话。
     */
    public Optional<RecentOpen> recentOpen(String deviceId, long lookbackMs) {
        if (deviceId == null || deviceId.isBlank() || lookbackMs <= 0) {
            return Optional.empty();
        }
        long now = System.currentTimeMillis();
        long cutoff = now - lookbackMs;
        Set<ZSetOperations.TypedTuple<String>> hits =
                redis.opsForZSet().reverseRangeByScoreWithScores(
                        openRecentKey(deviceId), (double) cutoff, (double) now, 0L, 1L);
        if (hits == null || hits.isEmpty()) {
            return Optional.empty();
        }
        ZSetOperations.TypedTuple<String> hit = hits.iterator().next();
        String sessionId = hit.getValue();
        if (sessionId == null || !isSafeSessionKey(sessionId)) {
            return Optional.empty();
        }
        Map<Object, Object> meta = redis.opsForHash().entries(hashKey(Kind.OPEN, sessionId));
        if (meta == null) {
            return Optional.empty();
        }
        Object owner = meta.get("deviceId");
        if (owner != null && deviceId.equals(owner.toString())) {
            return Optional.of(new RecentOpen(sessionId,
                    hit.getScore() == null ? 0L : hit.getScore().longValue()));
        }
        return Optional.empty();
    }

    public void markPullFailed(Kind kind, String sessionId) {
        if (kind != Kind.OPEN || !isSafeSessionKey(sessionId)) {
            return;
        }
        String hkey = hashKey(kind, sessionId);
        if (redis.opsForHash().get(hkey, "deviceId") == null) {
            return;
        }
        redis.opsForHash().put(hkey, "pullFailed", "true");
    }

    /** due 单批上限：watchdog 每 10s 一轮，积压再多也分轮处置，不一次全拉。 */
    public static final int DUE_PAGE_SIZE = 200;

    /**
     * 取登记早于 cutoff 的超时会话（watchdog 扫描用），按登记时刻升序分页。
     * P3：此前 rangeByScore 无 limit，积压/被刷时一轮把全部 pending + 逐条 hash
     * 拉回内存，且处置循环串行调 trade 会长时间占住 watchdog 锁（30s 租约）。
     * limit<=0 视为不取（fail-safe，不回退无界）。
     */
    public List<Pending> due(Kind kind, long cutoffEpochMs, long offset, long limit) {
        if (limit <= 0) {
            return List.of();
        }
        Set<ZSetOperations.TypedTuple<String>> hits =
                redis.opsForZSet().rangeByScoreWithScores(zsetKey(kind),
                        Double.NEGATIVE_INFINITY, cutoffEpochMs, Math.max(0, offset), limit);
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        return hits.stream()
                .map(t -> {
                    String sessionId = t.getValue();
                    Map<Object, Object> meta = redis.opsForHash().entries(hashKey(kind, sessionId));
                    return new Pending(sessionId,
                            meta.get("deviceId") == null ? null : meta.get("deviceId").toString(),
                            meta.get("identifier") == null ? null : meta.get("identifier").toString(),
                            t.getScore() == null ? 0L : t.getScore().longValue(),
                            "true".equals(String.valueOf(meta.get("pullFailed"))));
                })
                .toList();
    }

    /** OPEN 出队前确认本次 watchdog 使用的 pullFailed 未被设备上报改写；变化则保留待下轮重试。 */
    public boolean evictOpenIfPullFailedUnchanged(String sessionId, boolean expectedPullFailed) {
        if (!isSafeSessionKey(sessionId)) {
            return false;
        }
        String hkey = hashKey(Kind.OPEN, sessionId);
        Object owner = redis.opsForHash().get(hkey, "deviceId");
        String recentKey = owner == null || owner.toString().isBlank()
                ? "" : openRecentKey(owner.toString());
        Long evicted = redis.execute(EVICT_OPEN_IF_PULL_FAILED_UNCHANGED,
                List.of(hkey, KEY_OPEN, recentKey), sessionId, Boolean.toString(expectedPullFailed));
        return evicted != null && evicted == 1L;
    }

    /** 出队并清理（处置完成后调用，防重复处置）。 */
    public void evict(Kind kind, String sessionId) {
        if (kind == Kind.MODEL && isSafeSessionKey(sessionId)) {
            Object owner = redis.opsForHash().get(hashKey(kind, sessionId), "deviceId");
            if (owner != null && !owner.toString().isBlank()) {
                redis.execute(EVICT_MODEL,
                        List.of(hashKey(kind, sessionId), zsetKey(kind), modelDeviceKey(owner.toString())),
                        sessionId);
                return;
            }
        }
        redis.opsForZSet().remove(zsetKey(kind), sessionId);
        if (kind == Kind.OPEN) {
            Object owner = redis.opsForHash().get(hashKey(kind, sessionId), "deviceId");
            if (owner != null && !owner.toString().isBlank()) {
                redis.opsForZSet().remove(openRecentKey(owner.toString()), sessionId);
            }
        }
        redis.delete(hashKey(kind, sessionId));
    }

    static String modelDeviceKey(String deviceId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(deviceId.trim().getBytes(StandardCharsets.UTF_8));
            return KEY_MODEL_DEVICE_PREFIX + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String openRecentKey(String deviceId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(deviceId.trim().getBytes(StandardCharsets.UTF_8));
            return KEY_OPEN_RECENT_PREFIX + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String zsetKey(Kind kind) {
        return switch (kind) {
            case OPEN -> KEY_OPEN;
            case CLOSE -> KEY_CLOSE;
            case DOING -> KEY_DOING;
            case MODEL -> KEY_MODEL;
        };
    }

    private static String hashKey(Kind kind, String sessionId) {
        return (HASH_FMT.formatted(kind.name().toLowerCase(), sessionId));
    }

    /** AU-061：sessionId 进 Redis key 前的字符集/长度约束（我方 sessionId=BizIds 纯数字，留余量兼容）。 */
    private static boolean isSafeSessionKey(String sessionId) {
        return sessionId != null && SAFE_SESSION_KEY.matcher(sessionId).matches();
    }

    /** 超时会话条目。 */
    public record Pending(String sessionId, String deviceId, String identifier, long issuedAtMs,
                          boolean pullFailed) {}

    /** 最近开门条目：供无 orderNo 的维护态拒绝报文反查会话。 */
    public record RecentOpen(String sessionId, long issuedAtMs) {}
}

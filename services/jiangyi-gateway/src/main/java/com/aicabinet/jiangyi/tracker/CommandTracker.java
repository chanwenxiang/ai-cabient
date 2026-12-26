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
            // 第10轮批次2：已 ACKED 的部署不得被同 id 重登记复活；同设备同部署
            // 重复登记（响应丢失重试）返回 2=EXISTING（第16轮：调用方据此不重发帧）
            // 且不刷新 issuedAt/不重排队；1=NEW 才是首次登记。
            "local st = redis.call('hget', KEYS[3], 'status'); "
                    + "if st == 'ACKED' then return 0 end; "
                    + "if st == 'PENDING' and redis.call('hget', KEYS[3], 'deviceId') == ARGV[2] "
                    + "and redis.call('get', KEYS[1]) == ARGV[1] then return 2 end; "
                    + "local ok = redis.call('set', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[5]); "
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
    /** EVICT_MODEL owner 守卫（第16轮）：ARGV[2] 非空且与登记 owner 不符 ⇒ 返回 0 不删，
     * 防一台设备/一次误重试腰斩另一台设备的部署追踪；ARGV[2] 空=内部可信清理（watchdog）。 */
    private static final RedisScript<Long> EVICT_MODEL = new DefaultRedisScript<>(
            "local marker = redis.call('hget', KEYS[1], 'deviceId'); "
                    + "if marker and ARGV[2] ~= '' and marker ~= ARGV[2] then return 0 end; "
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
                    // 第10轮批次2：终态吸收——已 ACKED 同 session 重登记不得复活为
                    // PENDING（迟到重试会让 watchdog 对已完成会话再判超时）；同 owner
                    // PENDING 重登记返回 2=EXISTING（第16轮：开门调用方据此不重发帧），
                    // 不刷新 issuedAt、不清 pullFailed；1=NEW。
                    + "local st = redis.call('hget', KEYS[1], 'status'); "
                    + "if st == 'ACKED' then return 0 end; "
                    + "if st == 'PENDING' and owner == ARGV[2] then return 2 end; "
                    + "redis.call('zadd', KEYS[2], ARGV[3], ARGV[1]); "
                    + "if KEYS[3] ~= '' then "
                    + "redis.call('zadd', KEYS[3], ARGV[3], ARGV[1]); "
                    + "redis.call('pexpire', KEYS[3], ARGV[5]); "
                    + "end; "
                    + "redis.call('hset', KEYS[1], 'deviceId', ARGV[2], 'identifier', ARGV[4], "
                    + "'issuedAt', ARGV[3], 'status', 'PENDING', 'pullFailed', 'false'); "
                    + "redis.call('pexpire', KEYS[1], ARGV[6]); return 1",
            Long.class);
    /** complete 原子化（第10轮批次2）：owner 校验+出队+置 ACKED 一段 Lua，
     * 消除 check-then-act 下 evict/register 交错把新登记腰斩或建无主 hash。
     * 第16轮：已 ACKED 的重复回执返回 2（终态吸收），不再冒充首次完成——
     * 此前重复 *Sure 与首次同为 true，日志/调用方无从区分重放。 */
    private static final RedisScript<Long> COMPLETE_PENDING = new DefaultRedisScript<>(
            "if redis.call('hget', KEYS[1], 'deviceId') ~= ARGV[2] then return 0 end; "
                    + "if redis.call('hget', KEYS[1], 'status') == 'ACKED' then return 2 end; "
                    + "redis.call('zrem', KEYS[2], ARGV[1]); "
                    + "redis.call('hset', KEYS[1], 'status', 'ACKED'); return 1",
            Long.class);
    /** markPullFailed 原子化：仅 owner 本人的 PENDING 可标记（第16轮补 owner 校验——
     * 此前任意已鉴权设备报他机 orderNo 拉门失败即可把他机会话标 pullFailed，
     * watchdog 随后以 pullFailed=true 误回收其救援会话）；ACKED 后迟到标记不改终态。 */
    private static final RedisScript<Long> MARK_PULL_FAILED = new DefaultRedisScript<>(
            "if redis.call('hget', KEYS[1], 'deviceId') ~= ARGV[1] then return 0 end; "
                    + "if redis.call('hget', KEYS[1], 'status') ~= 'PENDING' then return 0 end; "
                    + "redis.call('hset', KEYS[1], 'pullFailed', 'true'); return 1",
            Long.class);
    /** evict 原子化：读 owner+出队+清 recent+删 hash 一段 Lua，消除半删孤儿
     * （zset 成员残留而 hash 已删，due 扫出无主条目堵队头）。KEYS[3] 为 recent
     * 全键或空串（非 OPEN/owner 未知时为空）。ARGV[2] 非空时须与 owner 一致才删
     * （第16轮：设备面上报路径传本机 deviceId，防跨机腰斩他机 watchdog 登记；
     * 空=内部可信清理 watchdog/孤儿回收）。 */
    private static final RedisScript<Long> EVICT_PENDING = new DefaultRedisScript<>(
            "local owner = redis.call('hget', KEYS[1], 'deviceId'); "
                    + "if owner and ARGV[2] ~= '' and owner ~= ARGV[2] then return 0 end; "
                    + "redis.call('zrem', KEYS[2], ARGV[1]); "
                    + "if owner and KEYS[3] ~= '' then "
                    + "redis.call('zrem', KEYS[3], ARGV[1]) end; "
                    + "redis.call('del', KEYS[1]); return 1",
            Long.class);
    private static final String HASH_FMT = "jiangyi:cmd:%s:%s";
    private static final java.util.regex.Pattern SAFE_SESSION_KEY =
            java.util.regex.Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

    public enum Kind { OPEN, CLOSE, DOING, MODEL }

    /** 登记结果三态（第16轮命令幂等）：NEW=首次登记（调用方应下发帧）；
     * EXISTING=同 owner 已有 PENDING（响应丢失/重复请求，调用方不得重发帧）；
     * REJECTED=他机占用/已 ACKED/非法键（调用方不得下发）。 */
    public enum RegisterOutcome { NEW, EXISTING, REJECTED }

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
        return registerClaim(kind, sessionId, deviceId, identifier) != RegisterOutcome.REJECTED;
    }

    /** 同 {@link #register} 但区分首次/重复登记，供下发类调用方做命令幂等（不重发帧）。 */
    public RegisterOutcome registerClaim(Kind kind, String sessionId, String deviceId,
                                         String identifier) {
        if (!isSafeSessionKey(sessionId)) {
            // AU-061：body.orderNo 固件不可信——直接 format 进 Redis key 会被注入
            // 空白/冒号/超长串污染键空间；非法字符集或超 64 字符一律不登记（trade 侧自会拒绝该订单）。
            log.warn("jiangyi tracker register SKIPPED (unsafe key) kind={} len={}",
                    kind, sessionId == null ? -1 : sessionId.length());
            return RegisterOutcome.REJECTED;
        }
        if (deviceId == null || deviceId.isBlank()) {
            log.warn("jiangyi tracker register REJECTED blank deviceId kind={} sessionId={}",
                    kind, sessionId);
            return RegisterOutcome.REJECTED;
        }
        // owner 口径统一 trim：此前 OPEN 入库 trim、complete 不 trim，带空白的
        // deviceId 登记后永远 complete 不了（watchdog 误判超时）。
        String owner = deviceId.trim();
        if (kind == Kind.MODEL) {
            String now = String.valueOf(System.currentTimeMillis());
            Long registered = redis.execute(REGISTER_MODEL,
                    List.of(modelDeviceKey(owner), zsetKey(kind), hashKey(kind, sessionId)),
                    sessionId, owner, identifier == null ? "" : identifier, now,
                    String.valueOf(MODEL_DEVICE_TTL.toMillis()));
            if (registered != null && registered == 2L) {
                log.info("jiangyi tracker MODEL register EXISTING deviceId={} deploymentId={}",
                        owner, sessionId);
                return RegisterOutcome.EXISTING;
            }
            if (registered == null || registered != 1L) {
                log.warn("jiangyi tracker MODEL register REJECTED deviceId={} deploymentId={}",
                        owner, sessionId);
                return RegisterOutcome.REJECTED;
            }
            log.info("jiangyi tracker registered kind=MODEL sessionId={} deviceId={}", sessionId, owner);
            return RegisterOutcome.NEW;
        }
        long now = System.currentTimeMillis();
        String recentKey = kind == Kind.OPEN ? openRecentKey(owner) : "";
        Long registered = redis.execute(REGISTER_PENDING,
                List.of(hashKey(kind, sessionId), zsetKey(kind), recentKey),
                sessionId, owner, String.valueOf(now),
                identifier == null ? "" : identifier,
                String.valueOf(OPEN_RECENT_TTL.toMillis()),
                String.valueOf(HASH_TTL.toMillis()));
        if (registered != null && registered == 2L) {
            log.info("jiangyi tracker register EXISTING kind={} sessionId={} deviceId={}",
                    kind, sessionId, owner);
            return RegisterOutcome.EXISTING;
        }
        if (registered == null || registered != 1L) {
            // §04#17：该 sessionId 已有别的设备在等回执/已 ACKED ⇒ 拒绝登记，不改写、不覆盖。
            log.warn("jiangyi tracker register REJECTED kind={} sessionId={} caller={} (owned by another device or acked)",
                    kind, sessionId, owner);
            return RegisterOutcome.REJECTED;
        }
        log.info("jiangyi tracker registered kind={} sessionId={} deviceId={}",
                kind, sessionId, owner);
        return RegisterOutcome.NEW;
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
        if (deviceId == null || deviceId.isBlank()) {
            log.warn("jiangyi tracker complete REJECTED kind={} sessionId={} caller={}",
                    kind, sessionId, deviceId);
            return false;
        }
        String owner = deviceId.trim();
        String hkey = hashKey(kind, sessionId);
        if (kind == Kind.MODEL) {
            Long completed = redis.execute(COMPLETE_MODEL,
                    List.of(hkey, zsetKey(kind), modelDeviceKey(owner)), owner, sessionId);
            if (completed != null && completed == 1L) {
                log.info("jiangyi tracker completed kind=MODEL sessionId={}", sessionId);
                return true;
            }
            log.warn("jiangyi tracker complete REJECTED kind=MODEL sessionId={} caller={}",
                    kind, sessionId, owner);
            return false;
        }
        Long completed = redis.execute(COMPLETE_PENDING,
                List.of(hkey, zsetKey(kind)), sessionId, owner);
        if (completed != null && completed == 2L) {
            // 重复回执（终态吸收）：不冒充首次完成，调用方据此可判重放。
            log.info("jiangyi tracker complete DUPLICATE kind={} sessionId={} deviceId={}",
                    kind, sessionId, owner);
            return false;
        }
        if (completed == null || completed != 1L) {
            log.warn("jiangyi tracker complete REJECTED kind={} sessionId={} caller={}",
                    kind, sessionId, owner);
            return false;
        }
        log.info("jiangyi tracker completed kind={} sessionId={}", kind, sessionId);
        return true;
    }

    /**
     * 按设备完成待回执。MODEL 只读取设备 NX 标记指向的那一条部署，
     * 真机空 msgContent 回执因此不会误确认同设备的历史/其它部署。
     */
    public int completeByDevice(Kind kind, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return 0;
        }
        String owner = deviceId.trim();
        if (kind == Kind.MODEL) {
            Long completed = redis.execute(COMPLETE_MODEL_BY_DEVICE,
                    List.of(modelDeviceKey(owner), zsetKey(kind)), owner, "jiangyi:cmd:model:");
            return completed != null && completed == 1L ? 1 : 0;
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
                if (owner.equals(p.deviceId())) {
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
            if (complete(kind, sessionId, owner)) {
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
                        openRecentKey(deviceId.trim()), (double) cutoff, (double) now, 0L, 1L);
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
        if (owner != null && deviceId.trim().equals(owner.toString())) {
            return Optional.of(new RecentOpen(sessionId,
                    hit.getScore() == null ? 0L : hit.getScore().longValue()));
        }
        return Optional.empty();
    }

    /** 标记拉门失败；仅登记 owner 本人可标（第16轮，防跨机误标他机会话）。 */
    public void markPullFailed(Kind kind, String sessionId, String deviceId) {
        if (kind != Kind.OPEN || !isSafeSessionKey(sessionId)
                || deviceId == null || deviceId.isBlank()) {
            return;
        }
        redis.execute(MARK_PULL_FAILED, List.of(hashKey(kind, sessionId)), deviceId.trim());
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
                            "true".equals(String.valueOf(meta.get("pullFailed"))),
                            meta.get("status") == null ? null : meta.get("status").toString());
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

    /** 出队并清理（内部可信路径：watchdog 处置完成/孤儿回收，防重复处置）。 */
    public void evict(Kind kind, String sessionId) {
        evict(kind, sessionId, null);
    }

    /**
     * 出队并清理，带 owner 守卫（第16轮）：{@code deviceId} 非空时仅登记 owner
     * 本人可删——设备面上报/下发回滚路径必须传本机 deviceId，防跨机腰斩他机
     * watchdog 登记、或重复请求发送失败时误删首次成功下发的追踪。
     *
     * @return true=已删除（或本就无登记）；false=owner 不符未删
     */
    public boolean evict(Kind kind, String sessionId, String deviceId) {
        String expectedOwner = deviceId == null || deviceId.isBlank() ? "" : deviceId.trim();
        if (kind == Kind.MODEL && isSafeSessionKey(sessionId)) {
            Object owner = redis.opsForHash().get(hashKey(kind, sessionId), "deviceId");
            if (owner != null && !owner.toString().isBlank()) {
                Long evicted = redis.execute(EVICT_MODEL,
                        List.of(hashKey(kind, sessionId), zsetKey(kind),
                                modelDeviceKey(owner.toString())),
                        sessionId, expectedOwner);
                return evicted != null && evicted == 1L;
            }
        }
        String recentKey = "";
        if (kind == Kind.OPEN) {
            Object owner = redis.opsForHash().get(hashKey(kind, sessionId), "deviceId");
            if (owner != null && !owner.toString().isBlank()) {
                recentKey = openRecentKey(owner.toString());
            }
        }
        // 出队+清 recent+删 hash 原子执行：不再出现 zset 残留/hash 已删的 due 孤儿。
        // recentKey 由脚本外读 owner 拼出，owner 在窗口内变化时至多漏清 recent
        // （1 分钟 TTL 自愈），核心 pending 两件套仍原子。
        Long evicted = redis.execute(EVICT_PENDING,
                List.of(hashKey(kind, sessionId), zsetKey(kind), recentKey),
                sessionId, expectedOwner);
        return evicted != null && evicted == 1L;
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

    /** 超时会话条目。status 为 hash 状态快照（PENDING/ACKED/null=hash 已失，due 孤儿）。 */
    public record Pending(String sessionId, String deviceId, String identifier, long issuedAtMs,
                          boolean pullFailed, String status) {
        /** 存量构造兼容（status 未知）。 */
        public Pending(String sessionId, String deviceId, String identifier, long issuedAtMs,
                       boolean pullFailed) {
            this(sessionId, deviceId, identifier, issuedAtMs, pullFailed, null);
        }

        /** due 孤儿/终态残留：hash 已失或已 ACKED 却仍在 pending 队列。 */
        public boolean orphanOrTerminal() {
            return deviceId == null || "ACKED".equals(status);
        }
    }

    /** 最近开门条目：供无 orderNo 的维护态拒绝报文反查会话。 */
    public record RecentOpen(String sessionId, long issuedAtMs) {}
}

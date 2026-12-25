package com.aicabinet.jiangyi.auth;

import com.aicabinet.common.security.CidrAllowlist;
import com.aicabinet.common.security.InternalApiProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 将邑 token 签发补偿控制（审查 P1.4 / P2 第 4 项）：固件只凭 SN 换 token、
 * 无设备密钥时，用「来源网络指纹 + 双维度配额 + 已知来源独立配额」兜底，
 * 不改变设备请求形态（协议不变）。
 *
 * <p><b>来源解析与代理头信任</b>：默认只信直连地址 {@code getRemoteAddr()}；
 * 仅当直连地址落在 {@code aicabinet.internal-api.trusted-proxy-cidrs} 内时才解析
 * 转发头，且<b>优先 X-Real-IP</b>（我方 nginx 以 {@code $remote_addr} 覆写该头），
 * X-Forwarded-For 左值是客户端可自填的（nginx {@code $proxy_add_x_forwarded_for}
 * 只追加不覆写），仅在无合法 X-Real-IP 时兜底。部署时 trusted-proxy-cidrs 必须
 * 只填 nginx 所在容器网段——填整个私网段等于允许 LAN 内任意主机伪造来源
 * （与网关 real_ip 信任私网段的既有风险同源，见审查 P2 基础设施项）。</p>
 *
 * <p><b>指纹粒度与存储</b>：来源先归一到网络段（IPv4 /24、IPv6 /64）再做
 * HMAC-SHA256（以 JIANGYI_JWT_SECRET 为 key、带域分离前缀），Redis 与日志只落
 * 哈希，不落原始 IP；SN 同样哈希后进 Redis key。/24 粒度是为了容忍柜机
 * 4G/NAT 出口在同一网段内漂移，代价是同网段攻击者与真机同指纹——可接受的
 * 概率防御取舍。密钥轮换会使已知来源集整体失效（全部变「新来源」告警 +
 * 走未知总量配额，成功签发后自动重建），轮换时需预期一波告警。</p>
 *
 * <p><b>双维度配额</b>（Lua 原子执行，窗口默认 10 分钟）：
 * ① per-SN+来源：每个来源独立计数（默认阈值 2，与原 per-SN 突发阈值一致）；
 * ② per-SN 未知来源总量：仅未知来源累加（默认阈值 6）。已知来源（曾成功
 * 签发且在 TTL 内）只受 ① 约束、不占 ②，因此异地刷量打满总量也挤不掉
 * 真机常用来源的领取机会。已知来源集上限默认 3 个、TTL 默认 30 天，
 * 超限淘汰最久未成功者。首个成功来源建立基线——若攻击者抢先以泄露 SN
 * 建立基线，真机反而成为「新来源」，靠首次记录告警（FIRST_SEEN）让运营
 * 核对，必要时人工清 Redis 已知集重建。</p>
 */
@Component
public class DeviceTokenIssueGuard {

    private static final Logger log = LoggerFactory.getLogger(DeviceTokenIssueGuard.class);

    /** 已知来源判定：供签发前失败路径决定是否发新来源告警。 */
    public enum KnownState {
        KNOWN, NEW_SOURCE, FIRST_SEEN,
        /** Redis 不可达等原因无法判定：不据此告警，避免误报洪泛。 */
        UNAVAILABLE
    }

    /** 配额判定结果（Lua 原子返回）。unknownTotalCount=-1 表示已知来源未计总量。 */
    public record Decision(boolean allowed, boolean knownSource, boolean firstSeen,
                           long perSourceCount, long unknownTotalCount) {
    }

    /**
     * 双维度配额 Lua：KEYS=[per-SN+来源计数, per-SN 未知总量计数, 已知来源集]，
     * ARGV=[窗口秒, per-SN+来源阈值, 未知总量阈值, 来源指纹]。
     * 计数先 incr 后判定（被拒尝试也计数，防持续探测）；已知来源不 incr 总量。
     */
    private static final RedisScript<List> ACQUIRE = new DefaultRedisScript<>("""
            local known = redis.call('hexists', KEYS[3], ARGV[4])
            local first = 0
            if redis.call('hlen', KEYS[3]) == 0 then first = 1 end
            local ps = redis.call('incr', KEYS[1])
            if ps == 1 then redis.call('expire', KEYS[1], ARGV[1]) end
            if ps > tonumber(ARGV[2]) then return {0, known, first, ps, -1} end
            if known == 1 then return {1, 1, 0, ps, -1} end
            local tot = redis.call('incr', KEYS[2])
            if tot == 1 then redis.call('expire', KEYS[2], ARGV[1]) end
            if tot > tonumber(ARGV[3]) then return {0, 0, first, ps, tot} end
            return {1, 0, first, ps, tot}
            """, List.class);

    private final StringRedisTemplate redis;
    private final InternalApiProperties internalApiProperties;
    private final String hmacKey;
    private final int perSourceThreshold;
    private final int unknownTotalThreshold;
    private final long windowSeconds;
    private final Duration knownSourceTtl;
    private final int maxKnownSources;
    private final long newSourceAlertCooldownMs;

    public DeviceTokenIssueGuard(
            StringRedisTemplate redis,
            InternalApiProperties internalApiProperties,
            @Value("${aicabinet.jiangyi.jwt-secret:}") String jwtSecret,
            @Value("${aicabinet.jiangyi.token-issue.per-source-threshold:2}") int perSourceThreshold,
            @Value("${aicabinet.jiangyi.token-issue.unknown-total-threshold:6}") int unknownTotalThreshold,
            @Value("${aicabinet.jiangyi.token-issue.window-seconds:600}") long windowSeconds,
            @Value("${aicabinet.jiangyi.token-issue.known-source-ttl-days:30}") long knownSourceTtlDays,
            @Value("${aicabinet.jiangyi.token-issue.max-known-sources:3}") int maxKnownSources,
            @Value("${aicabinet.jiangyi.token-issue.new-source-alert-cooldown-seconds:3600}")
            long newSourceAlertCooldownSeconds) {
        this.redis = redis;
        this.internalApiProperties = internalApiProperties;
        this.hmacKey = jwtSecret == null ? "" : jwtSecret;
        // 配置误填 0/负数时回落默认值，避免把配额闸门配没（fail-safe 而非 fail-open）。
        this.perSourceThreshold = perSourceThreshold > 0 ? perSourceThreshold : 2;
        this.unknownTotalThreshold = unknownTotalThreshold > 0 ? unknownTotalThreshold : 6;
        this.windowSeconds = windowSeconds > 0 ? windowSeconds : 600;
        this.knownSourceTtl = Duration.ofDays(knownSourceTtlDays > 0 ? knownSourceTtlDays : 30);
        this.maxKnownSources = maxKnownSources > 0 ? maxKnownSources : 3;
        this.newSourceAlertCooldownMs =
                (newSourceAlertCooldownSeconds > 0 ? newSourceAlertCooldownSeconds : 3600) * 1000L;
    }

    /** 新来源告警冷却（毫秒），供 Controller 做同 SN+来源聚合抑制。 */
    public long newSourceAlertCooldownMs() {
        return newSourceAlertCooldownMs;
    }

    /**
     * 来源网络指纹（HMAC 哈希，不含原始 IP）。同一 /24（IPv6 /64）内稳定，
     * 跨网络变化。直连地址缺失/非法时归一为 "unknown" 网络，仍参与配额与告警。
     */
    public String fingerprint(HttpServletRequest request) {
        String network = sourceNetwork(request);
        return hmacHex("jiangyi-token-source-v1|" + network);
    }

    /** 签发前只读判定（失败路径告警用）；Redis 异常返回 UNAVAILABLE，不阻断主流程。 */
    public KnownState peekKnown(String deviceSn, String fingerprint) {
        try {
            String key = knownSourcesKey(deviceSn);
            if (Boolean.TRUE.equals(redis.opsForHash().hasKey(key, fingerprint))) {
                return KnownState.KNOWN;
            }
            Long size = redis.opsForHash().size(key);
            return size != null && size == 0 ? KnownState.FIRST_SEEN : KnownState.NEW_SOURCE;
        } catch (Exception e) {
            log.warn("jiangyi token known-source peek unavailable: {}", e.toString());
            return KnownState.UNAVAILABLE;
        }
    }

    /**
     * 双维度配额原子判定。Redis 不可达时抛异常，由 Controller fail-closed 回 503
     * （与原 per-SN 限流语义一致：限流不可用不放行签发）。
     */
    public Decision tryAcquire(String deviceSn, String fingerprint) {
        String snHash = snHash(deviceSn);
        List<?> raw = redis.execute(ACQUIRE,
                List.of("jiangyi:token:issue:src:" + snHash + ":" + fingerprint,
                        "jiangyi:token:issue:total:" + snHash,
                        knownSourcesKey(deviceSn)),
                String.valueOf(windowSeconds),
                String.valueOf(perSourceThreshold),
                String.valueOf(unknownTotalThreshold),
                fingerprint);
        if (raw == null || raw.size() < 5) {
            throw new IllegalStateException("token issue guard script returned no result");
        }
        return new Decision(
                toLong(raw.get(0)) == 1,
                toLong(raw.get(1)) == 1,
                toLong(raw.get(2)) == 1,
                toLong(raw.get(3)),
                toLong(raw.get(4)));
    }

    /**
     * 签发成功后把来源记入已知集（刷新 TTL，超限淘汰最久未成功者、但不淘汰本次来源）。
     * best-effort：失败只记日志不阻断已签发 token（下次该来源仍按新来源处理并告警）。
     */
    public void recordSuccessfulIssue(String deviceSn, String fingerprint) {
        try {
            String key = knownSourcesKey(deviceSn);
            redis.opsForHash().put(key, fingerprint, String.valueOf(System.currentTimeMillis()));
            redis.expire(key, knownSourceTtl);
            Map<Object, Object> entries = redis.opsForHash().entries(key);
            if (entries.size() > maxKnownSources) {
                entries.entrySet().stream()
                        .filter(e -> !fingerprint.equals(String.valueOf(e.getKey())))
                        .sorted(Comparator.comparingLong(e -> parseEpochMillis(e.getValue())))
                        .limit(entries.size() - maxKnownSources)
                        .forEach(e -> redis.opsForHash().delete(key, e.getKey()));
            }
        } catch (Exception e) {
            log.warn("jiangyi token known-source record failed: {}", e.toString());
        }
    }

    // ---- 来源解析 ----

    /** 解析来源并归一到网络段字符串（不落日志/存储，仅作 HMAC 输入）。 */
    String sourceNetwork(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String remoteAddr = request.getRemoteAddr();
        String source = remoteAddr;
        if (internalApiProperties != null && internalApiProperties.hasTrustedProxy()
                && CidrAllowlist.isAllowed(remoteAddr, internalApiProperties.trustedProxyCidrList())) {
            // X-Real-IP 被我方 nginx 覆写，优先；XFF 左值客户端可自填，仅兜底。
            String candidate = validIp(request.getHeader("X-Real-IP"));
            if (candidate == null) {
                candidate = firstValidIp(request.getHeader("X-Forwarded-For"));
            }
            if (candidate != null) {
                source = candidate;
            }
        }
        return toNetwork(source);
    }

    /** IPv4 → /24；IPv6 → /64 前缀；非法/缺失 → unknown。 */
    static String toNetwork(String ip) {
        if (ip == null || ip.isBlank()) {
            return "unknown";
        }
        String v = ip.trim();
        if (CidrAllowlist.isIpv4Literal(v)) {
            int lastDot = v.lastIndexOf('.');
            return v.substring(0, lastDot) + ".0/24";
        }
        if (v.contains(":")) {
            // IPv6 字面量取前 4 组（/64）；不做 DNS 解析，形态非法则归 unknown。
            String[] groups = v.split(":", -1);
            if (groups.length >= 4) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 4; i++) {
                    if (!groups[i].matches("[0-9a-fA-F]{0,4}")) {
                        return "unknown";
                    }
                    sb.append(groups[i].toLowerCase()).append(':');
                }
                return sb + "/64";
            }
        }
        return "unknown";
    }

    private static String firstValidIp(String xff) {
        if (xff == null || xff.isBlank()) {
            return null;
        }
        return validIp(xff.split(",")[0]);
    }

    private static String validIp(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return CidrAllowlist.isIpv4Literal(v) || (v.contains(":") && !"unknown".equals(toNetwork(v)))
                ? v : null;
    }

    // ---- 哈希与 key ----

    private String knownSourcesKey(String deviceSn) {
        return "jiangyi:token:known-src:" + snHash(deviceSn);
    }

    private String snHash(String deviceSn) {
        return hmacHex("jiangyi-token-sn-v1|" + (deviceSn == null ? "" : deviceSn.trim()));
    }

    /**
     * HMAC-SHA256 截断 32 hex（128 bit）。密钥未配置时 Controller 已在签发前
     * fail-closed 503，此处空 key 仅作防御（指纹仍稳定、配额仍生效）。
     */
    private String hmacHex(String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            byte[] keyBytes = hmacKey.isBlank()
                    ? "jiangyi-token-guard-unconfigured".getBytes(StandardCharsets.UTF_8)
                    : hmacKey.getBytes(StandardCharsets.UTF_8);
            mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)))
                    .substring(0, 32);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            // HmacSHA256 为 JCA 必备算法；真发生时退化为 SHA-256，保配额/告警不失效。
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(input.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private static long toLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private static long parseEpochMillis(Object value) {
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception e) {
            return 0L;
        }
    }
}

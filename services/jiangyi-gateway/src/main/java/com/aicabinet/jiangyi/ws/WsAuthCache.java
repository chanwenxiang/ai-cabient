package com.aicabinet.jiangyi.ws;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * WS 连接级鉴权短 TTL 缓存（P2：WS 鉴权缓存+异步发送）。
 *
 * <p>背景：原 {@code DeviceWebSocketHandler.authorize} 在每条上行帧、每次下行发送前都同步
 * HTTP 查 trade（{@code TradeInternalClient.device}）再跑 {@code validateAgainstDevice}，
 * trade 抖动直接卡死开门下行与心跳 PONG。本缓存只缓存「全量校验通过」这一结论，
 * TTL 内同 token 指纹 + deviceId + identifier 的复核直接放行，不再打 trade。</p>
 *
 * <p><b>吊销语义（明确取舍）</b>：authEnabled 关闭、tokenVersion 变更、设备解绑等 DB 侧
 * 吊销动作，最迟在 TTL 到期后的下一次全量复核才对已建连接生效（TTL 内仍放行）。
 * 握手（{@code DeviceHandshakeInterceptor}）与建连复核不走缓存、仍全量校验，
 * 新连接不受 TTL 影响。token 本身的 exp/签名在心跳快速路径仍逐帧本地验（不查 DB），
 * 非心跳帧/下行在 TTL 内可能多放行至多一个 TTL——这是换取 trade 抖动隔离的代价，
 * TTL 默认 10s（配置 {@code aicabinet.jiangyi.ws.auth-cache-ttl-ms}，0=禁用缓存）。</p>
 *
 * <p>key 只含 token 的 SHA-256 指纹，不保存 token 本体（与「token 禁止日志/持久化」一致）。
 * trade 不可达时：TTL 内放行（本缓存命中）；TTL 过期后沿用既有 P1-13 语义——
 * 依赖不可用不断连、跳过本次处理，且不续期缓存（恢复后下一次复核自然全量校验）。</p>
 */
final class WsAuthCache {

    /** 缓存条目上限：设备数远小于此；超限先清过期、仍超则全清（fail-safe 回到全量复核）。 */
    private static final int MAX_ENTRIES = 4096;

    private record Key(String deviceId, String identifier, String tokenFingerprint) {
    }

    private final long ttlMs;
    private final LongSupplier clock;
    private final Map<Key, Long> expiryByKey = new ConcurrentHashMap<>();
    private final AtomicLong hitCount = new AtomicLong();
    private final AtomicLong missCount = new AtomicLong();

    WsAuthCache(long ttlMs, LongSupplier clock) {
        this.ttlMs = Math.max(0L, ttlMs);
        this.clock = clock;
    }

    /** TTL 内已有全量校验通过记录。ttlMs=0 时恒 false（缓存禁用）。 */
    boolean isValid(String token, String deviceId, String identifier) {
        if (ttlMs == 0L || token == null || deviceId == null || identifier == null) {
            missCount.incrementAndGet();
            return false;
        }
        Long expiry = expiryByKey.get(new Key(deviceId, identifier, fingerprint(token)));
        boolean valid = expiry != null && clock.getAsLong() < expiry;
        if (valid) {
            hitCount.incrementAndGet();
        } else {
            missCount.incrementAndGet();
        }
        return valid;
    }

    /** 全量校验通过后写入/续期。 */
    void put(String token, String deviceId, String identifier) {
        if (ttlMs == 0L || token == null || deviceId == null || identifier == null) {
            return;
        }
        if (expiryByKey.size() >= MAX_ENTRIES) {
            long now = clock.getAsLong();
            expiryByKey.values().removeIf(expiry -> expiry <= now);
            if (expiryByKey.size() >= MAX_ENTRIES) {
                expiryByKey.clear();
            }
        }
        expiryByKey.put(new Key(deviceId, identifier, fingerprint(token)), clock.getAsLong() + ttlMs);
    }

    /** 全量复核被拒时摘除，避免旧结论在 TTL 内继续放行同一 token。 */
    void invalidate(String token, String deviceId, String identifier) {
        if (token == null || deviceId == null || identifier == null) {
            return;
        }
        expiryByKey.remove(new Key(deviceId, identifier, fingerprint(token)));
    }

    long hitCount() {
        return hitCount.get();
    }

    long missCount() {
        return missCount.get();
    }

    int size() {
        return expiryByKey.size();
    }

    static String fingerprint(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法；真缺失时宁可让鉴权走异常拒绝路径也不降级存明文。
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

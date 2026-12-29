package com.aicabinet.trade.auth;

import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * 会话 JWT 吊销：按 jti 写入 Redis 黑名单，TTL 对齐 token 剩余有效期。
 */
@Slf4j
@Service
public class SessionRevocationService {

    private static final String KEY_PREFIX = "aicabinet:auth:deny:jti:";
    /**
     * P1-10：**按用户**的会话纪元（递增计数）。改密/重置/封禁/注销时 +1，
     * 使该用户**全部**既有 token 立即失效 —— 原实现只有「按 jti 吊销」，全仓不存在按用户吊销能力，
     * 于是改密这种"账号可能已被接管"的应急动作，攻击者会话仍能用满 30 分钟（配合 P1-9 还能续期）。
     *
     * <p>为什么用计数器而不是「用户 → 活跃 jti 集合」：集合要随每次登录/登出增删、
     * 还要处理清理；计数器只增不减，token 里带签发时的值，比对不等即失效，天然幂等且无集合维护成本。
     */
    private static final String USER_EPOCH_PREFIX = "aicabinet:auth:user-epoch:";


    private final RedissonClient redisson;

    public SessionRevocationService(RedissonClient redisson) {
        this.redisson = redisson;
    }

    public void revoke(String jti, Instant expiresAt) {
        revoke(jti, expiresAt, 0L);
    }

    /**
     * grace 感知吊销：token 已过期但仍在 refresh 宽限期内时，剩余 TTL 取「宽限剩余时间」。
     *
     * <p>成因（2026-10-13 e2e-4 实证）：过期 token 的 exp-now 为负，此前 revoke 直接跳过不写
     * 黑名单 ⇒ 过期但在宽限期内的 token 永远进不了 deny 列表，refresh 轮换与 logout 都拉不住它，
     * 泄露的过期 token 可在宽限窗口内无限重放换新。修复后：未过期 token 维持原 TTL；过期但在
     * 宽限内的 token 以「exp+grace-now」为 TTL 入黑名单（登出/轮换即失效）；宽限也过期的才跳过
     * （本就无任何路径可再用）。</p>
     */
    public void revoke(String jti, Instant expiresAt, long graceSeconds) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        Duration ttl = ttlUntil(expiresAt, graceSeconds);
        if (ttl.isZero() || ttl.isNegative()) {
            return;
        }
        RBucket<String> bucket = redisson.getBucket(KEY_PREFIX + jti.trim(), StringCodec.INSTANCE);
        bucket.set("1", ttl);
    }

    /**
     * P1-10：该用户当前的会话纪元。Redis 里没有记录时视为 0（与"从未 bump 过"一致）。
     *
     * <p>读失败必须**降级为 0 而不是抛异常**：这是每个请求都会走的热路径，
     * Redis 抖动若直接 401 会让全站掉线 —— 0 意味着"放行旧 token"，与本次改动前的行为等价。
     */
    public long currentUserEpoch(Long userId) {
        if (userId == null) {
            return 0L;
        }
        try {
            return redisson.getAtomicLong(USER_EPOCH_PREFIX + userId).get();
        } catch (Exception e) {
            return 0L;
        }
    }

    /**
     * P1-10：把该用户的会话纪元 +1 —— 既有全部 token 在下一次校验时即被拒。
     *
     * <p>调用点（改密 / 管理员重置 / 封禁 / 注销）必须**与业务动作同事务或后置**：
     * 先 bump 再改密，若改密失败，用户会被踢下线但仍用旧密码 —— 只是多输一次密码，可接受；
     * 反过来先改密再 bump，若 bump 失败则"密码已换、旧会话还活着"，那是真实风险敞口。
     * ⇒ 先 bump，后改密。
     */
    public void bumpUserEpoch(Long userId) {
        if (userId == null) {
            return;
        }
        redisson.getAtomicLong(USER_EPOCH_PREFIX + userId).incrementAndGet();
    }

    /**
     * P1-10：bump 会话纪元，失败 **fail-closed 抛 503**（2026-12-29 修复：此前吞异常只记
     * error，改密/重置/停用/换绑/注销后 Redis 抖动时旧 token 继续有效且业务照常成功）。
     * 方法名保留 Quietly 仅为不改全部调用点，语义已不再安静：调用方事务随之回滚，
     * 用户重试即可；先 bump 后落业务的调用顺序下最坏只是被踢下线。
     */
    public void bumpUserEpochQuietly(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            bumpUserEpoch(userId);
        } catch (Exception e) {
            log.error("bump user session epoch failed userId={} —— fail-closed 阻断本次动作", userId, e);
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "会话吊销失败，请稍后重试", e);
        }
    }

    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        return redisson.getBucket(KEY_PREFIX + jti.trim(), StringCodec.INSTANCE).isExists();
    }

    private static Duration ttlUntil(Instant expiresAt, long graceSeconds) {
        if (expiresAt == null) {
            return Duration.ofMinutes(30);
        }
        Duration ttl = Duration.between(Instant.now(), expiresAt);
        // 略加缓冲，避免时钟漂移
        if (ttl.isNegative() && graceSeconds > 0) {
            // 过期但在 refresh 宽限期内：黑名单至少要盖住剩余宽限，否则轮换/登出拦不住重放
            ttl = Duration.between(Instant.now(), expiresAt.plusSeconds(graceSeconds));
        }
        if (ttl.isNegative()) {
            return Duration.ZERO;
        }
        return ttl.plusSeconds(30);
    }
}

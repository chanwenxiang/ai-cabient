package com.aicabinet.trade.auth;

import com.aicabinet.trade.config.AuthProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.Optional;

/**
 * 登录失败计数（Redis，过期自动清零）。
 *
 * <p><b>两个维度，刻意不只看手机号</b>（CODE_REVIEW_2026-12 §04）：原实现只有
 * {@code aicabinet:login:fail:{phone}} 一个 key，任何人对着**别人的**手机号故意输错
 * {@code loginMaxFailures} 次就能把该账号锁死 —— 典型账号锁定型 DoS，攻击者无需
 * 持有密码即可阻止真实用户登录。
 *
 * <p>现在：
 * <ul>
 *   <li>逐 IP 预算 {@code fail:{phone}:ip:{ip}}：同一来源错满 {@code maxFailures} 次
 *       ⇒ 只锁**这个来源**（爆破者被挡，本人换网络仍能登）；</li>
 *   <li>全局预算 {@code fail:{phone}}：跨来源累计要到 {@code maxFailures × 3} 才锁 ——
 *       分布式撞库仍被拦，但单个来源无法把账号锁死。</li>
 * </ul>
 *
 * <p>{@link #failureCount} 仍返回全局计数：它服务「失败后升级图形验证码」判定（L2-2），
 * 那个判断本来就该跨来源累计。
 */
@Service
public class LoginThrottleService {

    private static final String KEY_PREFIX = "aicabinet:login:fail:";
    private static final String IP_SEGMENT = ":ip:";
    /** 全局（跨来源）预算相对单 IP 阈值的倍数。 */
    private static final int GLOBAL_FACTOR = 3;
    /** 拿不到请求上下文（定时任务/内部调用）时的归属值：退化为全局维度，仍受 GLOBAL_FACTOR 保护。 */
    private static final String UNKNOWN_IP = "unknown";

    private final RedissonClient redisson;
    private final AuthProperties authProperties;

    public LoginThrottleService(RedissonClient redisson, AuthProperties authProperties) {
        this.redisson = redisson;
        this.authProperties = authProperties;
    }

    /** 记录一次失败；达到任一维度上限返回锁定提示，否则返回 empty。 */
    public Optional<String> recordFailure(String phone) {
        if (phone == null || phone.isBlank()) {
            return Optional.empty();
        }
        long perIp = bump(perIpKey(phone, clientIp()));
        long global = bump(globalKey(phone));
        if (perIp >= maxFailures() || global >= (long) maxFailures() * GLOBAL_FACTOR) {
            return Optional.of("登录失败次数过多，请 " + lockMinutes() + " 分钟后再试");
        }
        return Optional.empty();
    }

    /** 登录成功后清零：两个维度都清（成功登录即证明是本人，没有继续记着的理由）。 */
    public void clearFailures(String phone) {
        if (phone == null || phone.isBlank()) {
            return;
        }
        redisson.getAtomicLong(globalKey(phone)).delete();
        redisson.getAtomicLong(perIpKey(phone, clientIp())).delete();
    }

    /** 连续失败次数（跨来源累计，成功登录清零）；供「失败后升级图形验证码」判定（L2-2）。 */
    public long failureCount(String phone) {
        if (phone == null || phone.isBlank()) {
            return 0;
        }
        return redisson.getAtomicLong(globalKey(phone)).get();
    }

    /**
     * 是否已锁定：当前来源达阈值，或全局（跨来源）达 3 倍阈值。
     *
     * <p>MA-320：2FA 动态码校验复用**同一份**预算 —— 只读判定，不累加；累加一律走
     * {@link #recordFailure}。
     */
    public boolean isLocked(String phone) {
        if (phone == null || phone.isBlank()) {
            return false;
        }
        long perIp = redisson.getAtomicLong(perIpKey(phone, clientIp())).get();
        return perIp >= maxFailures() || failureCount(phone) >= (long) maxFailures() * GLOBAL_FACTOR;
    }

    /**
     * 累加并保证计数键带 TTL（否则 key 永不过期，锁会一直挂着）。
     * 除首次写入外，发现历史无 TTL 的孤儿键（首写与 expire 之间崩溃/断连）也补挂，自愈而不改锁时长。
     */
    private long bump(String key) {
        RAtomicLong counter = redisson.getAtomicLong(key);
        long attempts = counter.incrementAndGet();
        if (attempts == 1 || counter.remainTimeToLive() < 0) {
            counter.expire(Duration.ofMinutes(lockMinutes()));
        }
        return attempts;
    }

    private static String globalKey(String phone) {
        return KEY_PREFIX + phone;
    }

    private static String perIpKey(String phone, String ip) {
        return KEY_PREFIX + phone + IP_SEGMENT + ip;
    }

    /**
     * 来源 IP：与扫码落地页同口径（X-Real-IP → X-Forwarded-For 左值 → 直连地址）。
     *
     * <p>🔴 无请求上下文（单测/定时任务）时返回 {@code unknown}：此时两个维度合流，
     * 等价于只剩全局预算，不会因为「拿不到 IP」而放松成不计数。
     */
    private static String clientIp() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return UNKNOWN_IP;
        }
        HttpServletRequest request = attrs.getRequest();
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            String first = (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
            if (!first.isBlank()) {
                return first;
            }
        }
        return request.getRemoteAddr();
    }

    private int maxFailures() {
        return authProperties.loginMaxFailures() > 0 ? authProperties.loginMaxFailures() : 5;
    }

    private int lockMinutes() {
        return authProperties.loginLockMinutes() > 0 ? authProperties.loginLockMinutes() : 10;
    }
}

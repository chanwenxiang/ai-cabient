package com.aicabinet.jiangyi.config;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

/**
 * MA-436 单实例上线守卫：jiangyi-gateway 的 WS 会话登记
 * （{@code DeviceWebSocketHandler.sessions}）是 JVM 内存 {@code ConcurrentHashMap}，
 * identifier → WebSocketSession 的归属只存在于本进程。一旦被 scale 成多副本，HTTP 下发
 * （trade → /internal/**）与设备 WS 建连可能落到不同实例，{@code isOnline(identifier)}
 * 误判「设备离线」，开门/模型下发静默失败（返回 false、代码不报错、极难排查）。
 *
 * <p>单实例进程<b>无法自我感知</b>「是否已被 scale 成多副本」，必须靠外部共享信号。
 * 本组件用 Redis SETNX 注册一个「单实例上线锁」：</p>
 * <ul>
 *   <li>启动时（{@code ApplicationReadyEvent} 之前由 {@link ProductionStartupValidator}
 *       调用 {@link #acquire()}）抢锁——抢不到 ⇒ 已有兄弟实例在跑，fail-loud 拒绝启动；
 *       Redis 不可达同样 fail-loud（Redis 是启动硬依赖，见 {@link #acquire()}）；</li>
 *   <li>抢到后由 {@link #renew()} 定时续租（{@code TTL / 3} 间隔），进程活着锁不丢；</li>
 *   <li>{@link PreDestroy} 时用「owner 比对删除」释放——只删自己持的锁，不误删他人。</li>
 * </ul>
 *
 * <p>锁用唯一 owner token + Lua 比对删除（对齐 SessionWatchdog 的 fencing 语义，R19-19）：
 * 续租窗口内实例假死导致锁被他人抢走时，本实例的 finally 释放不会把别人的锁删掉。</p>
 *
 * <p>默认开启；确需多实例须先完成跨实例会话路由改造，再显式
 * {@code aicabinet.jiangyi.single-instance-lock-enabled=false} 关闭本守卫。</p>
 */
@Component
public class SingleInstanceGuard {

    private static final Logger log = LoggerFactory.getLogger(SingleInstanceGuard.class);

    private static final String LOCK_KEY = "jiangyi:gateway:single-instance-lock";
    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
    /** 续租间隔 = TTL / 3（30s / 3 = 10s），留足调度抖动余量，进程活着锁必不丢。
     *  🔴 必须是编译期字面量（@Scheduled 注解值），不能从 LOCK_TTL 派生。 */
    private static final long RENEW_INTERVAL_MS = 10_000L;

    private final StringRedisTemplate redis;
    private final boolean enabled;
    private final String owner = UUID.randomUUID().toString();
    /** 批次B：本实例是否曾成功抢到锁。丢锁停服只对「持有过」成立，未抢锁的本地/测试实例不受影响。 */
    private volatile boolean held;
    private final Runnable onLockLost;

    @Autowired
    public SingleInstanceGuard(StringRedisTemplate redis,
                               @Value("${aicabinet.jiangyi.single-instance-lock-enabled:true}") boolean enabled) {
        this(redis, enabled, () -> System.exit(1));
    }

    /** 测试注入停服动作，避免单测真退出 JVM。 */
    SingleInstanceGuard(StringRedisTemplate redis, boolean enabled, Runnable onLockLost) {
        this.redis = redis;
        this.enabled = enabled;
        this.onLockLost = onLockLost;
    }

    /**
     * 抢单实例锁。
     *
     * <p>🔴 Redis 是<b>启动硬依赖</b>：本方法不吞 Redis 异常——抢锁时 Redis 不可达
     * （如 {@code RedisConnectionFailureException}）会直接向上抛、启动失败，容器
     * {@code restart: unless-stopped} 下表现为反复重启。这是<b>刻意</b>的：单实例锁宁可起不来，
     * 也不能在拿不到锁的情况下放行（WS 会话登记是 JVM 内存，两个实例并存 = 开门/下发静默失败）。
     * 与之相对，运行期 {@link #renew()} / {@link #release()} 失败只记 warn、不中断进程。</p>
     *
     * <p>不阻断（返回 true）只有两条路径：守卫被显式关闭、未注入 Redis 模板（本地/测试）。
     * 抢不到（已有兄弟实例）抛 {@link IllegalStateException}，由启动校验链 fail-loud。</p>
     */
    public boolean acquire() {
        if (held) {
            return true;
        }
        if (!enabled) {
            log.warn("jiangyi-gateway single-instance lock DISABLED (aicabinet.jiangyi.single-instance-lock-enabled=false); "
                    + "multi-instance is allowed only after cross-instance session routing is implemented");
            return true;
        }
        if (redis == null) {
            log.warn("jiangyi-gateway single-instance lock skipped: redis unavailable");
            return true;
        }
        Boolean acquired = redis.opsForValue().setIfAbsent(LOCK_KEY, owner, LOCK_TTL);
        if (!Boolean.TRUE.equals(acquired)) {
            throw new IllegalStateException(
                    "jiangyi-gateway refused to start: another instance already holds the single-instance lock ("
                            + LOCK_KEY + "). Device WS sessions are JVM-local (DeviceWebSocketHandler.sessions); "
                            + "scaling out would make open-door/model-push silently fail on the instance that does not "
                            + "hold the device's WS connection. Do NOT scale jiangyi-gateway; if multi-instance is truly "
                            + "required, implement cross-instance session routing first, then set "
                            + "aicabinet.jiangyi.single-instance-lock-enabled=false explicitly.");
        }
        held = true;
        log.info("jiangyi-gateway single-instance lock acquired (MA-436 anti-scale guard) owner={}", owner);
        return true;
    }

    /** 定时续租：只有「锁值仍是我自己」才续（Lua 比对），锁被抢走后不覆盖他人。 */
    @Scheduled(fixedDelay = RENEW_INTERVAL_MS)
    public void renew() {
        if (!enabled || redis == null) {
            return;
        }
        try {
            // 🔴 P1-15（2026-12-05）：原实现用 `opsForValue().setIfPresent(key, owner, ttl)` ——
            // 它的语义是「**key 存在就 set**」，**不比对值**，于是锁被新实例抢走后本实例的续租
            // 会把它改写成自己的 owner，与隔壁注释「只有锁值仍是我自己才续、抢走后不覆盖他人」
            // 完全相反。后果：双实例并存时租约在两者间反复翻转，fail-loud 的 SETNX 守卫
            // 退化成「谁都拿得到、谁都抢不走」。
            //
            // 改为与 release() 同款的 GET 比对 + PEXPIRE Lua（原子）。
            String renewScript =
                    "if redis.call('get', KEYS[1]) == ARGV[1] "
                            + "then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end";
            Long renewed = redis.execute(
                    new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                            renewScript, Long.class),
                    java.util.List.of(LOCK_KEY), owner, String.valueOf(LOCK_TTL.toMillis()));
            if (renewed == null || renewed == 0L) {
                // 批次B：曾持有锁却续租被拒 = 锁已被新实例接管，本实例继续服务就是双实例并存
                // （WS 会话 JVM 本地，开门/下发在一侧静默失败）。绝不覆盖他人锁，且立即停服
                // 让编排重启/告警；重启后 acquire 抢不到会 fail-loud，不会再并存。
                // 未曾抢到锁（本地/测试未走 acquire）只告警不退出。
                log.error("jiangyi-gateway single-instance lock renew REFUSED: lock is no longer owned "
                        + "by this instance (owner={}, held={}); NOT overwriting.", owner, held);
                if (held) {
                    held = false;
                    log.error("jiangyi-gateway single-instance lock LOST — shutting down to avoid "
                            + "dual-instance WS session split");
                    onLockLost.run();
                }
            }
        } catch (Exception e) {
            // 续租失败只记 warn：下一轮重试；即便锁过期被他人抢走，acquire 语义已在本实例
            // 启动时闭环，续租失败不意味着「本实例该停」——只意味着「下一实例可能误入」，
            // 由 acquire 的 SETNX 最终兜底。
            log.warn("jiangyi-gateway single-instance lock renew failed: {}", e.toString());
        }
    }

    @PreDestroy
    public void release() {
        held = false;
        if (!enabled || redis == null) {
            return;
        }
        try {
            // owner 比对删除：只删自己持的锁，不误删续租窗口内接管的新实例。
            String script = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";
            redis.execute(new org.springframework.data.redis.core.script.DefaultRedisScript<>(script, Long.class),
                    java.util.List.of(LOCK_KEY), owner);
            log.info("jiangyi-gateway single-instance lock released owner={}", owner);
        } catch (Exception e) {
            log.warn("jiangyi-gateway single-instance lock release failed: {}", e.toString());
        }
    }
}

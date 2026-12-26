package com.aicabinet.trade.service;

import org.redisson.api.RLock;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 基于 Redisson 的分布式锁。
 * <ul>
 *   <li>必须设置有限租约，持有方宕机后锁可自动释放（BE-003）。</li>
 *   <li>仅当当前线程持有锁时才解锁。</li>
 *   <li>{@link #forceUnlock} 仅用于运维恢复，业务路径勿用。</li>
 * </ul>
 */
@Service
public class DistributedLockService {

    private static final Logger log = LoggerFactory.getLogger(DistributedLockService.class);

    private static final String LOCK_PREFIX = "aicabinet:lock:";

    /**
     * 续租 Lua：仅当 Redisson 持有标记（hash field = clientId:threadId）仍在时重置 TTL。
     * owner 校验保证「锁已过期被其他实例抢走」时续租失败（返回 0），
     * 而不是把别人的锁续长——否则长任务挂死后会无限钉住锁、堵死自愈路径。
     */
    private static final String RENEW_LUA =
            "if redis.call('hexists', KEYS[1], ARGV[1]) == 1 then "
            + "return redis.call('pexpire', KEYS[1], ARGV[2]) "
            + "else return 0 end";

    private final RedissonClient redissonClient;

    public DistributedLockService(RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    /**
     * 尝试获取锁。
     *
     * @param lockKey   业务键（自动加前缀）
     * @param leaseTime 租约秒数，到期自动释放
     * @param waitTime  等待获取的秒数
     * @return 是否获取成功
     */
    public boolean tryLock(String lockKey, long leaseTime, long waitTime) {
        if (leaseTime <= 0) {
            throw new IllegalArgumentException("租约时间必须大于 0，否则可能死锁");
        }
        String fullKey = LOCK_PREFIX + lockKey;
        RLock lock = redissonClient.getLock(fullKey);

        try {
            // 锁由调用方 unlock；租约到期会自动释放。非本方法内临界区模式。
            boolean acquired = lock.tryLock(waitTime, leaseTime, TimeUnit.SECONDS); // NOSONAR java:S2222

            if (acquired) {
                log.debug("加锁成功 key={} leaseSeconds={}", fullKey, leaseTime);
            } else {
                log.warn("加锁失败 key={}", fullKey);
            }

            return acquired;

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("加锁被中断 key={}", fullKey, e);
            return false;
        }
    }

    /** 不等待，立即尝试加锁。 */
    public boolean tryLock(String lockKey, long leaseTime) {
        return tryLock(lockKey, leaseTime, 0);
    }

    /**
     * 当前线程持有时释放锁。
     *
     * <p>🔴 2026-12-24 落码自审（系统性）：大量调用方是「{@code @Transactional} 方法体内
     * tryLock → finally unlock」形态，finally 执行时事务<b>尚未提交</b>（代理在方法返回后才
     * commit）。此刻释放锁，第二笔请求可抢锁并读到未提交的旧值做读改写 ⇒ 锁形同虚设。
     * 故本方法在事务活跃时把真正解锁<b>延后到 afterCompletion</b>（提交/回滚后、同线程执行，
     * Redisson 持锁线程校验仍成立）；无事务时立即解锁（锁在事务外、内层短事务已提交的
     * 既有范式不受影响）。每次 unlock 调用对应一次持锁计数，各注册一个回调，不合并。
     *
     * <p>延后期间心跳已被调用方停掉，注册时先续租一轮覆盖提交窗口，防租约在 commit
     * 前到期被他人接管。续租失败只记日志（renew 内部已分级），解锁回调照常注册。</p>
     */
    public void unlock(String lockKey) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()
                && isHeldByCurrentThread(lockKey)) {
            renew(lockKey, DEFERRED_UNLOCK_LEASE_SECONDS, Thread.currentThread().getId());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    doUnlock(lockKey);
                }
            });
            log.debug("解锁延后到事务完成 key={}", LOCK_PREFIX + lockKey);
            return;
        }
        doUnlock(lockKey);
    }

    /**
     * 立即释放锁，不做事务延后（第10轮批次1）。
     *
     * <p>仅供已在 {@code afterCompletion} 回调内、或锁本就取在事务外（内层事务已
     * 提交/回滚）时使用。回调内事务同步仍在，若再调 {@link #unlock} 会二次延后：
     * 新注册的回调不会再被触发，锁漏放到租约到期（约60秒卡死）。事务体内直调
     * 本方法会重开「已解锁、未提交」窗口，禁止。</p>
     */
    public void unlockImmediately(String lockKey) {
        doUnlock(lockKey);
    }

    /**
     * 包装锁统一收口（第10轮批次2）：事务活跃时把「停心跳 + 立即解锁」一起延后到
     * {@code afterCompletion}，无事务时立即停心跳并解锁。
     *
     * <p>与 {@link #unlock} 的区别只在心跳：{@code unlock()} 延后时仅续租 60s，
     * 若外层事务在内层包装返回后还要跑超过 60s（渠道 HTTP/大批落库），锁会在提交前
     * 到期被第二笔接管；本方法让心跳活到事务真正完成，持有区间 ⊇ 事务区间。
     * 回调内必须 {@link #unlockImmediately}，再调 {@code unlock()} 会二次延后漏放
     * （批次1已修三处同理）。嵌套包装各注册一个回调、各减一次重入计数，不合并。</p>
     *
     * @param heartbeat {@link #startHeartbeat} 返回的心跳句柄，可为 null
     */
    public void unlockAfterTransaction(String lockKey, ScheduledFuture<?> heartbeat) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    stopHeartbeat(heartbeat);
                    unlockImmediately(lockKey);
                }
            });
            log.debug("解锁+停心跳延后到事务完成 key={}", LOCK_PREFIX + lockKey);
            return;
        }
        stopHeartbeat(heartbeat);
        unlock(lockKey);
    }

    /** 延后解锁时续租的租约秒数：只需覆盖 commit 窗口，取与主流调用方一致的 60s。 */
    private static final long DEFERRED_UNLOCK_LEASE_SECONDS = 60;

    private void doUnlock(String lockKey) {
        String fullKey = LOCK_PREFIX + lockKey;
        RLock lock = redissonClient.getLock(fullKey);

        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
            log.debug("解锁成功 key={}", fullKey);
        } else {
            log.warn("解锁跳过：当前线程未持有 key={}", fullKey);
        }
    }

    /** 按租约缓存心跳器（租约/3 周期续租）；守护线程，随进程存活，不逐次新建。 */
    private final Map<Long, LockHeartbeat> heartbeats = new ConcurrentHashMap<>();

    /**
     * 启动锁心跳续租（盘点/运维等长临界区用）：持锁线程为调用线程，
     * finally 里 {@link #stopHeartbeat} 后再 unlock。租约 ≤0 直接拒绝。
     */
    public ScheduledFuture<?> startHeartbeat(String lockKey, long leaseSeconds) {
        if (leaseSeconds <= 0) {
            throw new IllegalArgumentException("租约时间必须大于 0");
        }
        LockHeartbeat heartbeat = heartbeats.computeIfAbsent(leaseSeconds,
                lease -> new LockHeartbeat(this, lease, Math.max(1, lease / 3),
                        "distributed-lock-heartbeat-" + lease + "s"));
        return heartbeat.start(lockKey, Thread.currentThread().getId());
    }

    /** 停止心跳（null 安全；已取消的任务再取消是幂等的）。 */
    public void stopHeartbeat(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    /**
     * 续租三态（R18-7，四端审计 2026-11-12）：
     * <ul>
     *   <li>{@link RenewOutcome#RENEWED}：锁仍是持有者的，TTL 已重置；</li>
     *   <li>{@link RenewOutcome#LOST}：锁不存在或已易主——调用方必须立即停止续租并按「锁已丢失」处理；</li>
     *   <li>{@link RenewOutcome#TRANSIENT}：Redis 瞬断/超时——锁状态<b>未知</b>，调用方应保留心跳、
     *       下个周期再试（周期=租约/3，一次抖动后仍有两轮补救机会）。</li>
     * </ul>
     * 此前「异常也返回 false」把瞬断与易主并成一路：一次网络抖动即永久停租，
     * 长任务剩余时间无保护，到点可能被第二实例接管（双跑）。
     */
    public enum RenewOutcome { RENEWED, LOST, TRANSIENT }

    /**
     * 续租：仅当锁仍由 {@code holderThreadId} 对应线程持有时，把 TTL 重置为 {@code leaseSeconds}。
     *
     * <p>供 {@code ScheduledTaskService} 的租约心跳调用（集群就绪 P-3）：心跳线程不是持锁线程，
     * 所以必须显式传持锁线程 id；Lua 内做 owner 校验。</p>
     *
     * @return 三态，见 {@link RenewOutcome}
     */
    public RenewOutcome renew(String lockKey, long leaseSeconds, long holderThreadId) {
        if (leaseSeconds <= 0) {
            throw new IllegalArgumentException("租约时间必须大于 0");
        }
        String fullKey = LOCK_PREFIX + lockKey;
        String owner = redissonClient.getId() + ":" + holderThreadId;
        try {
            // 必须用 StringCodec：Redisson 锁内部 hash field 是裸 ASCII（LongCodec 写入），
            // 用全局 codec 会把 ARGV 编码成二进制，hexists 永不命中。
            Long r = redissonClient.getScript(StringCodec.INSTANCE).eval(RScript.Mode.READ_WRITE, RENEW_LUA,
                    RScript.ReturnType.INTEGER, Collections.singletonList(fullKey),
                    owner, String.valueOf(leaseSeconds * 1000));
            if (r != null && r > 0) {
                log.debug("锁续租成功 key={} leaseSeconds={}", fullKey, leaseSeconds);
                return RenewOutcome.RENEWED;
            }
            log.warn("锁续租失败（锁不存在或已易主）key={}", fullKey);
            return RenewOutcome.LOST;
        } catch (Exception e) {
            log.error("锁续租异常（瞬断，下个周期重试）key={}: {}", fullKey, e.toString());
            return RenewOutcome.TRANSIENT;
        }
    }

    public boolean isLocked(String lockKey) {
        String fullKey = LOCK_PREFIX + lockKey;
        RLock lock = redissonClient.getLock(fullKey);
        return lock.isLocked();
    }

    public boolean isHeldByCurrentThread(String lockKey) {
        String fullKey = LOCK_PREFIX + lockKey;
        RLock lock = redissonClient.getLock(fullKey);
        return lock.isHeldByCurrentThread();
    }

    /** 强制解锁，仅运维恢复使用。 */
    public void forceUnlock(String lockKey) {
        String fullKey = LOCK_PREFIX + lockKey;
        RLock lock = redissonClient.getLock(fullKey);

        if (lock.isLocked()) {
            lock.forceUnlock();
            log.warn("强制解锁 key={}", fullKey);
        }
    }

    /** 获取锁对象；失败返回 null。 */
    public RLock acquireLock(String lockKey, long leaseTime) {
        if (leaseTime <= 0) {
            throw new IllegalArgumentException("租约时间必须大于 0，否则可能死锁");
        }
        String fullKey = LOCK_PREFIX + lockKey;
        RLock lock = redissonClient.getLock(fullKey);
        try {
            // 返回 RLock 给调用方，由 releaseLock 释放；见 acquireLock/releaseLock 成对使用。
            boolean acquired = lock.tryLock(0, leaseTime, TimeUnit.SECONDS); // NOSONAR java:S2222
            if (acquired) {
                return lock;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    /**
     * 释放由 {@link #acquireLock} 取得的锁（第10轮批次2：同型包装统一）。
     *
     * <p>此前直调 {@code lock.unlock()} 绕过 {@link #unlock} 的事务延后：事务体内
     * acquire→release 时锁在提交前释放，第二笔可读未提交旧值。现与 {@code unlock()}
     * 同口径——事务活跃时延后到 {@code afterCompletion}（回调内直解，不二次延后），
     * 无事务立即释放。延后期间续租一轮覆盖提交窗口。</p>
     */
    public void releaseLock(RLock lock) {
        if (lock == null || !lock.isHeldByCurrentThread()) {
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            String fullKey = lock.getName();
            String lockKey = fullKey != null && fullKey.startsWith(LOCK_PREFIX)
                    ? fullKey.substring(LOCK_PREFIX.length()) : fullKey;
            if (lockKey != null) {
                renew(lockKey, DEFERRED_UNLOCK_LEASE_SECONDS, Thread.currentThread().getId());
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (lock.isHeldByCurrentThread()) {
                        lock.unlock();
                    }
                }
            });
            return;
        }
        lock.unlock();
    }
}

package com.aicabinet.jiangyi.tracker;

import com.aicabinet.jiangyi.client.TradeInternalClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 将邑会话看门狗（CB-022，方案 §4.5 时序 5）：模式一设备侧无超时上报
 * （V16 §5.2.14 仅模式二且不用 token），三组超时兜底必须自建：
 * <ul>
 *   <li>开门无回执（lockStatus/doorStatus 均未到，阈值 {@code aicabinet.jiangyi.watchdog.open-timeout-ms}，
 *       默认 70s）→ trade open-failed；</li>
 *   <li>关门 300s 无识别结果 → trade recognize-timeout（RECOGNIZING→DISPUTED）；</li>
 *   <li>大模型复核 doing 悬挂 10min 无二次甄别 → trade recognize-timeout。</li>
 * </ul>
 *
 * <p>P3：每组每轮最多处置 {@link #SWEEP_BATCH_SIZE} 条（按登记升序），
 * 积压分轮消化；处置串行调 trade，锁租约 30s 内靠心跳续租（见 {@link #renewLockIfDue}），
 * 续租失败（锁已易主）立即中止本轮，不与接管方双跑。未处置的下轮继续。</p>
 *
 * <p>处置幂等三重保险：① evict 先出队防重复处置；② trade 侧 markOpenDoorFailed /
 * markRecognitionTimeout 均按会话状态 CAS；③ 多实例由 Redis 锁互斥（单实例也开着，
 * 不为省一次 setIfAbsent 引入部署形态耦合）。</p>
 */
@Component
public class SessionWatchdog {

    private static final Logger log = LoggerFactory.getLogger(SessionWatchdog.class);

    private static final long CLOSE_TIMEOUT_MS = 300_000L;

    /**
     * 开门回执超时（R18-1，2026-11-12 审计）：🔴 必须 ≥ trade 侧
     * {@code session-expire.opening-seconds}（默认 60s）+ 调度余量。此前硬编码 15s，
     * 比新开门窗口早 45s：弱网下回执 15~60s 才到时，会话已被本类 open-failed 置 FAILED，
     * 而迟到兜账 v2 只救 CANCELLED（trade 60s 过期处置路径）——货已拿走但无单可结。
     * 阈值调大后：15~60s 内回执正常开门；60~70s 内回执撞 CANCELLED 由兜账 v2 自动转争议单；
     * 70s 后才真判死（此时 open-failed 仅对仍 CREATED/OPENING 的会话生效，与 trade 过期处置 CAS 不冲突）。
     */
    private final long openTimeoutMs;
    private static final long DOING_TIMEOUT_MS = 600_000L;
    /** 模型下发回执超时（rknn 下载 + 机器重启，远长于开门；与 ModelPushController 同值）。 */
    private static final long MODEL_TIMEOUT_MS = 600_000L;
    private static final String WATCHDOG_LOCK = "jiangyi:watchdog:lock";
    /** 租约时长：扫一轮的正常耗时是毫秒级，30s 只是「实例假死」的回收期。 */
    private static final Duration LOCK_LEASE = Duration.ofSeconds(30);
    /**
     * fencing 解锁：只有「锁里还是我自己的 token」才删。
     *
     * <p>R19-19（2026-11-12 审计）：原实现 {@code setIfAbsent(lock, "1", 30s)} + finally
     * {@code delete(lock)} —— 锁值是不带身份的常量 "1"。当 A 实例一轮扫超 30s（租约到期，
     * 锁被 B 拿走）后 A 的 finally 仍会执行 delete，**把 B 的锁删掉**，紧接着 C 也能进来：
     * 30s 内三实例并发扫同一批 due，同一会话被重复 open-failed / recognize-timeout。
     * 处置侧虽有 CAS 兜底（不会重复入账），但重复告警与重复调 trade 都是噪音，且 CAS 只保护
     * 「trade 已改状态」的情形，通知本身仍会重发。改成 unique token + Lua 比对删除后，
     * 超时的实例至多「白扫一轮」，不会再解除别人的锁。
     */
    private static final RedisScript<Long> RELEASE_IF_OWNER = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);
    /** 续租 fencing：仅锁里仍是自己 token 才延长租约（第10轮批次2）。 */
    private static final RedisScript<Long> RENEW_IF_OWNER = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    /** 每组每轮处置上限：四组串行 HTTP 通知，50/组使单轮时长与 30s 租约+续租匹配。 */
    static final int SWEEP_BATCH_SIZE = 50;
    /** 续租间隔：租约/3，单条通知再慢也留两轮补救。 */
    private static final long RENEW_INTERVAL_MS = LOCK_LEASE.toMillis() / 3;

    private final CommandTracker commandTracker;
    private final TradeInternalClient tradeInternalClient;
    private final StringRedisTemplate redis;

    public SessionWatchdog(CommandTracker commandTracker,
                           TradeInternalClient tradeInternalClient,
                           StringRedisTemplate redis,
                           @Value("${aicabinet.jiangyi.watchdog.open-timeout-ms:70000}") long openTimeoutMs) {
        this.commandTracker = commandTracker;
        this.tradeInternalClient = tradeInternalClient;
        this.redis = redis;
        this.openTimeoutMs = openTimeoutMs;
        // MA-281：70s 与 trade 60s 过期窗口的契约此前只活在注释里，任一侧调参都可能
        // 破坏「trade 先处置、watchdog 兜底」的次序 ⇒ 装配期断言（启动失败优于静默资损）。
        com.aicabinet.common.constants.SessionTimeouts.requireWatchdogFloor(openTimeoutMs);
    }

    @Scheduled(fixedDelay = 10_000L)
    public void sweep() {
        String token = UUID.randomUUID().toString();
        try {
            Boolean locked = redis.opsForValue().setIfAbsent(WATCHDOG_LOCK, token, LOCK_LEASE);
            if (!Boolean.TRUE.equals(locked)) {
                return;
            }
            try {
                long now = System.currentTimeMillis();
                LockRenewal renewal = new LockRenewal(token, System.currentTimeMillis());
                if (sweepOpen(now, renewal) && sweepClose(now, renewal)
                        && sweepDoing(now, renewal)) {
                    sweepModel(now, renewal);
                }
            } finally {
                redis.execute(RELEASE_IF_OWNER, List.of(WATCHDOG_LOCK), token);
            }
        } catch (Exception e) {
            // Redis 抖动：本轮跳过，下趟调度再试（不让调度线程反复抛栈，也保护测试上下文）
            log.warn("jiangyi watchdog sweep skipped: {}", e.getMessage());
        }
    }

    /** 本轮锁续租状态：token + 上次续租时刻（单线程 sweep 内使用）。 */
    private static final class LockRenewal {
        private final String token;
        private long lastRenewMs;

        private LockRenewal(String token, long nowMs) {
            this.token = token;
            this.lastRenewMs = nowMs;
        }
    }

    /**
     * 到期续租：距上次续租超过租约/3 时 Lua 校验 token 后延长租约。
     *
     * @return true=仍持锁可继续；false=锁已易主/丢失，调用方必须中止本轮
     *         （处置侧 CAS 兜底不重复入账，但双跑通知与 evict 交错必须避免）
     */
    private boolean renewLockIfDue(LockRenewal renewal) {
        long nowMs = System.currentTimeMillis();
        if (nowMs - renewal.lastRenewMs < RENEW_INTERVAL_MS) {
            return true;
        }
        Long renewed = redis.execute(RENEW_IF_OWNER, List.of(WATCHDOG_LOCK),
                renewal.token, String.valueOf(LOCK_LEASE.toMillis()));
        if (renewed == null || renewed != 1L) {
            log.error("jiangyi watchdog lock lost mid-sweep, aborting round");
            return false;
        }
        renewal.lastRenewMs = nowMs;
        return true;
    }

    /**
     * 通知失败处置（第16轮毒丸防堵）：trade 明确 4xx 拒绝（会话不存在/参数非法等，
     * 408/429 除外）重试永远不会成功，此前不出队 ⇒ 每轮 due 恒取最老 50 条，
     * 50 条毒丸即可永久堵死整组 watchdog。永久拒绝直接出队死信（ERROR 留痕）；
     * 5xx/网络类保留下轮重试。
     */
    private void handleNotifyFailure(CommandTracker.Kind kind, CommandTracker.Pending p,
                                     Exception e) {
        if (isPermanentRejection(e)) {
            log.error("jiangyi watchdog notify permanently rejected, dead-letter evict "
                    + "kind={} sessionId={} deviceId={}: {}",
                    kind, p.sessionId(), p.deviceId(), e.getMessage());
            commandTracker.evict(kind, p.sessionId());
        } else {
            log.error("jiangyi watchdog notify failed, retry next sweep kind={} sessionId={}",
                    kind, p.sessionId(), e);
        }
    }

    static boolean isPermanentRejection(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.springframework.web.client.RestClientResponseException rc) {
                int status = rc.getStatusCode().value();
                return status >= 400 && status < 500 && status != 408 && status != 429;
            }
        }
        return false;
    }

    /** due 孤儿/终态残留清理：不通知 trade（无主/已 ACKED），只出队防堵队头。 */
    private boolean evictOrphanIfNeeded(CommandTracker.Kind kind, CommandTracker.Pending p) {
        if (!p.orphanOrTerminal()) {
            return false;
        }
        log.warn("jiangyi watchdog due orphan/terminal evicted kind={} sessionId={} status={}",
                kind, p.sessionId(), p.status());
        commandTracker.evict(kind, p.sessionId());
        return true;
    }

    private boolean sweepOpen(long now, LockRenewal renewal) {
        List<CommandTracker.Pending> due = commandTracker.due(
                CommandTracker.Kind.OPEN, now - openTimeoutMs, 0, SWEEP_BATCH_SIZE);
        for (CommandTracker.Pending p : due) {
            if (!renewLockIfDue(renewal)) {
                return false;
            }
            if (evictOrphanIfNeeded(CommandTracker.Kind.OPEN, p)) {
                continue;
            }
            log.warn("jiangyi watchdog OPEN timeout sessionId={} deviceId={} — open-failed",
                    p.sessionId(), p.deviceId());
            try {
                tradeInternalClient.postOpenFailed(p.sessionId(),
                        "将邑柜开门指令无设备回执（网关超时）", p.deviceId(), p.pullFailed());
            } catch (Exception e) {
                handleNotifyFailure(CommandTracker.Kind.OPEN, p, e);
                continue;
            }
            if (!commandTracker.evictOpenIfPullFailedUnchanged(p.sessionId(), p.pullFailed())) {
                log.warn("jiangyi watchdog OPEN pullFailed changed during notify sessionId={}; retry next sweep",
                        p.sessionId());
                continue;
            }
        }
        return true;
    }

    private boolean sweepClose(long now, LockRenewal renewal) {
        List<CommandTracker.Pending> due = commandTracker.due(
                CommandTracker.Kind.CLOSE, now - CLOSE_TIMEOUT_MS, 0, SWEEP_BATCH_SIZE);
        for (CommandTracker.Pending p : due) {
            if (!renewLockIfDue(renewal)) {
                return false;
            }
            if (evictOrphanIfNeeded(CommandTracker.Kind.CLOSE, p)) {
                continue;
            }
            log.warn("jiangyi watchdog CLOSE timeout sessionId={} — recognize-timeout", p.sessionId());
            try {
                tradeInternalClient.recognizeTimeout(p.sessionId(), p.deviceId(),
                        TradeInternalClient.CAUSE_NO_REPORT, null);
            } catch (Exception e) {
                handleNotifyFailure(CommandTracker.Kind.CLOSE, p, e);
                continue;
            }
            commandTracker.evict(CommandTracker.Kind.CLOSE, p.sessionId());
        }
        return true;
    }

    private boolean sweepDoing(long now, LockRenewal renewal) {
        List<CommandTracker.Pending> due = commandTracker.due(
                CommandTracker.Kind.DOING, now - DOING_TIMEOUT_MS, 0, SWEEP_BATCH_SIZE);
        for (CommandTracker.Pending p : due) {
            if (!renewLockIfDue(renewal)) {
                return false;
            }
            if (evictOrphanIfNeeded(CommandTracker.Kind.DOING, p)) {
                continue;
            }
            log.warn("jiangyi watchdog DOING timeout sessionId={} — recognize-timeout", p.sessionId());
            try {
                tradeInternalClient.recognizeTimeout(p.sessionId(), p.deviceId(),
                        TradeInternalClient.CAUSE_NO_REPORT, null);
            } catch (Exception e) {
                handleNotifyFailure(CommandTracker.Kind.DOING, p, e);
                continue;
            }
            commandTracker.evict(CommandTracker.Kind.DOING, p.sessionId());
        }
        return true;
    }

    /** 模型下发超时（CB-023）：tracker key = deploymentId，超时置 deployment FAILED。 */
    private void sweepModel(long now, LockRenewal renewal) {
        List<CommandTracker.Pending> due = commandTracker.due(
                CommandTracker.Kind.MODEL, now - MODEL_TIMEOUT_MS, 0, SWEEP_BATCH_SIZE);
        for (CommandTracker.Pending p : due) {
            if (!renewLockIfDue(renewal)) {
                return;
            }
            if (evictOrphanIfNeeded(CommandTracker.Kind.MODEL, p)) {
                continue;
            }
            log.warn("jiangyi watchdog MODEL timeout deploymentId={} deviceId={} — push-failed",
                    p.sessionId(), p.deviceId());
            try {
                tradeInternalClient.modelPushTimeout(Long.parseLong(p.sessionId()),
                        "模型下发10分钟无设备回执");
            } catch (NumberFormatException e) {
                // deploymentId 非数字（存量脏登记）：重试永不成功，死信出队防堵队头。
                log.error("jiangyi watchdog MODEL poison deploymentId={} dead-letter evict",
                        p.sessionId());
                commandTracker.evict(CommandTracker.Kind.MODEL, p.sessionId());
                continue;
            } catch (Exception e) {
                handleNotifyFailure(CommandTracker.Kind.MODEL, p, e);
                continue;
            }
            commandTracker.evict(CommandTracker.Kind.MODEL, p.sessionId());
        }
    }
}

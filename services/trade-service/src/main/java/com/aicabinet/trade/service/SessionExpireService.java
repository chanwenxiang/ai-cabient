package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.SessionExpireProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.support.SessionLogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 会话超时调度：开门未响应、补货/消费者购物滞留、识别结算超时升级。
 * <p>状态迁移与领域事件发布委托 {@link SessionService#transition}，避免行为漂移。</p>
 */
@Service
public class SessionExpireService {
    private static final String SESSION_RECOGNIZING_EXPIRE = "session-recognizing-expire";
    private static final String SESSION_OPENING_EXPIRE = "session-opening-expire";
    private static final String SESSION_RESTOCK_EXPIRE = "session-restock-expire";
    private static final String SESSION_DOOR_OPEN_EXPIRE = "session-door-open-expire";

    private static final Logger log = LoggerFactory.getLogger(SessionExpireService.class);

    private final ShoppingSessionMapper repository;
    private final CabinetOrderMapper orderRepository;
    private final SessionExpireProperties sessionExpireProperties;
    private final CabinetMetrics cabinetMetrics;
    private final OpsExceptionService opsExceptionService;
    private final DisputeService disputeService;
    private final ConsumerPreauthService consumerPreauthService;
    private final DistributedLockService distributedLockService;
    private final ScheduledTaskService taskService;
    private final SessionService sessionService;
    /**
     * 经 Spring 代理调用本类的逐会话事务方法（2026-12-15 审查 P1-3）。
     *
     * <p>清扫循环**不再**带方法级 {@code @Transactional}：共享一个物理事务时，任一会话抛错
     * 就把整批（前面已成功的会话）一起回滚，且失败行永远占队头。逐会话事务体必须经代理进入
     * 才生效，自调用不走代理。
     */
    private final SessionExpireService self;

    public SessionExpireService(ShoppingSessionMapper repository,
                                CabinetOrderMapper orderRepository,
                                SessionExpireProperties sessionExpireProperties,
                                CabinetMetrics cabinetMetrics,
                                OpsExceptionService opsExceptionService,
                                @Lazy DisputeService disputeService,
                                ConsumerPreauthService consumerPreauthService,
                                DistributedLockService distributedLockService,
                                ScheduledTaskService taskService,
                                @Lazy SessionService sessionService,
                                @Lazy SessionExpireService self) {
        this.repository = repository;
        this.orderRepository = orderRepository;
        this.sessionExpireProperties = sessionExpireProperties != null
                ? sessionExpireProperties
                : SessionExpireProperties.defaults();
        this.cabinetMetrics = cabinetMetrics;
        this.opsExceptionService = opsExceptionService;
        this.disputeService = disputeService;
        this.consumerPreauthService = consumerPreauthService;
        this.distributedLockService = distributedLockService;
        this.taskService = taskService;
        this.sessionService = sessionService;
        this.self = self != null ? self : this;
    }

    /**
     * 逐会话事务**提交之后**释放预授权冻结（2026-12-15 审查 P1-3）。
     *
     * <p>为什么必须挪出来：{@code ConsumerPreauthService.releaseIfFrozen} 是 {@code REQUIRED}
     * {@code @Transactional}，在逐会话事务里调用时抛错会把该事务标成 rollback-only —— catch 之后
     * 提交仍炸 {@code UnexpectedRollbackException}，状态迁移被一起回滚，该会话永远占队头。
     * 挪到提交后，释放走自己的独立事务（无外层事务可污染），失败只留 error + 异常卡点，
     * 不影响已提交的状态迁移。与本类 {@code releaseStaleFailedSessionHolds} 的 R19-9 口径一致。
     */
    private void releasePreauthAfterCommit(ShoppingSession session) {
        try {
            consumerPreauthService.releaseIfFrozen(session);
        } catch (Exception e) {
            log.error("清扫后释放预授权失败 sessionId={}", session.getSessionId(), e);
            opsExceptionService.report(
                    "SWEEP_PREAUTH_RELEASE_FAILED",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            session.getDeviceId(), session.getSessionId(),
                            session.getOrderId(), session.getUserId()),
                    "清扫后预授权释放失败",
                    "会话状态已按超时推进，但预授权冻结释放失败，资金可能悬挂，请人工核查");
        }
    }

    /** 开门指令已下发但设备未响应时，自动释放会话与设备占用。 */
    @Scheduled(fixedRate = 30_000, initialDelay = 40000)
    public void expireStaleOpeningSessions() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(SESSION_OPENING_EXPIRE, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无超时开门会话";
        int failures = 0;
        try {
            Instant cutoff = Instant.now().minus(sessionExpireProperties.openingSeconds(), ChronoUnit.SECONDS);
            var stale = repository.findByStateInAndCreatedAtBefore(
                    List.of(SessionState.OPENING, SessionState.CREATED), cutoff, 500);
            int cancelled = 0;
            for (ShoppingSession s : stale) {
                // 2026-12-15 审查 P1-3：逐会话独立事务 + 逐条 catch —— 单会话失败不得回滚整批。
                try {
                    if (self.expireOneStaleOpeningSession(s.getSessionId(), cutoff)) {
                        cancelled++;
                        releasePreauthAfterCommit(s);
                    }
                } catch (Exception one) {
                    failures++;
                    log.error("expire opening failed {}", SessionLogContext.of(s), one);
                }
            }
            if (cancelled > 0) {
                summary = "取消超时开门会话 " + cancelled + " 个";
            }
            if (failures > 0) {
                summary = (cancelled > 0 ? summary : "本次取消超时开门会话 0 个") + ", failures=" + failures;
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(SESSION_OPENING_EXPIRE, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(SESSION_OPENING_EXPIRE,
                        failures > 0 ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS,
                        summary, start);
            }
        }
    }

    /** 补货会话长时间停在购物态：超时清理，避免挡消费者开门。 */
    @Scheduled(fixedRate = 60_000, initialDelay = 45000)
    public void expireStaleRestockShoppingSessions() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(SESSION_RESTOCK_EXPIRE, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无超时补货会话";
        int failures = 0;
        try {
            Instant cutoff = Instant.now().minus(sessionExpireProperties.restockShoppingMinutes(), ChronoUnit.MINUTES);
            var stale = repository.findByStateInAndUpdatedAtBefore(
                            List.of(SessionState.SHOPPING, SessionState.WAITING_UPLOAD), cutoff, 500)
                    .stream()
                    .filter(DeviceValidationService::isRestockSession)
                    .toList();
            int closed = 0;
            for (ShoppingSession s : stale) {
                // 2026-12-15 审查 P1-3：逐会话独立事务 + 逐条 catch —— 单会话失败不得回滚整批。
                try {
                    if (self.expireOneStaleRestockSession(s.getSessionId(), cutoff)) {
                        closed++;
                    }
                } catch (Exception one) {
                    failures++;
                    log.error("expire restock failed {}", SessionLogContext.of(s), one);
                }
            }
            if (closed > 0) {
                summary = "关闭超时补货会话 " + closed + " 个";
            }
            if (failures > 0) {
                summary = (closed > 0 ? summary : "本次关闭超时补货会话 0 个") + ", failures=" + failures;
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(SESSION_RESTOCK_EXPIRE, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(SESSION_RESTOCK_EXPIRE,
                        failures > 0 ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS,
                        summary, start);
            }
        }
    }

    /** FAILED 清扫任务注册名（审计 P2-4）。 */
    private static final String SESSION_FAILED_HOLDCLEAR = "session-failed-hold-clear";

    /**
     * 审计 P2-4：FAILED 会话的预授权冻结清扫。四个既有清扫器都不覆盖 FAILED——结算失败
     * （如 P1-1 描述的异常路径）落 FAILED 时无人释放 FROZEN hold，用户冻结资金悬挂，
     * 仅剩运维 forceCancelForOperations 人工路径。本清扫器对「FAILED 且 preauthStatus=FROZEN
     * 且滞留超过 1 小时」的会话自动释放并报 HIGH 异常留痕（释放幂等：releaseIfFrozen 内部
     * 只在仍 FROZEN 时改写）。滞后 1 小时是为了不与进行中的人工处置抢跑。
     */
    @Scheduled(fixedRate = 300_000)
    public void releaseStaleFailedSessionHolds() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(SESSION_FAILED_HOLDCLEAR, 600)) {
            return;
        }
        // R19-9（2026-11-12）：**故意不加方法级 @Transactional**。
        // 旧实现方法级事务 + 循环内 per-session catch ⇒ releaseIfFrozen 抛错时共享事务已被标
        // rollback-only，最后 finish(SUCCESS) 以 REQUIRES_NEW 先提交，外层提交再抛
        // UnexpectedRollbackException：整批释放全回滚、看板却记 SUCCESS，且每 5 分钟重演一次。
        // 现在每个会话由 ConsumerPreauthService.releaseIfFrozen 自己的事务独立提交（另一 bean，
        // 调用走代理），前序成功释放不会被后续失败回滚。
        boolean finished = false;
        String summary = "本次无 FAILED 悬挂冻结";
        int releaseFailed = 0;
        try {
            Instant cutoff = Instant.now().minus(1, ChronoUnit.HOURS);
            var candidates = repository.findByStateInAndUpdatedAtBefore(
                    List.of(SessionState.FAILED), cutoff, 500);
            // 🔴 AP-02 同族：preauth 快照可能被旧副本整行覆盖成 0/NONE，而 consumer_preauth_hold
            // 仍是 FROZEN（detectUnpaidBeforeCharge 已改读 hold 表，2026-12-08）。只按快照过滤
            // 会把这些会话漏掉 ⇒ 冻结资金悬挂，而这里是它唯一的自动出口。
            // 2026-12-15 审查修复（P2）：冻结集合一次 IN 批量取，原先在 stream 里逐条
            // frozenHoldCents 会发最多 500 次单查。
            var frozenSessionIds = consumerPreauthService.frozenHoldSessionIds(
                    candidates.stream().map(ShoppingSession::getSessionId).toList());
            var stale = candidates.stream()
                    .filter(s -> "FROZEN".equalsIgnoreCase(s.getPreauthStatus())
                            || frozenSessionIds.contains(s.getSessionId()))
                    .toList();
            int released = 0;
            for (ShoppingSession s : stale) {
                try {
                    consumerPreauthService.releaseIfFrozen(s);
                    released++;
                    log.warn("FAILED 会话悬挂预授权已自动释放 sessionId={} updatedAt={}",
                            s.getSessionId(), s.getUpdatedAt());
                } catch (Exception one) {
                    releaseFailed++;
                    log.error("FAILED 会话预授权释放失败 sessionId={}", s.getSessionId(), one);
                }
            }
            if (released > 0) {
                summary = "释放 FAILED 悬挂预授权 " + released + " 个";
                opsExceptionService.report("FAILED_SESSION_HOLD_CLEAR", "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                null, null, null, null),
                        "FAILED 会话预授权悬挂已自动清扫",
                        summary + "；成因为结算失败路径漏释放（审计 P2-4），请核查对应结算失败日志");
            }
            if (releaseFailed > 0) {
                // 有会话释放失败 ⇒ 冻结仍在、钱还悬着，任务必须记 FAILED（不再报「已清扫」）
                summary = "释放 " + released + " 个，失败 " + releaseFailed + " 个（冻结仍在，需人工核查）";
                finished = true;
                taskService.finish(SESSION_FAILED_HOLDCLEAR, ScheduledTaskService.RESULT_FAILED, summary, start);
                opsExceptionService.report("FAILED_SESSION_HOLD_CLEAR", "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                        "FAILED 会话预授权清扫部分失败", summary);
            }
        } catch (Exception e) {
            finished = true;
            taskService.finish(SESSION_FAILED_HOLDCLEAR, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        } finally {
            if (!finished) {
                taskService.finish(SESSION_FAILED_HOLDCLEAR, ScheduledTaskService.RESULT_SUCCESS, summary, start);
            }
        }
    }

    /**
     * 消费者购物态开门超时：自动关会话并释放设备占用（与 DOOR_OPEN_TOO_LONG 告警阈值对齐）。
     */
    @Scheduled(fixedRate = 60_000, initialDelay = 50000)
    public void expireStaleConsumerShoppingSessions() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(SESSION_DOOR_OPEN_EXPIRE, 600)) {
            return;
        }
        boolean failed = false;
        String summary = "本次无开门超时购物会话";
        int failures = 0;
        try {
            Instant cutoff = Instant.now().minus(sessionExpireProperties.consumerDoorOpenMinutes(), ChronoUnit.MINUTES);
            int closed = 0;
            for (ShoppingSession s : repository.findByStateAndOpenTimeBefore(
                    SessionState.SHOPPING, cutoff, 500)) {
                if (DeviceValidationService.isNonConsumerSession(s)) {
                    continue;
                }
                // 2026-12-15 审查 P1-3：逐会话独立事务 + 逐条 catch —— 单会话失败不得回滚整批。
                try {
                    if (self.expireOneStaleConsumerShoppingSession(s.getSessionId(), cutoff)) {
                        closed++;
                        releasePreauthAfterCommit(s);
                    }
                } catch (Exception one) {
                    failures++;
                    log.error("expire consumer shopping failed {}", SessionLogContext.of(s), one);
                }
            }
            if (closed > 0) {
                summary = "关闭开门超时购物会话 " + closed + " 个";
            }
            if (failures > 0) {
                summary = (closed > 0 ? summary : "本次关闭开门超时购物会话 0 个") + ", failures=" + failures;
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(SESSION_DOOR_OPEN_EXPIRE, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(SESSION_DOOR_OPEN_EXPIRE,
                        failures > 0 ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS,
                        summary, start);
            }
        }
    }

    /** 识别/结算长时间无结果：转争议，避免占柜机与前端一直卡在「识别中」。 */
    @Scheduled(fixedRate = 60_000, initialDelay = 55000)
    public void expireStaleRecognizingSessions() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(SESSION_RECOGNIZING_EXPIRE, 600)) {
            return;
        }
        boolean failed = false;
        int failures = 0;
        String summary = "本次无识别超时会话";
        try {
            Instant cutoff = Instant.now().minus(sessionExpireProperties.recognizingMinutes(), ChronoUnit.MINUTES);
            int upgraded = 0;
            for (ShoppingSession s : repository.findByStateInAndUpdatedAtBefore(
                    List.of(SessionState.RECOGNIZING, SessionState.WAITING_UPLOAD, SessionState.SETTLING),
                    cutoff, 500)) {
                try {
                    // 2026-12-15 审查 P1-3：逐会话体必须经 self 代理拿独立事务。
                    // 原先虽有 per-session catch，但方法级事务已把共享物理事务标成 rollback-only，
                    // catch 救不回 —— 提交时仍抛 UnexpectedRollbackException，整批回滚。
                    if (self.upgradeStaleRecognizingSession(s, cutoff)) {
                        upgraded++;
                        // 提交后释放预授权（补货会话无冻结，releaseIfFrozen 内部判 FROZEN 才动，空转）。
                        releasePreauthAfterCommit(s);
                    }
                } catch (Exception sessionEx) {
                    // M14：单会话失败不再吞掉，计入 failures 并反映到任务状态
                    failures++;
                    log.warn("识别超时升级失败 {}", SessionLogContext.of(s), sessionEx);
                }
            }
            if (upgraded > 0) {
                summary = "识别超时升级 " + upgraded + " 个会话";
            }
            if (failures > 0) {
                summary = (upgraded > 0 ? summary : "本次识别超时升级 0 个会话") + ", failures=" + failures;
            }
        } catch (Exception e) {
            failed = true;
            taskService.finish(SESSION_RECOGNIZING_EXPIRE, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            throw e;
        } finally {
            if (!failed) {
                taskService.finish(SESSION_RECOGNIZING_EXPIRE,
                        failures > 0 ? ScheduledTaskService.RESULT_FAILED : ScheduledTaskService.RESULT_SUCCESS, summary, start);
            }
        }
    }

    /**
     * 识别超时升级：与会话清理路径一致——先抢 session:life 分布式锁 + findByIdForUpdate 行锁重查，
     * 再做状态迁移；抢锁失败跳过本会话（下轮重扫），行锁内重查后不满足超时条件同样跳过（C08）。
     *
     * <p>2026-12-15 审查 P1-3：**逐会话独立事务**（必须经 {@code self.} 代理进入）。行锁
     * {@code findByIdForUpdate} 需要事务才锁得住，且单个会话失败不得回滚同批其它会话。
     */
    @Transactional
    boolean upgradeStaleRecognizingSession(ShoppingSession session, Instant cutoff) {
        if (!distributedLockService.tryLock(SessionService.sessionLifeLockKey(session.getSessionId()), 30, 0)) {
            log.debug("expire recognizing skipped busy session={}", session.getSessionId());
            return false;
        }
        // 第10轮批次2：30s 租约加心跳续租，处置（争议单/异常卡）超租约不被迟到识别接管双跑
        java.util.concurrent.ScheduledFuture<?> heartbeat = distributedLockService
                .startHeartbeat(SessionService.sessionLifeLockKey(session.getSessionId()), 30);
        try {
            ShoppingSession locked = repository.findByIdForUpdate(session.getSessionId()).orElse(null);
            if (locked == null) {
                return false;
            }
            Instant anchor = resolveRecognizingAnchor(locked);
            if (anchor == null || !anchor.isBefore(cutoff)) {
                return false;
            }
            if (DeviceValidationService.isRestockSession(locked)) {
                closeStaleRestockRecognizing(locked);
                return true;
            }
            upgradeConsumerRecognizingTimeout(locked);
            return true;
        } finally {
            distributedLockService.unlockAfterTransaction(
                    SessionService.sessionLifeLockKey(session.getSessionId()), heartbeat);
        }
    }

    private static Instant resolveRecognizingAnchor(ShoppingSession session) {
        if (session.getCloseTime() != null) {
            return session.getCloseTime();
        }
        if (session.getUpdatedAt() != null) {
            return session.getUpdatedAt();
        }
        return session.getCreatedAt();
    }

    private void upgradeConsumerRecognizingTimeout(ShoppingSession session) {
        SessionState from = session.getState();
        // C09：预授权冻结在**本事务提交后**由调用方释放（releasePreauthAfterCommit）。
        // 放在本事务里 catch 不住 —— releaseIfFrozen 是 REQUIRED，抛错即把本会话事务标成
        // rollback-only，catch 之后提交仍炸 UnexpectedRollbackException，状态迁移被一起回滚。
        CabinetOrder order = orderRepository.findBySessionId(session.getSessionId()).orElse(null);
        if (order != null) {
            session.setOrderId(order.getOrderId());
            String reason = "订单已产生（" + order.getStatus() + "），结算收尾未完成，请人工核对";
            session.setFailReason(reason);
            if (from.canTransitionTo(SessionState.DISPUTED)) {
                sessionService.transition(session, SessionState.DISPUTED);
                try {
                    disputeService.createTimeoutTicket(session, reason);
                } catch (Exception ticketEx) {
                    log.warn("已扣款会话争议单创建失败 {}", SessionLogContext.of(session), ticketEx);
                }
            } else {
                sessionService.transition(session, SessionState.FAILED);
            }
            opsExceptionService.report("SETTLEMENT_FINALIZE_PENDING", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            session.getDeviceId(), session.getSessionId(), order.getOrderId(), session.getUserId()),
                    "已扣款会话结算收尾未完成", reason);
            log.warn("settling timeout with existing order {} from={} order={} status={}",
                    SessionLogContext.of(session), from, order.getOrderId(), order.getStatus());
            return;
        }
        String failReason = "识别超时，已转人工审核，本次暂未扣款";
        if (from.canTransitionTo(SessionState.DISPUTED)) {
            session.setFailReason(failReason);
            sessionService.transition(session, SessionState.DISPUTED);
            try {
                disputeService.createTimeoutTicket(session, failReason);
            } catch (Exception ticketEx) {
                log.warn("超时争议单创建失败 {}", SessionLogContext.of(session), ticketEx);
            }
        } else if (from.canTransitionTo(SessionState.FAILED)) {
            session.setFailReason("识别超时");
            sessionService.transition(session, SessionState.FAILED);
        } else {
            session.setFailReason("识别超时");
            sessionService.transition(session, SessionState.FAILED);
        }
        opsExceptionService.report("RECOGNITION_TIMEOUT", "HIGH", new OpsExceptionService.ExceptionReport.ExceptionRefs(session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()), "识别超时", "关门后超过10分钟未完成识别结算");
        log.warn("识别超时会话已升级 {} from={} to={}",
                SessionLogContext.of(session), from, session.getState());
    }

    private void closeStaleRestockRecognizing(ShoppingSession session) {
        session.setFailReason("补货识别超时自动关闭");
        if (session.getCloseTime() == null) {
            session.setCloseTime(Instant.now());
        }
        sessionService.transition(session, SessionState.COMPLETED);
        opsExceptionService.report("RESTOCK_RECOGNITION_TIMEOUT", "MEDIUM", new OpsExceptionService.ExceptionReport.ExceptionRefs(session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()), "补货识别超时", "补货关门后超过10分钟未完成货道快照");
        log.warn("restock recognizing session expired {}", SessionLogContext.of(session));
    }

    /**
     * 超时开门会话：加会话锁 + 行锁后再取消，避免与并发结算/关门竞态误杀。
     * 抢锁失败则跳过本轮，下一趟调度再试。
     *
     * <p>2026-12-15 审查 P1-3：**逐会话独立事务**（必须经 {@code self.} 代理进入）。
     * {@code releaseIfFrozen} 抛 409/412 时只回滚本会话，不再连累整批；
     * 释放失败也不阻断取消（否则该会话永远占队头、柜机永久被占），改记 error + 报异常留痕，
     * 与识别超时/开门超时路径（C09）同口径。
     */
    @Transactional
    boolean expireOneStaleOpeningSession(String sessionId, Instant cutoff) {
        if (!distributedLockService.tryLock(SessionService.sessionLifeLockKey(sessionId), 30, 0)) {
            log.debug("expire opening skipped busy session={}", sessionId);
            return false;
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat = distributedLockService
                .startHeartbeat(SessionService.sessionLifeLockKey(sessionId), 30);
        try {
            ShoppingSession locked = repository.findByIdForUpdate(sessionId).orElse(null);
            if (locked == null) {
                return false;
            }
            if (locked.getState() != SessionState.OPENING && locked.getState() != SessionState.CREATED) {
                return false;
            }
            if (locked.getCreatedAt() != null && locked.getCreatedAt().isAfter(cutoff)) {
                return false;
            }
            // 预授权释放**不在本事务内**做：releaseIfFrozen 是 REQUIRED @Transactional，在本事务里
            // 抛错会把本会话事务标成 rollback-only（catch 救不回），会话取消被一起回滚 ⇒ 该会话
            // 永远占队头。改为提交后由调用方释放（见 releasePreauthAfterCommit）。
            // 2026-11-12 用户意图明确：判杀语义=「设备异常，取消开门并提示用户」。此前不写
            // failReason（DB 实证为空），前端只能展示笼统的「会话已取消」，设备异常被掩盖。
            locked.setFailReason("设备响应超时，本次开门已取消");
            sessionService.transition(locked, SessionState.CANCELLED);
            opsExceptionService.report(
                    "OPEN_TIMEOUT",
                    "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            locked.getDeviceId(), locked.getSessionId(), locked.getOrderId(), locked.getUserId()),
                    "开门超时",
                    "开门命令在 " + sessionExpireProperties.openingSeconds() + " 秒内未得到设备响应，判定设备异常");
            log.warn("opening session expired {}", SessionLogContext.of(locked));
            return true;
        } finally {
            distributedLockService.unlockAfterTransaction(
                    SessionService.sessionLifeLockKey(sessionId), heartbeat);
        }
    }

    /** 2026-12-15 审查 P1-3：逐会话独立事务（必须经 {@code self.} 代理进入）。 */
    @Transactional
    boolean expireOneStaleRestockSession(String sessionId, Instant cutoff) {
        if (!distributedLockService.tryLock(SessionService.sessionLifeLockKey(sessionId), 30, 0)) {
            log.debug("expire restock skipped busy session={}", sessionId);
            return false;
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat = distributedLockService
                .startHeartbeat(SessionService.sessionLifeLockKey(sessionId), 30);
        try {
            ShoppingSession locked = repository.findByIdForUpdate(sessionId).orElse(null);
            if (locked == null) {
                return false;
            }
            if (locked.getState() != SessionState.SHOPPING && locked.getState() != SessionState.WAITING_UPLOAD) {
                return false;
            }
            if (!DeviceValidationService.isRestockSession(locked)) {
                return false;
            }
            if (locked.getUpdatedAt() != null && locked.getUpdatedAt().isAfter(cutoff)) {
                return false;
            }
            locked.setFailReason("补货会话超时自动关闭");
            if (locked.getCloseTime() == null) {
                locked.setCloseTime(Instant.now());
            }
            sessionService.transition(locked, SessionState.CANCELLED);
            opsExceptionService.report(
                    "RESTOCK_SESSION_TIMEOUT",
                    "MEDIUM",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            locked.getDeviceId(), locked.getSessionId(), locked.getOrderId(), locked.getUserId()),
                    "补货会话超时",
                    "补货开门后超过" + sessionExpireProperties.restockShoppingMinutes() + "分钟未结束");
            log.warn("restock shopping session expired {}", SessionLogContext.of(locked));
            return true;
        } finally {
            distributedLockService.unlockAfterTransaction(
                    SessionService.sessionLifeLockKey(sessionId), heartbeat);
        }
    }

    /**
     * 消费者购物开门超时：加会话锁 + 行锁后转人工审核（F2 免单旁路修复）。
     * 对齐识别超时路径（C09）：释放预授权冻结 → 转 DISPUTED → 开超时争议单——
     * 避免取货后拖住门不开即免单；货品核验后由人工裁定补扣或放行。
     *
     * <p>2026-12-15 审查 P1-3：**逐会话独立事务**（必须经 {@code self.} 代理进入）。
     */
    @Transactional
    boolean expireOneStaleConsumerShoppingSession(String sessionId, Instant cutoff) {
        if (!distributedLockService.tryLock(SessionService.sessionLifeLockKey(sessionId), 30, 0)) {
            log.debug("expire consumer shopping skipped busy session={}", sessionId);
            return false;
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat = distributedLockService
                .startHeartbeat(SessionService.sessionLifeLockKey(sessionId), 30);
        try {
            ShoppingSession locked = repository.findByIdForUpdate(sessionId).orElse(null);
            if (locked == null) {
                return false;
            }
            if (locked.getState() != SessionState.SHOPPING) {
                return false;
            }
            if (DeviceValidationService.isNonConsumerSession(locked)) {
                return false;
            }
            if (locked.getOpenTime() != null && locked.getOpenTime().isAfter(cutoff)) {
                return false;
            }
            // C09 同款：预授权冻结在**本事务提交后**由调用方释放（releasePreauthAfterCommit）。
            // 放在本事务里 catch 不住 —— releaseIfFrozen 是 REQUIRED，抛错即把本会话事务标成
            // rollback-only，状态迁移被一起回滚，该会话永远占队头。
            locked.setFailReason("开门超时自动关闭（超过" + sessionExpireProperties.consumerDoorOpenMinutes() + "分钟未关门），已转人工审核");
            if (locked.getCloseTime() == null) {
                locked.setCloseTime(Instant.now());
            }
            boolean disputed = false;
            if (locked.getState().canTransitionTo(SessionState.DISPUTED)) {
                try {
                    sessionService.transition(locked, SessionState.DISPUTED);
                    disputed = true;
                } catch (Exception transitionEx) {
                    log.error("开门超时转 DISPUTED 失败，回退 CANCELLED sessionId={}", locked.getSessionId(), transitionEx);
                }
            }
            if (disputed) {
                try {
                    disputeService.createTimeoutTicket(locked,
                            "开门超时未关门，核验后人工结算");
                } catch (Exception ticketEx) {
                    log.warn("开门超时争议单创建失败 {}", SessionLogContext.of(locked), ticketEx);
                }
            } else {
                sessionService.transition(locked, SessionState.CANCELLED);
            }
            opsExceptionService.report(
                    "DOOR_OPEN_TOO_LONG",
                    "CRITICAL",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            locked.getDeviceId(), locked.getSessionId(), locked.getOrderId(), locked.getUserId()),
                    "柜门长时间未关闭",
                    "柜门开启超过 " + sessionExpireProperties.consumerDoorOpenMinutes()
                            + " 分钟，已自动关闭会话并转人工审核");
            opsExceptionService.resolveSystem(
                    "DOOR_OPEN_TOO_LONG",
                    locked.getSessionId(),
                    "开门超时已自动关闭会话并转人工审核");
            log.warn("consumer shopping session expired {}", SessionLogContext.of(locked));
            return true;
        } finally {
            distributedLockService.unlockAfterTransaction(
                    SessionService.sessionLifeLockKey(sessionId), heartbeat);
        }
    }
}

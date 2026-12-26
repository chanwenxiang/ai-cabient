package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.common.dto.CreateSessionRequest;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.util.BizIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 消费者开门短事务：会话落库与开门失败回滚预授权。
 * <p>状态迁移与 DTO 映射委托 {@link SessionService}，避免行为漂移。</p>
 */
@Service
public class SessionOpenService {
    private static final Logger log = LoggerFactory.getLogger(SessionOpenService.class);
    /** C10：开门失败释放预授权失败时的运营告警类型。 */
    static final String ALERT_OPEN_DOOR_PREAUTH_RELEASE_FAILED = "OPEN_DOOR_PREAUTH_RELEASE_FAILED";

    private final ShoppingSessionMapper repository;
    private final UserValidationService userValidationService;
    private final DeviceValidationService deviceValidationService;
    private final MerchantOpsPolicyService opsPolicyService;
    private final ConsumerPreauthService consumerPreauthService;
    private final DisplaySnapshotHelper displaySnapshotHelper;
    private final SessionService sessionService;
    private final DistributedLockService distributedLockService;
    private final OpsAlertDispatcher opsAlertDispatcher;
    private final PayScoreService payScoreService;
    private PriceSnapshotService priceSnapshotService;
    /** 经 Spring 代理调用本类 @Transactional 短事务，避免自调用失效；单测未注入时回落 this。 */
    private SessionOpenService self;
    private PayChannelCircuitBreaker payChannelCircuitBreaker;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSelf(@Lazy SessionOpenService self) {
        this.self = self;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPayChannelCircuitBreaker(PayChannelCircuitBreaker payChannelCircuitBreaker) {
        this.payChannelCircuitBreaker = payChannelCircuitBreaker;
    }

    private SessionOpenService selfOrThis() {
        return self != null ? self : this;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPriceSnapshotService(PriceSnapshotService priceSnapshotService) {
        this.priceSnapshotService = priceSnapshotService;
    }

    /**
     * 第五轮路A 全局停售闸（L-13 强注入）：setter 免改构造器（单测直构多），但
     * {@code @Autowired} 必填 + 启动断言 + 调用期 fail-closed 三重兜底——此前
     * {@code required=false} + null 跳过意味着 bean 缺失/扫描遗漏时停售闸静默失效
     * （fail-open），平台刹车形同虚设。无循环依赖：GlobalSalesStopService 只依赖
     * SystemConfig/Announcement/AdminAudit，均不回指本类（SystemConfigService 对
     * GlobalSalesStopService 的回指是 @Lazy setter，不构成构造环）。
     */
    private GlobalSalesStopService globalSalesStopService;

    @org.springframework.beans.factory.annotation.Autowired
    void setGlobalSalesStopService(GlobalSalesStopService globalSalesStopService) {
        this.globalSalesStopService = globalSalesStopService;
    }

    @jakarta.annotation.PostConstruct
    void assertGlobalSalesStopWired() {
        if (globalSalesStopService == null) {
            throw new IllegalStateException(
                    "GlobalSalesStopService 未注入：全局停售闸缺失，拒绝启动（fail-closed）");
        }
    }

    private void assertSalesAllowed() {
        if (globalSalesStopService == null) {
            // 直构未注入（绕过 Spring）时同样 fail-closed，绝不静默放行开门。
            throw new IllegalStateException(
                    "GlobalSalesStopService 未注入：全局停售闸缺失，拒绝开门（fail-closed）");
        }
        globalSalesStopService.assertSalesAllowed();
    }

    public SessionOpenService(ShoppingSessionMapper repository,
                              UserValidationService userValidationService,
                              DeviceValidationService deviceValidationService,
                              MerchantOpsPolicyService opsPolicyService,
                              ConsumerPreauthService consumerPreauthService,
                              DisplaySnapshotHelper displaySnapshotHelper,
                              @Lazy SessionService sessionService,
                              DistributedLockService distributedLockService,
                              OpsAlertDispatcher opsAlertDispatcher,
                              PayScoreService payScoreService) {
        this.repository = repository;
        this.userValidationService = userValidationService;
        this.deviceValidationService = deviceValidationService;
        this.opsPolicyService = opsPolicyService;
        this.consumerPreauthService = consumerPreauthService;
        this.displaySnapshotHelper = displaySnapshotHelper;
        this.sessionService = sessionService;
        this.distributedLockService = distributedLockService;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.payScoreService = payScoreService;
    }

    /** 进行中会话的守卫窗口（分钟）：超过则视为卡死会话，不再拦新开门。 */
    private static final long INFLIGHT_GUARD_MINUTES = 30;

    /**
     * 开门三段式（渠道 HTTP 移出事务）：
     * ① 短事务落 CREATED 会话（校验/守卫/价目快照）；
     * ② 事务外调支付渠道建单（熔断保护，失败/熔断降级余额冻结，不再直接拒开门）；
     * ③ 短事务冻结（或跳过）+ 转 OPENING。
     * ③ 失败走补偿：标记会话 FAILED 释放冻结，并取消已建的支付分单，防双收/悬空单。
     * <p>残余：{@code PayScoreService.openServiceOrderForShopping} 自身仍是
     * {@code @Transactional} 且 HTTP 在其事务内（该文件属支付分并行路，本路不改）；
     * 本次已把会话/冻结的长事务与行锁从渠道等待中摘出，渠道事务只剩建单本身。</p>
     */
    public SessionDto persistConsumerOpeningSession(Long userId, CreateSessionRequest request) {
        ShoppingSession session = selfOrThis().persistCreatedSession(userId, request);
        boolean passwordFree = openPayScoreOrderOutsideTx(session, request);
        try {
            return selfOrThis().finalizeOpeningSession(session.getSessionId(), passwordFree);
        } catch (RuntimeException e) {
            compensateFailedOpening(session.getSessionId(), passwordFree);
            throw e;
        }
    }

    /**
     * 事务外渠道建单 + 熔断降级。返回 true = 已有支付分单（跳过余额冻结，判据与结算同源）；
     * 熔断打开或渠道失败返回 false 降级余额路径，最终由冻结闸（余额不足 412）决定能否开门。
     */
    private boolean openPayScoreOrderOutsideTx(ShoppingSession session, CreateSessionRequest request) {
        // 纠纷降级用户不建支付分单、强制余额冻结（与 validateCanOpenDoor 的余额闸同源判据）；
        // 返回 false 后 finalizeOpeningSession 走 freezeForOpen(session, false) 真冻结。
        if (userValidationService.isDisputeDegraded(session.getUserId())) {
            log.info("dispute degraded user, skip payscore order and force balance freeze session={}",
                    session.getSessionId());
            return false;
        }
        if (payChannelCircuitBreaker != null && !payChannelCircuitBreaker.tryAcquire()) {
            log.warn("pay channel circuit open, degrade to balance freeze session={} device={}",
                    session.getSessionId(), request.deviceId());
            return false;
        }
        try {
            payScoreService.openServiceOrderForShopping(session,
                    consumerPreauthService.resolvePreauthCents(request.deviceId()));
            if (payChannelCircuitBreaker != null) {
                payChannelCircuitBreaker.recordSuccess();
            }
            return payScoreService.hasOpenWechatOrderForSession(session.getSessionId());
        } catch (RuntimeException e) {
            if (payChannelCircuitBreaker != null) {
                payChannelCircuitBreaker.recordFailure();
            }
            log.warn("payscore open failed, degrade to balance freeze session={} err={}",
                    session.getSessionId(), e.getMessage());
            // 补偿：渠道可能已建单但本地落库失败/状态不明——本地有单则取消，
            // 避免降级余额冻结后结算再走支付分双收；本地无单时取消为 no-op。
            try {
                if (payScoreService.hasOpenWechatOrderForSession(session.getSessionId())) {
                    payScoreService.cancelWechatOrderForSession(session.getSessionId(),
                            "开门支付渠道失败，降级余额冻结");
                }
            } catch (RuntimeException cancelEx) {
                log.error("payscore cancel after degrade failed session={}",
                        session.getSessionId(), cancelEx);
            }
            return false;
        }
    }

    /** ③ 短事务：行锁复读 CREATED 会话，冻结判据落定后转 OPENING。 */
    @Transactional
    public SessionDto finalizeOpeningSession(String sessionId, boolean passwordFree) {
        ShoppingSession session = repository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "开门会话不存在"));
        if (session.getState() != SessionState.CREATED) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "开门会话状态已变化: " + session.getState());
        }
        // 第五轮路A：停售在建会话与收尾之间开启时在此拦截，调用方补偿标 FAILED+取消支付分单
        assertSalesAllowed();
        consumerPreauthService.freezeForOpen(session, passwordFree);
        sessionService.transition(session, SessionState.OPENING);
        return sessionService.toDto(session);
    }

    /** 开门收尾失败补偿：会话标 FAILED（内含释放冻结）+ 取消支付分单；各自失败只记日志。 */
    private void compensateFailedOpening(String sessionId, boolean passwordFree) {
        if (passwordFree) {
            try {
                payScoreService.cancelWechatOrderForSession(sessionId, "开门收尾失败");
            } catch (RuntimeException e) {
                log.error("payscore cancel on opening compensation failed session={}", sessionId, e);
            }
        }
        try {
            selfOrThis().markOpenDoorFailed(sessionId, "开门支付/冻结失败");
        } catch (RuntimeException e) {
            log.error("mark open door failed on compensation failed session={}", sessionId, e);
        }
    }

    /** ① 短事务：只落 CREATED 会话状态，不做任何渠道 HTTP。 */
    @Transactional
    public ShoppingSession persistCreatedSession(Long userId, CreateSessionRequest request) {
        // 幂等重放先查（2026-12-24 落码自审）：同键已有会话时绝不能落到 inflight 守卫
        // 抛 412、也不能撞唯一键抛 500——抛 409 回放信号，由 SessionService 捕获后
        // 按 validateIdempotentReplay 返回已有会话（OPENING/SHOPPING 原样返回，
        // CREATED 提示稍后重试，已结束/键被他人占用明确 409）。
        String replayKey = normalizeIdempotencyKey(request.idempotencyKey());
        if (replayKey != null) {
            var existing = repository.findByIdempotencyKey(replayKey);
            if (existing.isPresent()) {
                ShoppingSession found = existing.get();
                if (!found.getUserId().equals(userId)
                        || !found.getDeviceId().equalsIgnoreCase(request.deviceId())) {
                    throw new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.CONFLICT,
                            "幂等键已用于其他开门请求");
                }
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "开门请求已受理（幂等重放），请勿重复提交");
            }
        }
        // 第五轮路A：全局停售闸在一切校验/落库之前（补货不走本入口，不受影响）
        assertSalesAllowed();
        String entryChannel = resolveEntryChannel(request.entryChannel());
        userValidationService.validateCanOpenDoor(userId, request.deviceId(), entryChannel);
        // 🔴 2026-12-07（用户实测场景触发）：**已有进行中会话时禁止再开新门**。
        // 原来只靠 idempotencyKey 去重 —— 同一 key 才复用，换了 key（前端重新点开门/换设备）就会
        // 新建第二个会话 ⇒ 双冻结、双结算、库存重复扣。余额不足时这洞被"余额拦截"掩盖，
        // 余额充足就会真出问题（用户问"扣完 3 元后返回再点开门会怎样"时发现）。
        // 守卫窗口 30 分钟：覆盖正常取货时长；超窗视为卡死会话，交给既有超时收敛任务处理。
        // 守卫状态含 CREATED：会话先以 CREATED 落库再转 OPENING，只查 OPENING/SHOPPING 时
        // 「已落库未转态」的窗口（及转态失败残留的 CREATED）不拦人，同用户可再开第二柜。
        // 先查后插的竞态由调用方 SessionService 的用户级开门锁串行化消除（锁跨事务提交），
        // 本方法不得被绕过用户锁直接调用新增开门入口。
        ShoppingSession inflight = repository.findFirstByUserIdAndStateInOrderByCreatedAtDesc(userId,
                java.util.List.of(SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING)).orElse(null);
        if (inflight != null && inflight.getCreatedAt() != null
                && inflight.getCreatedAt().isAfter(java.time.Instant.now().minus(
                        INFLIGHT_GUARD_MINUTES, java.time.temporal.ChronoUnit.MINUTES))) {
            boolean sameDevice = request.deviceId() != null && request.deviceId().equals(inflight.getDeviceId());
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.PRECONDITION_FAILED,
                    sameDevice
                            ? "您有一笔正在进行的取货，请先关门完成结算后再开门"
                            : "您有一笔正在进行的取货（其他柜机），请先完成该笔后再开新柜");
        }
        deviceValidationService.requireDevice(request.deviceId());
        deviceValidationService.ensureDeviceAvailable(request.deviceId());
        opsPolicyService.requireInflightCapacity(request.deviceId());

        ShoppingSession session = new ShoppingSession();
        session.setSessionId(BizIds.nextNumeric());
        session.setUserId(userId);
        session.setDeviceId(request.deviceId());
        displaySnapshotHelper.applySessionDeviceName(session);
        session.setState(SessionState.CREATED);
        session.setEntryChannel(entryChannel);
        session.setPreferredCouponId(request.preferredCouponId());
        session.setIdempotencyKey(normalizeIdempotencyKey(request.idempotencyKey()));
        // 先强制写入唯一幂等键，再改变状态和下发开门命令。并发重复请求会在这里失败，
        // 不会出现两个事务都先向同一台柜机发送开门命令、最后才在提交时发现冲突。
        // 开门锁定价目快照：结算按快照目录价，商户中途改价不影响本会话。
        // 抓取失败不阻断开门（结算回落现价+告警计数），避免价目查询抖动锁死柜机。
        if (priceSnapshotService != null) {
            try {
                session.setPriceSnapshotJson(priceSnapshotService.capture(request.deviceId()));
            } catch (Exception e) {
                log.warn("price snapshot capture failed device={} session={}", request.deviceId(), session.getSessionId(), e);
            }
        }
        repository.saveAndFlush(session);

        // F3b 判据不变：冻结与否只看「本次会话是否真的创建了微信支付分单」
        // （openPayScoreOrderOutsideTx 建单后读 hasOpenWechatOrderForSession，
        // 与结算侧 OrderPaymentService#shouldCompleteWeChatPayScore 同源）。
        // 变化仅在时序：建单移出本事务，渠道失败降级余额冻结而非整单回滚拒开门。
        return session;
    }

    /**
     * 开门失败标记（C10）：与会话清理路径一致——先抢 session:life 分布式锁 + findByIdForUpdate
     * 行锁重查，transition 前做状态 CAS；抢锁失败说明有并发迁移在处理，跳过交给超时清扫兜底。
     */
    @Transactional
    public void markOpenDoorFailed(String sessionId, String failReason) {
        markOpenDoorFailed(sessionId, failReason, null);
    }

    /** AU-060：reportingDeviceId 非空时须与会话绑定设备一致（将邑转发链透传 token deviceId）。 */
    @Transactional
    public void markOpenDoorFailed(String sessionId, String failReason, String reportingDeviceId) {
        markOpenDoorFailedInternal(sessionId, failReason, reportingDeviceId, false);
    }

    /**
     * 设备明确上报“拉门失败”。若此前只有解锁 ACK 把消费会话救到 SHOPPING，
     * 该信号可撤销假开门；已确认物理拉门的会话仍忽略迟到的失败信号。
     */
    @Transactional
    public void markPullFailed(String sessionId, String failReason, String reportingDeviceId) {
        markOpenDoorFailedInternal(sessionId, failReason, reportingDeviceId, true);
    }

    private void markOpenDoorFailedInternal(String sessionId, String failReason,
                                            String reportingDeviceId, boolean explicitPullFailure) {
        if (!distributedLockService.tryLock(SessionService.sessionLifeLockKey(sessionId), 30, 0)) {
            log.warn("mark open door failed skipped busy session={}", sessionId);
            return;
        }
        try {
            ShoppingSession session = repository.findByIdForUpdate(sessionId).orElse(null);
            if (session == null) {
                return;
            }
            // AU-060：设备上报面归属校验——转发链带 deviceId 时，非会话绑定设备的
            // open-failed 一律拒绝（对齐 door-event 的 DEVICE_MISMATCH 口径）。
            if (reportingDeviceId != null && !reportingDeviceId.equals(session.getDeviceId())) {
                log.warn("mark open door failed DEVICE_MISMATCH session={} bound={} reported={}",
                        sessionId, session.getDeviceId(), reportingDeviceId);
                return;
            }
            boolean earlyState = session.getState() == SessionState.CREATED
                    || session.getState() == SessionState.OPENING;
            boolean pullFailedAfterUnlockOnly = explicitPullFailure
                    && session.getState() == SessionState.SHOPPING
                    && !session.isPhysicalOpenConfirmed()
                    && !DeviceValidationService.isNonConsumerSession(session);
            // 普通 ACK 超时仍只允许早期态，避免误杀已物理开门/识别中的会话；
            // 只有设备明确 pull-fail 才可回收“仅解锁未拉门”的救援会话。
            if (!earlyState && !pullFailedAfterUnlockOnly) {
                log.info("mark open door failed skipped state={} session={} physicalOpenConfirmed={}",
                        session.getState(), sessionId, session.isPhysicalOpenConfirmed());
                return;
            }
            session.setFailReason(failReason);
            sessionService.transition(session, SessionState.FAILED);
            try {
                consumerPreauthService.releaseIfFrozen(session);
            } catch (Exception e) {
                log.error("release preauth after open fail session={}", sessionId, e);
                try {
                    opsAlertDispatcher.send(ALERT_OPEN_DOOR_PREAUTH_RELEASE_FAILED,
                            "开门失败后预授权释放失败",
                            "sessionId=" + sessionId + " device=" + session.getDeviceId()
                                    + " userId=" + session.getUserId() + "，需人工核对预授权",
                            java.util.Map.of("sessionId", sessionId,
                                    "deviceId", String.valueOf(session.getDeviceId())));
                } catch (Exception alertEx) {
                    log.error("ops alert failed type={} session={}",
                            ALERT_OPEN_DOOR_PREAUTH_RELEASE_FAILED, sessionId, alertEx);
                }
            }
        } finally {
            distributedLockService.unlock(SessionService.sessionLifeLockKey(sessionId));
        }
    }

    /** 入口渠道只认扫码/显式传入；不再回落到用户持久偏好（2026-11-17 拍板移除偏好）。 */
    private String resolveEntryChannel(String requested) {
        return PayChannels.normalizeEntryChannel(requested);
    }

    private static String normalizeIdempotencyKey(String key) {
        if (key == null || key.isBlank()) return null;
        return key.trim();
    }
}

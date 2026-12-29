package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.common.dto.CreateSessionRequest;
import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.dto.GravityDeltaRequest;
import com.aicabinet.common.dto.LiveCartDto;
import com.aicabinet.common.dto.LiveCartUpdateRequest;
import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.dto.SessionCartRequest;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.util.BizIds;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.event.DomainEventPublisher;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
@Service
public class SessionService {
    private static final String DEVICEID = "deviceId";

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private static final EnumSet<SessionState> ACTIVE_STATES = EnumSet.of(
            SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING,
            SessionState.WAITING_UPLOAD, SessionState.RECOGNIZING, SessionState.SETTLING);

    private final ShoppingSessionMapper repository;
    private final DeviceServiceClient deviceClient;
    private final UserValidationService userValidationService;
    private final DeviceValidationService deviceValidationService;
    private final SettlementService settlementService;
    private final CabinetMetrics cabinetMetrics;
    private final DomainEventPublisher domainEventPublisher;
    private final GravitySettlementHelper gravityHelper;
    private final SessionOpenService sessionOpenService;
    private final SessionRestockService sessionRestockService;
    private final SessionDoorService sessionDoorService;
    private final SessionSettleService sessionSettleService;
    private final SessionLiveCartService sessionLiveCartService;
    private final SessionService self;
    private final UserInfoMapper userInfoRepository;
    private final CabinetOrderMapper orderRepository;
    private final ConsumerPreauthService consumerPreauthService;
    private final DistributedLockService distributedLockService;
    private final LockHeartbeat lifeLockHeartbeat;
    private final DisplaySnapshotHelper displaySnapshotHelper;
    private final ApiRateLimitService apiRateLimitService;
    private final PayScoreOrderMapper payScoreOrderMapper;
    /**
     * 第五轮路A 全局停售闸（dev 测试入口同族对齐，防绕过；L-13 强注入）：setter 免改
     * 构造器（单测直构多），但 {@code @Autowired} 必填 + 启动断言 + 调用期
     * fail-closed——此前 {@code required=false} + null 跳过是 fail-open，bean 缺失时
     * dev 入口可绕过停售。无循环依赖：GlobalSalesStopService 不回指本类。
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

    public SessionService(ShoppingSessionMapper repository,
                          DeviceServiceClient deviceClient,
                          UserValidationService userValidationService,
                          DeviceValidationService deviceValidationService,
                          SettlementService settlementService,
                          CabinetMetrics cabinetMetrics,
                          DomainEventPublisher domainEventPublisher,
                          GravitySettlementHelper gravityHelper,
                          SessionOpenService sessionOpenService,
                          SessionRestockService sessionRestockService,
                          SessionDoorService sessionDoorService,
                          SessionSettleService sessionSettleService,
                          SessionLiveCartService sessionLiveCartService,
                          @Lazy SessionService self,
                          UserInfoMapper userInfoRepository,
                          CabinetOrderMapper orderRepository,
                          ConsumerPreauthService consumerPreauthService,
                          DistributedLockService distributedLockService,
                          DisplaySnapshotHelper displaySnapshotHelper,
                          ApiRateLimitService apiRateLimitService,
                          PayScoreOrderMapper payScoreOrderMapper) {
        this.repository = repository;
        this.deviceClient = deviceClient;
        this.userValidationService = userValidationService;
        this.deviceValidationService = deviceValidationService;
        this.settlementService = settlementService;
        this.cabinetMetrics = cabinetMetrics;
        this.domainEventPublisher = domainEventPublisher;
        this.gravityHelper = gravityHelper;
        this.sessionOpenService = sessionOpenService;
        this.sessionRestockService = sessionRestockService;
        this.sessionDoorService = sessionDoorService;
        this.sessionSettleService = sessionSettleService;
        this.sessionLiveCartService = sessionLiveCartService;
        this.self = self;
        this.userInfoRepository = userInfoRepository;
        this.orderRepository = orderRepository;
        this.consumerPreauthService = consumerPreauthService;
        this.distributedLockService = distributedLockService;
        this.lifeLockHeartbeat = new LockHeartbeat(distributedLockService, 60, 20,
                "session-life-lock-heartbeat");
        this.displaySnapshotHelper = displaySnapshotHelper;
        this.apiRateLimitService = apiRateLimitService;
        this.payScoreOrderMapper = payScoreOrderMapper;
    }

    /**
     * 无外层长事务：落库短事务与 MQTT 开门分离。
     *
     * <p>开门并发锁固定顺序（防死锁，全仓开门入口一致）：<b>用户锁 → 设备开门锁</b>，
     * 设备锁 {@code session:open:{deviceId}} 是叶锁——补货（任务锁 → 设备锁）、盘点、
     * 运维远程开门都只在它内侧做占柜校验+落库+下发，不再反向抢用户/任务锁。
     * 用户锁把「同用户双柜并发」串行化：守卫的先查后插（SessionOpenService）只在
     * 用户锁内才无竞态，且锁持有跨越落库事务提交（本方法无外层事务），第二笔进来时
     * 第一笔会话必已可见（OPENING），守卫必然命中。无用户锁时两柜设备锁互不相干，
     * 两笔都查不到对方未提交的会话 ⇒ 双开。</p>
     *
     * <p>幂等回放快路径保持无锁（既有会话原样返回，不抢任何开门锁）；快路径未命中后
     * 在双锁内<b>二次查幂等键</b>——同键并发双发时后到者在锁内看到先到者的会话走回放，
     * 不再撞唯一键或重复下发开门指令。</p>
     */
    public SessionDto createSession(Long userId, CreateSessionRequest request) {
        String idempotencyKey = normalizeIdempotencyKey(request.idempotencyKey());
        if (idempotencyKey != null) {
            var existing = repository.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                // R2-D7：回放命中就走不到 createSessionAndRequestOpen 里的那两道限流闸，
                // 原先等于给「刷回放」开了不限量的口子。这里补一道独立计数的闸
                // （不消耗新建会话配额，避免把正常超时重试判成刷量）。
                apiRateLimitService.assertSessionReplayAllowed(userId);
                return validateIdempotentReplay(userId, request.deviceId(), existing.get());
            }
        }
        return runWithUserOpenLock(userId, () -> runWithDeviceOpenLock(request.deviceId(), () -> {
            if (idempotencyKey != null) {
                var raced = repository.findByIdempotencyKey(idempotencyKey);
                if (raced.isPresent()) {
                    apiRateLimitService.assertSessionReplayAllowed(userId);
                    return validateIdempotentReplay(userId, request.deviceId(), raced.get());
                }
            }
            try {
                return createSessionAndRequestOpen(userId, request);
            } catch (ResponseStatusException | org.springframework.dao.DuplicateKeyException e) {
                // 幂等重放兜底（2026-12-24 落码自审）：同键会话在锁内二次查之后才落库时，
                // 下层会抛 409 回放信号 / inflight 412 / 唯一键冲突——此时先按幂等键复查，
                // 命中已有会话就原样返回（不重复下发开门指令），不把 412/500 透给客户端。
                // 非回放的 412（如另一笔不同键的进行中会话）查不到同键会话，原样抛出。
                boolean replaySignal = e instanceof org.springframework.dao.DuplicateKeyException
                        || ((ResponseStatusException) e).getStatusCode() == HttpStatus.CONFLICT
                        || ((ResponseStatusException) e).getStatusCode() == HttpStatus.PRECONDITION_FAILED;
                if (replaySignal && idempotencyKey != null) {
                    var existing = repository.findByIdempotencyKey(idempotencyKey);
                    if (existing.isPresent()) {
                        apiRateLimitService.assertSessionReplayAllowed(userId);
                        return validateIdempotentReplay(userId, request.deviceId(), existing.get());
                    }
                }
                throw e;
            }
        }));
    }

    private SessionDto createSessionAndRequestOpen(Long userId, CreateSessionRequest request) {
        // 会话创建与开门分计：防刷会话与防刷开门互补（风控小时开门上限仍生效）
        apiRateLimitService.assertSessionCreateAllowed(userId);
        apiRateLimitService.assertOpenDoorAllowed(userId, request.deviceId());
        SessionDto dto = sessionOpenService.persistConsumerOpeningSession(userId, request);
        try {
            deviceClient.requestOpenDoor(dto.sessionId(), request.deviceId(), userId, false);
        } catch (ResponseStatusException e) {
            sessionOpenService.markOpenDoorFailed(dto.sessionId(), "开门指令下发失败");
            // W-9：内部服务名/网关文案不抛消费者。5xx 一律换消费者文案（状态码保留，
            // 前端分类不变），原始原因只进日志；4xx 业务拒绝文案本就是消费者口径，原样保留。
            if (e.getStatusCode().is5xxServerError()) {
                log.error("open door dispatch failed session={} device={} status={} reason={}",
                        dto.sessionId(), request.deviceId(), e.getStatusCode(), e.getReason());
                throw new ResponseStatusException(e.getStatusCode(),
                        "开门指令下发失败，请稍后重试或联系客服", e);
            }
            throw e;
        } catch (Exception e) {
            sessionOpenService.markOpenDoorFailed(dto.sessionId(), "开门指令下发失败");
            log.error("open door dispatch failed session={} device={}",
                    dto.sessionId(), request.deviceId(), e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "开门指令下发失败，请稍后重试或联系客服", e);
        }
        return dto;
    }

    /**
     * 开发本地识别测试：创建会话并直接进入 SHOPPING，不下发 MQTT 开门指令。
     */
    /** 批次B：先抢锁再开事务，避免事务内等分布式锁占连接池（同 retryForOperations 范式）。
     * 锁序与正式开门一致：用户锁 → 设备开门锁。 */
    public SessionDto createSessionForDevTest(Long userId, CreateSessionRequest request) {
        return runWithUserOpenLock(userId, () -> runWithDeviceOpenLock(request.deviceId(),
                () -> self.doCreateSessionForDevTest(userId, request)));
    }

    @Transactional
    public SessionDto doCreateSessionForDevTest(Long userId, CreateSessionRequest request) {
        if (globalSalesStopService == null) {
            // 直构未注入（绕过 Spring）时同样 fail-closed，dev 入口不得绕过停售闸。
            throw new IllegalStateException(
                    "GlobalSalesStopService 未注入：全局停售闸缺失，拒绝开门（fail-closed）");
        }
        globalSalesStopService.assertSalesAllowed();
        String entryChannel = resolveEntryChannel(request.entryChannel());
        userValidationService.validateCanOpenDoor(userId, request.deviceId(), entryChannel);
        deviceValidationService.requireDevice(request.deviceId());
        deviceValidationService.ensureDeviceAvailable(request.deviceId());

        ShoppingSession session = new ShoppingSession();
        session.setSessionId(generateSessionId());
        session.setUserId(userId);
        session.setDeviceId(request.deviceId());
        displaySnapshotHelper.applySessionDeviceName(session);
        session.setState(SessionState.CREATED);
        session.setEntryChannel(entryChannel);
        session.setPreferredCouponId(request.preferredCouponId());
        repository.save(session);

        // F3b：开发测试通道从不创建支付分单（本方法没有 openServiceOrderForShopping），
        // 按统一判据「本次会话是否创建了支付分单」⇒ 恒为 false，必须冻结余额，
        // 否则用户只有支付宝签约时会跳过冻结、结算又没支付分单可收，应收落空。
        consumerPreauthService.freezeForOpen(session, false);

        transition(session, SessionState.OPENING);
        session.setOpenTime(Instant.now());
        transition(session, SessionState.SHOPPING);
        log.info("dev test session shopping session={} device={} channel={}",
                session.getSessionId(), request.deviceId(), entryChannel);
        return toDto(session);
    }

    /** 开发测试：将已有会话推进到 SHOPPING，便于模拟关门识别。 */
    @Transactional
    public SessionDto ensureShoppingForDevTest(String sessionId) {
        ShoppingSession session = repository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (session.getState() == SessionState.CREATED) {
            transition(session, SessionState.OPENING);
        }
        if (session.getState() == SessionState.OPENING) {
            if (session.getOpenTime() == null) {
                session.setOpenTime(Instant.now());
            }
            transition(session, SessionState.SHOPPING);
        }
        if (session.getState() != SessionState.SHOPPING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.SESSION_STATE_INVALID + "（需 CREATED/OPENING/SHOPPING）");
        }
        return toDto(session);
    }

    /** 开发上传识别：用真实 vision 结果结算，不走 mock 兜底。见 {@link SessionSettleService}。 */
    public SessionDto completeDevUploadRecognition(String sessionId,
                                                   RecognitionOutcome recognition) {
        return sessionSettleService.completeDevUploadRecognition(sessionId, recognition);
    }

    /** 门事件入口；关门落库与结算编排见 {@link SessionDoorService}。 */
    public SessionDto handleDoorEvent(DoorEventRequest event) {
        return sessionDoorService.handleDoorEvent(event);
    }

    /** 仅落门事件与会话态（短事务）；结算由 {@link #handleDoorEvent} 编排。 */
    public SessionDto applyDoorEvent(DoorEventRequest event) {
        return sessionDoorService.applyDoorEvent(event);
    }

    /**
     * 演示/联调用关门结算：无柜机硬件时由用户端主动触发关门。
     * 仅允许本人正在 SHOPPING 的会话，且由 Controller 按 mockEnabled 开关放行。
     *
     * <p>DC-27 批2 后的口径：未点选（购物车空）零元结案；点选了商品则等价真机关门，
     * 结算仍只认端侧识别上报——<b>不再拿购物车/重力信号凑成成单</b>。要演示「买了并扣款」，
     * 柜机须登记为端侧识别柜并由 {@code JiangyiDeviceSimulator} 上报 edge-results。
     */
    @Transactional
    public SessionDto demoCloseSession(Long userId, String sessionId) {
        ShoppingSession session = repository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (!session.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND);
        }
        if (session.getState() != SessionState.SHOPPING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前会话状态不可关门结算");
        }
        // 未点选：直接零元完成，禁止视觉 mock 注入商品进入争议/扣款
        if (gravityHelper.toRecognizedItems(session.getGravityDeltas()).isEmpty()) {
            return sessionSettleService.completeDemoZeroSettle(userId, sessionId);
        }
        return sessionDoorService.handleDoorEvent(new DoorEventRequest(
                session.getSessionId(), session.getDeviceId(), DoorState.CLOSED, System.currentTimeMillis()));
    }

    /**
     * 演示关门且购物车为空：零元订单并完结会话。见 {@link SessionSettleService}。
     */
    public SessionDto completeDemoZeroSettle(Long userId, String sessionId) {
        return sessionSettleService.completeDemoZeroSettle(userId, sessionId);
    }

    /**
     * 先短事务落视频与会话态，再事务外结算（同步 vision 或异步 Kafka）。
     */
    /** 补货关门后：视觉/重力快照回写货道实测，不创建订单。无外层长事务包裹 vision HTTP。 */
    public SessionDto finishRestockSnapshot(String sessionId) {
        return sessionRestockService.finishRestockSnapshot(sessionId);
    }

    @Transactional
    public ShoppingSession beginRestockSnapshot(String sessionId) {
        return sessionRestockService.beginRestockSnapshot(sessionId);
    }

    @Transactional
    public SessionDto completeRestockSnapshot(String sessionId) {
        return sessionRestockService.completeRestockSnapshot(sessionId);
    }

    @Transactional
    public SessionDto failRestockSnapshot(String sessionId) {
        return sessionRestockService.failRestockSnapshot(sessionId);
    }

    /** 批次B：先抢会话锁再开事务（原 @Transactional 外层包等锁，高并发占满连接池）。 */
    public SessionDto attachGravityDeltas(GravityDeltaRequest request) {
        return runWithSessionLifeLock(request.sessionId(), () -> self.doAttachGravityDeltas(request));
    }

    @Transactional
    public SessionDto doAttachGravityDeltas(GravityDeltaRequest request) {
        ShoppingSession session = repository.findByIdForUpdate(request.sessionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (!session.getDeviceId().equals(request.deviceId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DEVICE_MISMATCH);
        }
        String merged = gravityHelper.fromRequestItems(request.deltas());
        session.setGravityDeltas(gravityHelper.mergeGravityJson(session.getGravityDeltas(), merged));
        repository.save(session);
        log.info("gravity deltas attached session={} device={}", session.getSessionId(), session.getDeviceId());
        return toDto(session);
    }

    /** 演示/开发：消费者点选商品同步到会话。见 {@link SessionLiveCartService}。 */
    public SessionDto updateSessionCart(Long userId, String sessionId, SessionCartRequest request) {
        return sessionLiveCartService.updateSessionCart(userId, sessionId, request);
    }

    /** 第三方识别推送实时购物车。见 {@link SessionLiveCartService}。 */
    public LiveCartDto updateLiveCartFromVision(String sessionId, LiveCartUpdateRequest request) {
        return sessionLiveCartService.updateLiveCartFromVision(sessionId, request);
    }

    public LiveCartDto getLiveCart(Long userId, String sessionId) {
        return sessionLiveCartService.getLiveCart(userId, sessionId);
    }

    /**
     * 关门事务提交后再结算。见 {@link SessionSettleService}。
     */
    public SessionDto settleAfterClose(String sessionId) {
        return sessionSettleService.settleAfterClose(sessionId);
    }

    /**
     * 异步识别结果回调。见 {@link SessionSettleService}。
     */
    public void completeAsyncRecognition(String sessionId, RecognitionOutcome recognition) {
        sessionSettleService.completeAsyncRecognition(sessionId, recognition);
    }

    /** 仅运营补货（Ops 页开门）跳过识别结算；消费者账号走正常结算。 */
    private boolean isRestockSession(ShoppingSession session) {
        return DeviceValidationService.isRestockSession(session);
    }

    private boolean isOpsRemoteSession(ShoppingSession session) {
        return DeviceValidationService.isOpsRemoteSession(session);
    }

    @Transactional(readOnly = true)
    public SessionDto getSession(Long userId, String sessionId) {
        ShoppingSession session = repository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        requireSessionOwner(userId, session);
        return toDto(session);
    }

    @Transactional(readOnly = true)
    public SessionDto getActiveSession(Long userId) {
        return repository.findFirstByUserIdAndStateInOrderByCreatedAtDesc(userId, ACTIVE_STATES)
                .map(this::toDto)
                .orElse(null);
    }

    /** 批次B：先抢会话锁再开事务（原 @Transactional 外层包等锁）。 */
    public SessionDto cancelSession(Long userId, String sessionId) {
        return runWithSessionLifeLock(sessionId, () -> self.doCancelSession(userId, sessionId));
    }

    @Transactional
    public SessionDto doCancelSession(Long userId, String sessionId) {
        ShoppingSession session = repository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        requireSessionOwner(userId, session);
        if (session.getState() == SessionState.CANCELLED) {
            return toDto(session);
        }
        if (session.getState() != SessionState.CREATED && session.getState() != SessionState.OPENING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SESSION_STATE_INVALID);
        }
        consumerPreauthService.releaseIfFrozen(session);
        // H64(b): 取消会话同步释放支付分订单（未支付置 CANCELLED，已支付标记需退款并 log.error 告警）
        cancelPayScoreOrdersQuietly(session);
        transition(session, SessionState.CANCELLED);
        log.info("consumer cancelled opening session={} device={}", sessionId, session.getDeviceId());
        return toDto(session);
    }

    /**
     * H64(b): 会话取消/终止时联动 payscore_order。
     * 真实渠道释放/退款 API 未接入（明确不在代码修复内）：先把本地状态与痕迹做对 ——
     * 未支付单置 CANCELLED；已支付单置 REFUND_REQUIRED 并 log.error 告警，由人工跟进渠道退款。
     */
    private void cancelPayScoreOrdersQuietly(ShoppingSession session) {
        if (payScoreOrderMapper == null || session == null) {
            return;
        }
        String orderId = session.getOrderId();
        String sessionId = session.getSessionId();
        if ((orderId == null || orderId.isBlank()) && (sessionId == null || sessionId.isBlank())) {
            return;
        }
        try {
            // F6：开门期支付分单的 out_order_no = sessionId，此时 order_id 还没有值（V496）；
            // 结算后的单则按 orderId 关联。两侧都查并按 payscoreOrderId 去重，避免漏单/重复告警。
            java.util.Map<String, com.aicabinet.trade.domain.PayScoreOrder> targets =
                    new java.util.LinkedHashMap<>();
            for (com.aicabinet.trade.domain.PayScoreOrder po : payScoreOrderMapper.findByOutOrderNo(sessionId)) {
                targets.put(po.getPayscoreOrderId(), po);
            }
            for (com.aicabinet.trade.domain.PayScoreOrder po : payScoreOrderMapper.findByOrderId(orderId)) {
                targets.put(po.getPayscoreOrderId(), po);
            }
            for (com.aicabinet.trade.domain.PayScoreOrder psOrder : targets.values()) {
                String state = psOrder.getOrderState() == null ? "" : psOrder.getOrderState();
                if ("DONE".equalsIgnoreCase(state)) {
                    psOrder.setOrderState("REFUND_REQUIRED");
                    psOrder.setUpdatedAt(Instant.now());
                    payScoreOrderMapper.updateById(psOrder);
                    log.error("session cancelled but payscore order already charged, refund required "
                            + "sessionId={} orderId={} payscoreOrderId={}",
                            psOrder.getOrderId(), orderId, psOrder.getPayscoreOrderId());
                } else if (!"CANCELLED".equalsIgnoreCase(state) && !"REFUND_REQUIRED".equalsIgnoreCase(state)) {
                    psOrder.setOrderState("CANCELLED");
                    psOrder.setUpdatedAt(Instant.now());
                    payScoreOrderMapper.updateById(psOrder);
                    log.info("payscore order cancelled on session cancel orderId={} payscoreOrderId={}",
                            orderId, psOrder.getPayscoreOrderId());
                }
            }
        } catch (Exception e) {
            log.warn("payscore order release on session cancel failed orderId={}", orderId, e);
        }
    }

    /**
     * 补货任务完成/取消时关闭仍占用柜机的补货会话，避免「柜机有未结束会话」挡消费者。
     */
    @Transactional
    public int closeRestockSessionsForTask(Long taskId, String reason) {
        return sessionRestockService.closeRestockSessionsForTask(taskId, reason);
    }

    /** 运营兜底：终止异常活跃会话，使设备重新可用。调用方必须完成权限、二次确认和审计。 */
    /** 批次B：先抢会话锁再开事务（原 @Transactional 外层包等锁）。 */
    public SessionDto forceCancelForOperations(String sessionId, String reason) {
        return runWithSessionLifeLock(sessionId, () -> self.doForceCancelForOperations(sessionId, reason));
    }

    @Transactional
    public SessionDto doForceCancelForOperations(String sessionId, String reason) {
        ShoppingSession session = repository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (!ACTIVE_STATES.contains(session.getState())) return toDto(session);
        // B1-B：订单渠道扣款结果未收口时禁止强杀会话——取消后再扣/再退款会制造无主资金。
        // 陈旧痕迹交 ChargePendingReconciler 收敛，运营不得绕过。
        CabinetOrder linkedOrder = orderRepository.findBySessionId(sessionId).orElse(null);
        if (linkedOrder != null) {
            if (orderRepository.existsChargePending(
                    OrderPaymentService.chargePendingIdempotencyKey(linkedOrder.getOrderId()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "支付处理中，请等渠道结果后再终止会话");
            }
            if (java.util.Set.of("PAID", "PENDING", "DISPUTED").contains(linkedOrder.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "会话已产生订单（" + linkedOrder.getStatus() + "），请先在订单页退款/关单后再终止会话");
            }
        }
        String pendingOrderId = session.getOrderId();
        if (pendingOrderId != null && !pendingOrderId.isBlank()
                && orderRepository.existsChargePending(
                        OrderPaymentService.chargePendingIdempotencyKey(pendingOrderId))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "支付处理中，请等渠道结果后再终止会话");
        }
        // F5：会话已产生订单时不得直接强杀——PAID/PENDING/DISPUTED 都是钱在手上的状态，
        // 只把会话置 CANCELLED 会留下「钱收了、会话取消」的无主单。要求运营先在订单页处置
        // （退款/关单/补扣），再从会话页终止。REFUNDED/FAILED 等终态不拦。
        if (session.getOrderId() != null && !session.getOrderId().isBlank()) {
            CabinetOrder linked = orderRepository.selectById(session.getOrderId());
            if (linked != null && java.util.Set.of("PAID", "PENDING", "DISPUTED")
                    .contains(linked.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "会话已产生订单（" + linked.getStatus() + "），请先在订单页退款/关单后再终止会话");
            }
        }
        consumerPreauthService.releaseIfFrozen(session);
        // H64(b): 运营终止会话同步释放支付分订单
        cancelPayScoreOrdersQuietly(session);
        session.setFailReason(reason == null ? "运营终止会话" : reason.trim());
        transition(session, SessionState.CANCELLED);
        domainEventPublisher.publish("SessionForceCancelled", sessionId,
                Map.of(DEVICEID, session.getDeviceId(), "reason", session.getFailReason()));
        log.warn("operations force cancelled session={} device={} reason={}",
                sessionId, session.getDeviceId(), session.getFailReason());
        return toDto(session);
    }

    /** 运营重试识别/结算。订单和扣款仍由 SettlementService 的会话幂等约束保护。 */
    public SessionDto retryForOperations(String sessionId) {
        return runWithSessionLifeLock(sessionId, () -> {
            self.resetSessionForRetry(sessionId);
            ShoppingSession session = repository.findById(sessionId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
            return sessionSettleService.settleSession(session);
        });
    }

    @Transactional
    public void resetSessionForRetry(String sessionId) {
        ShoppingSession session = repository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (session.getState() == SessionState.COMPLETED) {
            return;
        }
        if (!EnumSet.of(SessionState.FAILED, SessionState.DISPUTED, SessionState.RECOGNIZING,
                SessionState.SETTLING).contains(session.getState())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前会话状态不支持重新识别或结算");
        }
        // P3-待定④（拍板材料 docs/PENDING_DECISIONS_5_2026-11-13.md，2026-11-13）：运营重试只服务消费者会话。
        // 异常扫描按会话状态捞取、无 sessionKind 过滤，补货会话若被扫出，旧的仅状态校验会让它进入
        // consumer 结算链（订单/扣款/支付分副作用错挂补货场景）。fail-closed 拒绝；补货异常走专用处置。
        if (DeviceValidationService.isRestockSession(session)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "补货会话不支持运营重试识别/结算");
        }
        boolean hasVideo = session.getVideoUri() != null && !session.getVideoUri().isBlank();
        boolean hasGravity = session.getGravityDeltas() != null && !session.getGravityDeltas().isBlank();
        if (!hasVideo && !hasGravity && session.getOrderId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会话缺少视频或重力数据，不能自动重试");
        }
        session.setFailReason(null);
        transition(session, SessionState.RECOGNIZING);
        // R2-D3：上面的 setFailReason(null) 只是内存态（updateById 跳 null）——
        // 不显式清列，重试成功的会话仍会带着上一轮的失败文案出现在 DTO 里。
        repository.clearFailReason(session.getSessionId());
    }

    /** 显式清空失败原因（R2-D3）：{@code setFailReason(null) + save} 对已存在行不落库。 */
    @Transactional
    public void clearFailReason(String sessionId) {
        repository.clearFailReason(sessionId);
    }

    @Transactional(readOnly = true)
    public OrderReadModel getSessionOrder(Long userId, String sessionId) {
        self.getSession(userId, sessionId);
        return settlementService.getOrderBySession(sessionId);
    }

    void requireSessionOwner(Long userId, ShoppingSession session) {
        if (!session.getUserId().equals(userId)) {
            // W-8：他人会话与不存在统一 404（与订单接口同口径），sessionId 可递增
            // 探测时 403 会泄露「该会话存在」，404 不区分存在与否。
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND);
        }
    }

    /**
     * 幂等键回放时必须拒绝的状态：购物已结束（完成/取消/争议中），回放会把旧会话
     * 当「开门成功」还给客户端——柜门没开，人还被带进上一笔账单。
     * 🔴 2026-11-10 审计 P0-4（后端半边，铁律 82 ③）：只校验 user/device 的回放 = 没有回放校验。
     * FAILED 不在此列：开门失败的会话原样回放，客户端可凭 DTO 展示失败原因，也可作废
     * 旧键换新键重开（消费者端选择后者，见 consumer-mp index.vue handleSessionOpenResult）。
     */
    private static final Set<SessionState> SESSION_ENDED_FOR_REPLAY =
            EnumSet.of(SessionState.COMPLETED, SessionState.CANCELLED, SessionState.DISPUTED);

    private SessionDto validateIdempotentReplay(Long userId, String deviceId, ShoppingSession session) {
        if (!session.getUserId().equals(userId) || !session.getDeviceId().equalsIgnoreCase(deviceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "幂等键已用于其他开门请求");
        }
        if (SESSION_ENDED_FOR_REPLAY.contains(session.getState())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该开门请求对应的会话已结束，请重新发起开门");
        }
        if (session.getState() == SessionState.CREATED) {
            // 三段式开门①已提交、渠道建单/冻结未收尾：回放不能把未开门会话当成功返回
            // （调用方不会再下发开门指令），让客户端稍后同键重试拿到 OPENING 会话。
            throw new ResponseStatusException(HttpStatus.CONFLICT, "开门正在处理中，请稍后重试");
        }
        return toDto(session);
    }

    private String normalizeIdempotencyKey(String key) {
        if (key == null || key.isBlank()) return null;
        return key.trim();
    }

    void transition(ShoppingSession session, SessionState target) {
        if (session.getState() == target) {
            return;
        }
        SessionState from = session.getState();
        if (!from.canTransitionTo(target)) {
            cabinetMetrics.recordDoorOpen(false);
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SESSION_STATE_INVALID);
        }
        session.setState(target);
        // 批 15（CI 实锤）：fail_reason 列宽 1024（V484），而调用方可能把整段异常文本
        // （实测 1218+ 字符）经 setFailReason 塞进来 ⇒ 落库 varchar 溢出，且原始异常被
        // DataIntegrityViolationException 掩盖成 409「数据校验未通过」。transition 是
        // save 的唯一收口点，写库前截断——诊断信息够用（含前缀标记），不再炸库。
        if (session.getFailReason() != null && session.getFailReason().length() > 1000) {
            session.setFailReason(session.getFailReason().substring(0, 990) + "...[截断,原长 "
                    + session.getFailReason().length() + "]");
        }
        // 第10轮批次2：状态快照 CAS——并发清扫/迟到识别已推进状态时零行重读：
        // 已到目标态视为幂等完成（不重复发事件）；已到其它态（含终态）明确冲突，
        // 旧副本整行字段一并不得覆盖。预授权终态吸收在 mapper 内同口径保留。
        int saved = repository.saveWithStateCas(session, from);
        if (saved == 0) {
            ShoppingSession current = repository.findById(session.getSessionId()).orElse(null);
            if (current != null && current.getState() == target) {
                session.setState(target);
                log.info("session transition already applied session={} {}->{}",
                        session.getSessionId(), from, target);
                return;
            }
            session.setState(current == null ? from : current.getState());
            cabinetMetrics.recordDoorOpen(false);
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SESSION_STATE_INVALID);
        }
        cabinetMetrics.recordSessionState(target);
        domainEventPublisher.publish("SessionStateChanged", session.getSessionId(),
                Map.of("state", target.name(), DEVICEID, session.getDeviceId()));
        if (target == SessionState.COMPLETED && session.getCloseTime() != null) {
            long ms = ChronoUnit.MILLIS.between(session.getCloseTime(), Instant.now());
            cabinetMetrics.recordRecognizeMs(ms);
        }
    }

    private String generateSessionId() {
        return BizIds.nextNumeric();
    }

    SessionDto toDto(ShoppingSession s) {
        String payChannel = null;
        if (!isRestockSession(s)) {
            // 已生成订单时展示真实扣款渠道，避免扫码入口渠道（WECHAT）被当成余额支付渠道
            if (s.getOrderId() != null && !s.getOrderId().isBlank()) {
                payChannel = orderRepository.findById(s.getOrderId())
                        .map(CabinetOrder::getPayChannel)
                        .orElse(null);
            }
            if (payChannel == null || payChannel.isBlank()) {
                payChannel = s.getEntryChannel();
            }
        }
        return new SessionDto(
                s.getSessionId(), s.getUserId(), s.getDeviceId(), s.getState(),
                s.getOpenTime(), s.getCloseTime(), s.getOrderId(), s.getCreatedAt(),
                s.getFailReason(), payChannel, s.getDeviceName()
        );
    }

    /** 入口渠道只认扫码/显式传入；不再回落到用户持久偏好（2026-11-17 拍板移除偏好）。 */
    private String resolveEntryChannel(String requested) {
        return PayChannels.normalizeEntryChannel(requested);
    }

    static String sessionLifeLockKey(String sessionId) {
        return "session:life:" + sessionId;
    }

    static String sessionOpenLockKey(String deviceId) {
        return "session:open:" + deviceId;
    }

    /** 同用户开门用户级锁键。与设备锁键分开命名空间，避免 deviceId 形如 user:* 时撞键。 */
    static String userOpenLockKey(Long userId) {
        return "session:user-open:" + userId;
    }

    /**
     * 用户级开门锁（外层）：同用户任意柜机的开门串行化，消除守卫先查后插竞态。
     * 抢不到（等待 5s 后仍被同用户另一笔开门占用）明确 409，不静默放行。
     * userId 为空时不加锁，交由内层校验按原口径拒绝（鉴权层本应保证非空）。
     */
    private <T> T runWithUserOpenLock(Long userId, java.util.function.Supplier<T> action) {
        if (userId == null) {
            return action.get();
        }
        String lockKey = userOpenLockKey(userId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "您有一笔开门正在处理中，请稍后重试");
        }
        // 落库事务内含渠道建单/冻结，持锁可能超 60s 租约：心跳续租防锁过期被第二笔双柜开门接管
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                lifeLockHeartbeat.start(lockKey, Thread.currentThread().getId());
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            // 心跳活到事务完成（unlockAfterTransaction），不只续租 60s
            distributedLockService.unlockAfterTransaction(lockKey, heartbeat);
        }
    }

    private <T> T runWithDeviceOpenLock(String deviceId, java.util.function.Supplier<T> action) {
        String lockKey = sessionOpenLockKey(deviceId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "设备开门处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                lifeLockHeartbeat.start(lockKey, Thread.currentThread().getId());
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlockAfterTransaction(lockKey, heartbeat);
        }
    }

    <T> T runWithSessionLifeLock(String sessionId, java.util.function.Supplier<T> action) {
        String lockKey = sessionLifeLockKey(sessionId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会话处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                lifeLockHeartbeat.start(lockKey, Thread.currentThread().getId());
        try {
            return action.get();
        } catch (ResponseStatusException | DisputeRequiredException | BalanceInsufficientException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlockAfterTransaction(lockKey, heartbeat);
        }
    }
}

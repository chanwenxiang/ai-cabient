package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;

import com.aicabinet.common.dto.DisputeMessageDto;
import com.aicabinet.common.dto.DisputeTicketDto;
import com.aicabinet.common.dto.FileDisputeRequest;
import com.aicabinet.common.dto.MerchantDisputeDetailDto;
import com.aicabinet.common.dto.MerchantReplyDisputeRequest;
import com.aicabinet.common.dto.OrderLineDto;
import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.common.dto.OrderRefundResultDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.CloseDisputeRequest;
import com.aicabinet.common.dto.ReopenDisputeRequest;
import com.aicabinet.common.dto.ResolveDisputeRequest;
import com.aicabinet.common.dto.ResolveDisputeResultDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.util.BizIds;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.DisputeMessage;
import com.aicabinet.trade.domain.DisputeSupplementIdempotency;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.mapper.DisputeMessageMapper;
import com.aicabinet.trade.mapper.DisputeSupplementIdempotencyMapper;
import com.aicabinet.trade.support.IdempotencyKeys;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.CustomerServicePolicy;
import com.aicabinet.trade.support.DisputeTicketTransitions;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.support.RefundResponsibility;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class DisputeService {
    private static final Logger log = LoggerFactory.getLogger(DisputeService.class);
    private static final String PERM_OPS_DISPUTE_RESOLVE = "ops:dispute:resolve";
    private static final String PARTIAL_REFUNDED = "PARTIAL_REFUNDED";
    private static final String RECOGNITION = "RECOGNITION";
    private static final String USER_APPEAL = "USER_APPEAL";
    private static final String PERM_OPS_DISPUTE = "ops:dispute";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_RESOLVED = DisputeTicketTransitions.RESOLVED;
    private static final String SESSION = "session=";
    private static final String CONFIRM = "CONFIRM";
    private static final String DISPUTE = "DISPUTE";
    private static final String ADJUST = "ADJUST";
    private static final String STATUS_CLOSED = DisputeTicketTransitions.CLOSED;
    private static final String WAIVE = "WAIVE";


    private final DisputeTicketMapper disputeRepository;
    private final DisputeMessageMapper disputeMessageRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final SettlementService settlementService;
    private final ObjectMapper objectMapper;
    private final MinioVideoService minioVideoService;
    private final JiangyiOrderVideoService jiangyiOrderVideoService;
    private final AdminAuditService auditService;
    private final RiskControlService riskControlService;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final SkuCatalogMapper skuCatalogRepository;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final DisputeService self;

    /** 审计 T5（2026-10-15）：争议结果消费者触达（dispute_resolved 模板 V163 已种，此前零调用）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notificationService;
    /** V625 客服动钱额度守卫（可选注入，不改构造器签名；为 null 时不守卫，生产由 Spring 注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CsMoneyGuardService csMoneyGuardService;
    /** 消费者撤回未付争议：已有待支付订单走既有补缴链（可选注入，不改构造器签名）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UnpaidOrderService unpaidOrderService;
    /** 消费者撤回争议通知运营（未认领单走运营告警渠道；可选注入同上）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private OpsAlertDispatcher opsAlertDispatcher;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CabinetOrderLineMapper orderLineRepository;
    /** V672 争议补充幂等凭证（可选注入，不改构造器签名；生产由 Spring 注入，带键补充时为 null 则 fail-closed）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DisputeSupplementIdempotencyMapper supplementIdempotencyRepository;
    private final DisputeSlaProperties disputeSlaProperties;
    private final SystemConfigService systemConfigService;
    private final UserInfoMapper userInfoRepository;
    private final OpsExceptionService opsExceptionService;
    private final FileAttachmentService fileAttachmentService;
    private final RefundPolicyService refundPolicyService;
    private final OrderPaymentService orderPaymentService;
    private final DistributedLockService distributedLockService;
    private final SessionService sessionService;
    private final CabinetMetrics metrics;
    private final MerchantSkuPricingService skuPricingService;

    public DisputeService(DisputeTicketMapper disputeRepository,
                          DisputeMessageMapper disputeMessageRepository,
                          ShoppingSessionMapper sessionRepository,
                          CabinetOrderMapper orderRepository,
                          SettlementService settlementService,
                          ObjectMapper objectMapper,
                          MinioVideoService minioVideoService,
                          JiangyiOrderVideoService jiangyiOrderVideoService,
                          AdminAuditService auditService,
                          RiskControlService riskControlService,
                          PermissionService permissionService,
                          MerchantScopeService merchantScopeService,
                          MerchantFeaturePackService merchantFeaturePackService,
                          MerchantPortalGuard merchantPortalGuard,
                          SkuCatalogMapper skuCatalogRepository,
                          DisputeSlaProperties disputeSlaProperties,
                          UserInfoMapper userInfoRepository,
                          @Lazy OpsExceptionService opsExceptionService,
                          FileAttachmentService fileAttachmentService,
                          RefundPolicyService refundPolicyService,
                          OrderPaymentService orderPaymentService,
                          DistributedLockService distributedLockService,
                          SystemConfigService systemConfigService,
                          @Lazy DisputeService self,
                          @Lazy SessionService sessionService,
                          CabinetMetrics metrics,
                          @Lazy MerchantSkuPricingService skuPricingService) {
        this.disputeRepository = disputeRepository;
        this.disputeMessageRepository = disputeMessageRepository;
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.settlementService = settlementService;
        this.objectMapper = objectMapper;
        this.minioVideoService = minioVideoService;
        this.jiangyiOrderVideoService = jiangyiOrderVideoService;
        this.auditService = auditService;
        this.riskControlService = riskControlService;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.skuCatalogRepository = skuCatalogRepository;
        this.disputeSlaProperties = disputeSlaProperties;
        this.userInfoRepository = userInfoRepository;
        this.opsExceptionService = opsExceptionService;
        this.fileAttachmentService = fileAttachmentService;
        this.refundPolicyService = refundPolicyService;
        this.orderPaymentService = orderPaymentService;
        this.distributedLockService = distributedLockService;
        this.systemConfigService = systemConfigService;
        this.self = self;
        this.sessionService = sessionService;
        this.metrics = metrics;
        this.skuPricingService = skuPricingService;
    }

    @Transactional
    public DisputeTicketDto createTicket(ShoppingSession session,
                                         RecognitionOutcome recognition,
                                         String reason) {
        var existing = disputeRepository.findBySessionId(session.getSessionId());
        if (existing.isPresent()) {
            return toDto(existing.get());
        }
        DisputeTicketDto dto = saveOpenTicket(new OpenTicketDraft(
                session.getUserId(),
                session.getSessionId(),
                reason,
                toJson(recognition != null && recognition.items() != null ? recognition.items() : List.of()),
                RECOGNITION,
                recognition != null ? priorityForRecognition(recognition) : "P1",
                recognition != null ? reviewCodeFor(recognition, reason) : "TIMEOUT",
                toJson(recognition != null && recognition.detectedClasses() != null
                        ? recognition.detectedClasses() : List.of())));
        return dto;
    }

    /** 会话卡在上传/识别/结算：无视觉结果时开争议单，避免静默扣款。 */
    @Transactional
    public DisputeTicketDto createTimeoutTicket(ShoppingSession session, String reason) {
        String safeReason = reason != null && !reason.isBlank()
                ? reason
                : "识别超时，已转人工审核，本次暂未扣款";
        return self.createTicket(session,
                new RecognitionOutcome(
                        session.getRecognitionTaskId(),
                        List.of(),
                        0f,
                        true,
                        "timeout",
                        List.of()),
                safeReason);
    }

    /**
     * 兜账 v2（2026-11-12 真机事故 1794452035347297629828）：CANCELLED 会话收到带商品的
     * 迟到识别上报（端侧弱网补报，用户开门预授权已释放）→ 自动转争议单人工兜账。
     *
     * <p>与 {@code fileByConsumer} 同一原子性口径：先 {@code transition(DISPUTED)} 再
     * {@code createTicket}，同事务内 saveOpenTicket 失败会连同状态一起回滚。行锁重读 +
     * 终态复查把并发重复上报串行化（后到者看到 DISPUTED 即落空返回 null）。
     * 扣款<b>不</b>在本方法发生：结案时运营走 {@code resolveConfirm}（无订单 →
     * {@code finalizeOrder} 免密/余额全新落单，余额不足转待支付），或免单放弃。</p>
     *
     * @return 新建争议单；会话已不是 CANCELLED（并发重复上报）返回 null
     */
    @Transactional
    public DisputeTicketDto rescueCancelledSessionWithLateRecognition(String sessionId,
                                                                      RecognitionOutcome recognition) {
        ShoppingSession locked = sessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (locked.getState() != SessionState.CANCELLED) {
            log.info("late-recognition rescue skipped session={} state={}", sessionId, locked.getState());
            return null;
        }
        sessionService.transition(locked, SessionState.DISPUTED);
        DisputeTicketDto ticket = self.createTicket(locked, recognition,
                "开门会话已取消，但设备迟到识别到取货商品，疑似取货未结算，转人工核实兜账");
        notifyConsumerLateRecognition(locked, ticket.ticketId());
        log.warn("late-recognition rescued into dispute session={} ticket={}",
                sessionId, ticket.ticketId());
        return ticket;
    }

    /** 消费者触达：迟到识别自动转争议单发 dispute_created 站内信（失败不阻断兜账主链）。 */
    private void notifyConsumerLateRecognition(ShoppingSession session, String ticketId) {
        notifyConsumerDispute(session, String.valueOf(ticketId), null,
                "本次开门会话异常关闭，设备识别到你可能已取货未结算，已转人工核实，结果将通知你");
    }

    private void notifyOrderRefundFinalized(Long userId, String orderId, int refundCents,
                                            String notificationKey) {
        if (notificationService == null || userId == null || refundCents <= 0) {
            return;
        }
        notificationService.notifyRefundAfterCommit(userId, orderId, refundCents, true, notificationKey);
    }

    private void notifyConsumerDispute(ShoppingSession session, String ticketId,
                                            String resolutionType, String reason) {
        if (notificationService == null || session.getUserId() == null) {
            return;
        }
        try {
            Map<String, String> params = buildDisputeNotificationParams(session, ticketId,
                    resolutionType, reason);
            if (resolutionType == null) {
                notificationService.notifyConsumer(session.getUserId(), "dispute_created", params,
                        "DISPUTE", ticketId);
            } else {
                notificationService.notifyConsumer(session.getUserId(), "dispute_resolved", params,
                        "DISPUTE", ticketId);
            }
        } catch (Exception e) {
            log.warn("dispute notify failed session={} ticket={}", session.getSessionId(), ticketId, e);
        }
    }

    private Map<String, String> buildDisputeNotificationParams(ShoppingSession session, String ticketId,
                                                               String resolutionType, String reason) {
        CabinetOrder order = orderRepository.findBySessionId(session.getSessionId()).orElse(null);
        String orderId = order != null ? order.getOrderId() : session.getSessionId();
        int amountCents = order == null ? 0 : order.getTotalAmountCents();
        String productName = order == null ? "" : firstProductName(order);
        Map<String, String> params = new java.util.LinkedHashMap<>();
        params.put("disputeNo", ticketId);
        params.put("orderId", orderId);
        params.put("productName", productName);
        params.put("orderAmount", java.math.BigDecimal.valueOf(amountCents, 2).toPlainString());
        params.put("reason", reason == null ? "" : reason);
        params.put("result", resolutionType == null ? "处理中" : resolutionNotice(resolutionType));
        params.put("resolutionType", resolutionType == null ? "" : resolutionType);
        return params;
    }

    private String firstProductName(CabinetOrder order) {
        if (order.getLines() != null && !order.getLines().isEmpty()) {
            return order.getLines().get(0).getSkuName() == null
                    ? "" : order.getLines().get(0).getSkuName();
        }
        if (orderLineRepository == null) {
            return "";
        }
        List<CabinetOrderLine> lines = orderLineRepository.selectList(
                Wrappers.<CabinetOrderLine>lambdaQuery()
                        .eq(CabinetOrderLine::getOrderId, order.getOrderId())
                        .orderByAsc(CabinetOrderLine::getId)
                        .last("LIMIT 1"));
        return lines.isEmpty() || lines.get(0).getSkuName() == null ? "" : lines.get(0).getSkuName();
    }

    @Transactional
    public DisputeTicketDto fileByConsumer(Long userId, FileDisputeRequest request) {
        // CONCURRENCY: 会话行锁覆盖「查重→置 DISPUTED→建工单」整个事务，阻止并发重复申诉。
        ShoppingSession session = sessionRepository.findByIdForUpdate(request.sessionId().trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (!userId.equals(session.getUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
        if (session.getState() != SessionState.COMPLETED && session.getState() != SessionState.DISPUTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SESSION_STATE_INVALID);
        }
        // R20 P2-3（2026-11-12）：补货/运维/盘点会话不得开消费者申诉单。
        // 这类会话的 user_id 是当班员工，后续结案（CONFIRM/ADJUST）会从他的余额里扣货款；
        // 扣款闸在 SettlementConfirmDisputeService.prepareConfirmDispute（汇聚点），
        // 这里再挡一次入口，避免工单建出来却永远结不了案（运营界面上是个死单）。
        if (DeviceValidationService.isNonConsumerSession(session)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.NON_CONSUMER_SESSION_NOT_SETTLEABLE);
        }
        var existing = disputeRepository.findBySessionId(session.getSessionId());
        if (existing.isPresent()) {
            DisputeTicket ticket = existing.get();
            // 2026-12-24 拍板：结案后 7 天内可重开一次（补充证据），重开过的不再重开。
            if (DisputeTicketTransitions.canReopen(ticket.getStatus())
                    && ticket.getReopenedAt() == null
                    && withinAppealReopenWindow(ticket)) {
                return reopenForConsumerAppeal(session, ticket, request);
            }
            if (DisputeTicketTransitions.blocksConsumerFile(ticket.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.DISPUTE_APPEAL_CLOSED);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.DISPUTE_ALREADY_EXISTS);
        }
        assertWithinAppealWindow(session);
        // H08b：先把会话置 DISPUTED 并落库，再开争议单——saveOpenTicket 内的
        // riskControlService.onDisputeCreated 统计近 7 天 DISPUTED 会话时才能把当前单计入频次。
        // 两者同事务，saveOpenTicket 失败会连同会话状态一起回滚。
        sessionService.transition(session, SessionState.DISPUTED);
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order -> {
            if ("PAID".equals(order.getStatus()) || STATUS_COMPLETED.equals(order.getStatus())) {
                order.setStatus(CabinetConstants.ORDER_STATUS_DISPUTED);
                orderRepository.save(order);
            }
        });
        DisputeTicketDto dto = saveOpenTicket(new OpenTicketDraft(
                userId, session.getSessionId(), request.reason().trim(), "[]",
                normalizeCategory(request.category()), normalizePriority(request.priority()), null, null));
        fileAttachmentService.bindEvidenceToDispute(userId, dto.ticketId(), request.evidenceFileIds());
        notifyConsumerDispute(session, String.valueOf(dto.ticketId()), null, request.reason().trim());
        return toDto(disputeRepository.findById(dto.ticketId()).orElseThrow());
    }

    /**
     * 运营后台手动建争议单（客服代建）：此前后台只有查/领/裁决/关闭/重开，
     * 无待审工单时无法造单验收、超申诉窗口的消费者也只能走反馈链。
     * 口径与消费者申诉 {@link #fileByConsumer} 对齐：会话行锁内查重、非消费者
     * 会话拒绝、会话/订单同步置 DISPUTED、走同一 {@code saveOpenTicket} 状态机
     * （OPEN + 优先级/SLA 计算），裁决与退款责任方链不变；差异仅三处——
     * ①认运营写权限 {@code ops:dispute:resolve} + 设备数据范围；
     * ②不设申诉窗口（超期转客服正是代建场景）；
     * ③已有工单直接 409 回工单号/状态防重复建单（重开走既有 reopen 入口，
     * 不在此静默重开已结案单）。建单落 DISPUTE_CREATE_MANUAL 审计（只记
     * 类别/原因长度，不落原因全文）并通知消费者，与申诉建单同触达。
     *
     * @param sessionId 会话号（与 orderId 二选一；都给时须属同一会话）
     * @param orderId   订单号（据此反查会话）
     */
    @Transactional
    public DisputeTicketDto createByOperator(Long operatorId, String sessionId, String orderId,
                                             String category, String reason, String priority) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE_RESOLVE);
        String sid = sessionId == null ? null : sessionId.trim();
        String oid = orderId == null ? null : orderId.trim();
        if ((sid == null || sid.isEmpty()) && (oid == null || oid.isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "请填写会话号或订单号（二选一）");
        }
        String safeReason = reason == null ? "" : reason.trim();
        if (safeReason.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "争议原因不能为空");
        }
        if (safeReason.length() > 256) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "争议原因不能超过 256 字");
        }
        String safeCategory = category == null || category.isBlank()
                ? USER_APPEAL : category.trim().toUpperCase();
        if (!Set.of(USER_APPEAL, RECOGNITION, "VIDEO_MISSING", "PAYMENT", "INVENTORY", "OTHER")
                .contains(safeCategory)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "争议类型无效（可选 USER_APPEAL/RECOGNITION/VIDEO_MISSING/PAYMENT/INVENTORY/OTHER）");
        }
        if (oid != null && !oid.isEmpty()) {
            CabinetOrder order = orderRepository.selectOne(Wrappers.<CabinetOrder>lambdaQuery()
                    .eq(CabinetOrder::getOrderId, oid));
            if (order == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
            }
            if (sid != null && !sid.isEmpty() && !sid.equals(order.getSessionId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "订单号与会话号不属于同一笔购物，请核对后重试");
            }
            sid = order.getSessionId();
        }
        // CONCURRENCY: 与 fileByConsumer 同口径，会话行锁覆盖「查重→置 DISPUTED→建工单」。
        ShoppingSession session = sessionRepository.findByIdForUpdate(sid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        if (session.getState() != SessionState.COMPLETED && session.getState() != SessionState.DISPUTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该会话当前状态（" + session.getState() + "）不可建争议单，仅已完成/争议中会话可建");
        }
        if (DeviceValidationService.isNonConsumerSession(session)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.NON_CONSUMER_SESSION_NOT_SETTLEABLE);
        }
        var existing = disputeRepository.findBySessionId(session.getSessionId());
        if (existing.isPresent()) {
            DisputeTicket ticket = existing.get();
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该会话已有争议工单 " + ticket.getTicketId() + "（当前 " + ticket.getStatus()
                            + "），请勿重复建单" + (DisputeTicketTransitions.canReopen(ticket.getStatus())
                            ? "；已结案可走重开入口" : ""));
        }
        if (session.getState() != SessionState.DISPUTED) {
            sessionService.transition(session, SessionState.DISPUTED);
        }
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order -> {
            if ("PAID".equals(order.getStatus()) || STATUS_COMPLETED.equals(order.getStatus())) {
                order.setStatus(CabinetConstants.ORDER_STATUS_DISPUTED);
                orderRepository.save(order);
            }
        });
        DisputeTicketDto dto = saveOpenTicket(new OpenTicketDraft(
                session.getUserId(), session.getSessionId(), safeReason, "[]",
                safeCategory, normalizePriority(priority), null, null));
        auditService.appendLog(operatorId, "DISPUTE_CREATE_MANUAL", DISPUTE, dto.ticketId(),
                SESSION + session.getSessionId()
                        + ",category=" + safeCategory
                        + ",reasonLength=" + safeReason.length());
        notifyConsumerDispute(session, String.valueOf(dto.ticketId()), null, safeReason);
        return toDto(disputeRepository.findById(dto.ticketId()).orElseThrow());
    }

    /** 申诉窗口（2026-12-24 拍板）：自订单创建（无订单用会话创建）起 30 天，超期转客服。 */
    private void assertWithinAppealWindow(ShoppingSession session) {
        int windowDays = systemConfigService.getPositiveLimit(
                SystemConfigService.DISPUTE_APPEAL_WINDOW_DAYS, 30);
        Instant base = orderRepository.findBySessionId(session.getSessionId())
                .map(CabinetOrder::getCreatedAt)
                .filter(java.util.Objects::nonNull)
                .orElse(session.getCreatedAt());
        if (base != null && base.isBefore(Instant.now().minus(windowDays, ChronoUnit.DAYS))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "已超过申诉时限（" + windowDays + " 天），请联系客服处理");
        }
    }

    private boolean withinAppealReopenWindow(DisputeTicket ticket) {
        int reopenDays = systemConfigService.getPositiveLimit(
                SystemConfigService.DISPUTE_APPEAL_REOPEN_DAYS, 7);
        Instant closed = ticket.getClosedAt() != null ? ticket.getClosedAt() : ticket.getResolvedAt();
        return closed != null
                && !closed.isBefore(Instant.now().minus(reopenDays, ChronoUnit.DAYS));
    }

    /** 结案后窗口内消费者重开一次：同工单回 OPEN，会话/订单回 DISPUTED，证据重新绑定。 */
    private DisputeTicketDto reopenForConsumerAppeal(ShoppingSession session, DisputeTicket ticket,
                                                     FileDisputeRequest request) {
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order -> {
            if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "已退款订单不可重新打开争议，避免重复退款");
            }
        });
        ticket.setStatus(DisputeTicketTransitions.OPEN);
        ticket.setReason(request.reason().trim());
        ticket.setCategory(normalizeCategory(request.category()));
        ticket.setPriority(normalizePriority(request.priority()));
        ticket.setClosedAt(null);
        ticket.setResolvedAt(null);
        ticket.setReopenedAt(Instant.now());
        ticket.setSlaDueAt(CustomerServicePolicy.slaDueAt(ticket.getPriority(), Instant.now()));
        disputeRepository.update(null, reopenUpdateWrapper(ticket));
        // reason/category/priority 不在 reopenUpdateWrapper 内，单独落库
        disputeRepository.update(null, Wrappers.<DisputeTicket>lambdaUpdate()
                .eq(DisputeTicket::getTicketId, ticket.getTicketId())
                .set(DisputeTicket::getReason, ticket.getReason())
                .set(DisputeTicket::getCategory, ticket.getCategory())
                .set(DisputeTicket::getPriority, ticket.getPriority()));
        if (session.getState() != SessionState.DISPUTED) {
            sessionService.transition(session, SessionState.DISPUTED);
        }
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order -> {
            if ("PAID".equals(order.getStatus()) || STATUS_COMPLETED.equals(order.getStatus())) {
                order.setStatus(CabinetConstants.ORDER_STATUS_DISPUTED);
                orderRepository.save(order);
            }
        });
        fileAttachmentService.bindEvidenceToDispute(session.getUserId(), ticket.getTicketId(),
                request.evidenceFileIds());
        notifyConsumerDispute(session, String.valueOf(ticket.getTicketId()), null, request.reason().trim());
        return toDto(disputeRepository.findById(ticket.getTicketId()).orElseThrow());
    }

    /**
     * 迟到成功 ACK 处置（2026-12-24 拍板）：开门指令超时判死、会话已 FAILED/CANCELLED 后
     * 设备迟到回成功——门可能已物理打开。转争议人工处置：不自动复活、不自动补扣，
     * 运营看录像/识别后走既有结案路径（CONFIRM 落单或 WAIVE 免单）。
     * 幂等：已有工单直接返回；会话非 FAILED/CANCELLED（如已正常购物）不处置返回 null。
     */
    @Transactional
    public DisputeTicketDto rescueLateAckSession(String sessionId, String commandId) {
        ShoppingSession locked = sessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        var existing = disputeRepository.findBySessionId(sessionId);
        if (existing.isPresent()) {
            return toDto(existing.get());
        }
        if (locked.getState() != SessionState.FAILED && locked.getState() != SessionState.CANCELLED) {
            log.info("late-ack rescue skipped session={} state={}", sessionId, locked.getState());
            return null;
        }
        if (DeviceValidationService.isNonConsumerSession(locked)) {
            log.info("late-ack rescue skipped non-consumer session={}", sessionId);
            return null;
        }
        sessionService.transition(locked, SessionState.DISPUTED);
        DisputeTicketDto ticket = saveOpenTicket(new OpenTicketDraft(
                locked.getUserId(), sessionId,
                "开门指令超时判死后收到迟到成功ACK，门可能已打开，转人工核实是否取货"
                        + (commandId != null && !commandId.isBlank() ? "（commandId=" + commandId.trim() + "）" : ""),
                "[]", RECOGNITION, "P1", "NEED_REVIEW", null));
        notifyConsumerDispute(locked, String.valueOf(ticket.ticketId()), null,
                "本次开门会话异常关闭，设备反馈柜门可能已打开，已转人工核实，结果将通知你");
        log.warn("late-ack rescued into dispute session={} ticket={}", sessionId, ticket.ticketId());
        return ticket;
    }

    /**
     * 运营后台退款（全额或按行部分退）。
     *
     * <p>审计 P2-2：刻意<b>不开外层事务</b>——下游 waiveAndRefund/partialRefund 自带
     * 「prepare 短事务 → 渠道 HTTP（无事务）→ finalize 短事务」三段式；若在此套 @Transactional，
     * 渠道退款成功后外层任何一步失败回滚，会让 REFUND 流水与订单 refundedCents 丢失
     * （本地「未退」但钱已退）。幂等号 deterministicRefundNo 可防双退，但账实不一致需人工对账。</p>
     */
    public OrderRefundResultDto refundByOperator(Long operatorId, String orderId, OrderRefundRequest request) {
        permissionService.requirePermission(operatorId, "ops:order:refund");
        return runWithOrderPaymentLock(orderId, lockedOrder -> {
            ShoppingSession session = sessionRepository.findById(lockedOrder.getSessionId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
            merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
            boolean partial = request != null && request.lines() != null && !request.lines().isEmpty();
            // V625 客服动钱额度守卫（运营退款；消费者自助退款不进此闸）
            // 守卫未装配 fail-closed：可选注入缺失此前直接跳过额度，无限额退款。
            if (csMoneyGuardService == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "客服动钱额度守卫未装配，拒绝运营退款");
            }
            CsMoneyGuardService.Permit moneyPermit = CsMoneyGuardService.Permit.none();
            {
                int estimateCents = partial
                        ? settlementService.estimatePartialRefundCents(lockedOrder, request.lines())
                        : Math.max(0, lockedOrder.getTotalAmountCents()
                                - Math.max(0, lockedOrder.getRefundedCents()));
                String bizRef = orderId + (partial
                        ? ":PARTIAL:" + request.clientRefundId() : ":FULL");
                moneyPermit = csMoneyGuardService.reserve(new CsMoneyGuardService.MoneyIntent(
                        operatorId, "REFUND", bizRef, null, orderId, estimateCents,
                        RefundResponsibility.normalize(
                                request == null ? null : request.responsibilityParty()),
                        partial ? "partial refund" : "full refund"));
            }
            try {
                OrderRefundResultDto result = partial
                        ? executePartialRefund(operatorId, lockedOrder, request, true)
                        : executeFullRefund(operatorId, lockedOrder, request, true);
                if (csMoneyGuardService != null) {
                    csMoneyGuardService.markExecuted(moneyPermit, 0);
                }
                return result;
            } catch (RuntimeException e) {
                if (csMoneyGuardService != null) {
                    csMoneyGuardService.release(moneyPermit);
                }
                throw e;
            }
        });
    }

    /**
     * 消费者自助退款：全额或按行（受限额策略约束）。无外层事务，理由同 {@link #refundByOperator}（审计 P2-2）。
     */
    public OrderRefundResultDto refundByConsumer(Long userId, String orderId, OrderRefundRequest request) {
        return runWithOrderPaymentLock(orderId, lockedOrder -> {
            if (!userId.equals(lockedOrder.getUserId())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
            }
            boolean partial = request != null && request.lines() != null && !request.lines().isEmpty();
            if (partial) {
                int estimate = settlementService.estimatePartialRefundCents(lockedOrder, request.lines());
                refundPolicyService.assertConsumerSelfRefundAllowed(lockedOrder, estimate, true);
                return executePartialRefund(userId, lockedOrder, request, false);
            }
            refundPolicyService.assertConsumerSelfRefundAllowed(lockedOrder, lockedOrder.getTotalAmountCents(), false);
            return executeFullRefund(userId, lockedOrder, request, false);
        });
    }

    private OrderRefundResultDto executePartialRefund(Long actorId, CabinetOrder order, OrderRefundRequest request,
                                                      boolean operator) {
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单已退款");
        }
        if (!Set.of("PAID", STATUS_COMPLETED, CabinetConstants.ORDER_STATUS_DISPUTED, PARTIAL_REFUNDED).contains(String.valueOf(order.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前订单状态不可退款");
        }
        String reason = request.reason() != null ? request.reason().trim() : "";
        if (reason.length() < 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写至少 4 字退款原因");
        }
        if (request.lines() == null || request.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定退款明细行");
        }
        String clientRefundId = request.clientRefundId();
        if (clientRefundId == null || !clientRefundId.matches("[A-Za-z0-9_-]{8,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "按行退款缺少有效请求标识，请刷新后重试");
        }
        // C15：回库以原因代码映射为准（文案不参与）；行级显式参数不能覆盖破损/过期强制不回库，
        // 故先把每行归一化成最终 restoreInventory 再交给结算层（其行级覆盖语义保持不变）。
        boolean defaultRestore = RefundInventoryPolicy.resolve(
                request.restoreInventory(), request.reasonCode(), !operator);
        List<OrderRefundRequest.PartialRefundLine> normalizedLines = request.lines().stream()
                .map(line -> new OrderRefundRequest.PartialRefundLine(
                        line.skuId(), line.quantity(),
                        RefundInventoryPolicy.resolve(line.restoreInventory(),
                                line.reasonCode() != null ? line.reasonCode() : request.reasonCode(),
                                defaultRestore),
                        line.reasonCode()))
                .toList();
        // 请求级强制不回库代码压过行级代码/参数：任一行都不得回库
        if (RefundInventoryPolicy.neverRestore(request.reasonCode())) {
            normalizedLines = normalizedLines.stream()
                    .map(line -> new OrderRefundRequest.PartialRefundLine(
                            line.skuId(), line.quantity(), false, line.reasonCode()))
                    .toList();
        }
        // V605：渠道退款前落责任方戳记（消费者强制 MERCHANT）；finalize/续跑重读订单行。
        String responsibilityParty = stampRefundResponsibility(order, request.responsibilityParty(), operator);
        // H-02：必须传归一化行——结算层行级 restoreInventory 显式值优先于 defaultRestore，
        // 传原始 request.lines() 会让行级 true 压过 DAMAGED/EXPIRED 等强制不回库；
        // 续跑上下文也由结算层按传入行落库，同理只能存归一化结果。
        var outcome = settlementService.partialRefund(order, normalizedLines, defaultRestore, reason,
                clientRefundId, responsibilityParty, request.reasonCode());
        ShoppingSession session = sessionRepository.findById(order.getSessionId()).orElse(null);
        if (session != null && CabinetConstants.ORDER_STATUS_REFUNDED.equals(outcome.status())) {
            sessionService.transition(session, SessionState.COMPLETED);
        }
        auditService.appendLog(actorId,
                operator ? "ORDER_PARTIAL_REFUND_OPS" : "ORDER_PARTIAL_REFUND_CONSUMER",
                "ORDER", order.getOrderId(),
                "refund=" + outcome.refundedCents() + "; status=" + outcome.status()
                        + "; restore=" + outcome.anyInventoryRestored()
                        + "; responsibility=" + responsibilityParty + "; reason=" + reason);
        notifyOrderRefundFinalized(order.getUserId(), order.getOrderId(), outcome.refundedCents(),
                RefundResumeService.partialToken(order.getOrderId(), normalizedLines, clientRefundId));
        String hint = outcome.anyInventoryRestored() ? "（含回库行）" : "（未回库/仅退款）";
        String message = (outcome.status().equals(CabinetConstants.ORDER_STATUS_REFUNDED) ? "退款成功" : "部分退款成功")
                + "，已退回 ¥" + String.format("%.2f", outcome.refundedCents() / 100.0)
                + "，状态 " + outcome.status() + hint;
        return new OrderRefundResultDto(
                order.getOrderId(),
                order.getSessionId(),
                null,
                outcome.status(),
                outcome.refundedCents(),
                order.getPayChannel(),
                message,
                outcome.anyInventoryRestored(),
                true);
    }

    private OrderRefundResultDto executeFullRefund(Long actorId, CabinetOrder order, OrderRefundRequest request,
                                                   boolean operator) {
        // CONCURRENCY: 全额退入口统一经 runWithOrderPaymentLock，锁内订单快照覆盖prepare→渠道→finalize。
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单已退款");
        }
        if (!Set.of("PAID", STATUS_COMPLETED, CabinetConstants.ORDER_STATUS_DISPUTED, PARTIAL_REFUNDED).contains(String.valueOf(order.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前订单状态不可退款");
        }
        String reason = request != null && request.reason() != null ? request.reason().trim() : "";
        if (reason.length() < 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写至少 4 字退款原因");
        }
        ShoppingSession session = sessionRepository.findById(order.getSessionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        DisputeTicket ticket = ensureDisputeTicketForFullRefund(order, session, reason);
        bindFullRefundEvidence(actorId, order, ticket, request, operator);
        // C15：回库以原因代码映射为准，文案只留痕不参与判定（fail-closed 未知代码）
        boolean restoreInventory = RefundInventoryPolicy.resolve(
                request != null ? request.restoreInventory() : null,
                request != null ? request.reasonCode() : null,
                !operator);
        // V605：渠道退款前落责任方戳记（消费者强制 MERCHANT）；工单同步记录裁决。
        String responsibilityParty = stampRefundResponsibility(order,
                request != null ? request.responsibilityParty() : null, operator);
        ticket.setResponsibilityParty(responsibilityParty);
        int refunded = settlementService.waiveAndRefund(session, restoreInventory);
        finalizeFullRefundTicket(ticket, operator, reason, restoreInventory);
        disputeRepository.save(ticket);
        sessionService.transition(session, SessionState.COMPLETED);
        auditService.appendLog(actorId, operator ? "ORDER_REFUND_OPS" : "ORDER_REFUND_CONSUMER",
                "ORDER", order.getOrderId(),
                "ticket=" + ticket.getTicketId() + "; refund=" + refunded
                        + "; restoreInventory=" + restoreInventory
                        + "; responsibility=" + responsibilityParty + "; reason=" + reason);
        notifyOrderRefundFinalized(order.getUserId(), order.getOrderId(), refunded,
                RefundResumeService.fullToken(order.getOrderId()));
        String inventoryHint = restoreInventory ? "，库存已回库" : "，库存未回库（货已离柜/仅退款）";
        String message = refunded > 0
                ? "退款成功，已退回 ¥" + String.format("%.2f", refunded / 100.0) + inventoryHint
                : "已处理，本单无需退款金额" + inventoryHint;
        return new OrderRefundResultDto(
                order.getOrderId(),
                session.getSessionId(),
                ticket.getTicketId(),
                CabinetConstants.ORDER_STATUS_REFUNDED,
                refunded,
                order.getPayChannel(),
                message,
                restoreInventory,
                false);
    }

    /**
     * V605：把本轮退款责任方落到订单行（渠道退款之前）。finalize 与退款续跑都重读订单行，
     * 因此责任方不依赖内存传参、进程重启续跑也不回落 MERCHANT 误冲商户。
     * 非运营入口（消费者自助 / 商户结案）强制 MERCHANT：受益方不得自行把成本转嫁平台。
     */
    private String stampRefundResponsibility(CabinetOrder order, String rawParty, boolean operator) {
        String party = operator
                ? RefundResponsibility.normalize(rawParty)
                : RefundResponsibility.MERCHANT;
        if (order != null && order.getOrderId() != null) {
            order.setRefundResponsibilityParty(party);
            orderRepository.update(null, Wrappers.<CabinetOrder>lambdaUpdate()
                    .eq(CabinetOrder::getOrderId, order.getOrderId())
                    .set(CabinetOrder::getRefundResponsibilityParty, party));
        }
        return party;
    }

    /**
     * V605：无责任方输入的同族入口（异常中心人工免单/改单）显式回落 MERCHANT，
     * 清掉上一轮退款可能留下的 PLATFORM/VENDOR 戳记，防串轮误免商户冲正。
     */
    public void stampMerchantResponsibilityForSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        orderRepository.findBySessionId(sessionId)
                .ifPresent(order -> stampRefundResponsibility(order, null, false));
    }

    private DisputeTicket ensureDisputeTicketForFullRefund(CabinetOrder order, ShoppingSession session, String reason) {
        DisputeTicket ticket = disputeRepository.findBySessionId(session.getSessionId()).orElse(null);
        if (ticket == null) {
            DisputeTicketDto created = saveOpenTicket(new OpenTicketDraft(
                    order.getUserId(),
                    session.getSessionId(),
                    reason,
                    "[]",
                    USER_APPEAL,
                    "P2",
                    null,
                    null));
            return disputeRepository.findById(created.ticketId()).orElseThrow();
        }
        if (DisputeTicketTransitions.canReopenForRefundFlow(ticket.getStatus())) {
            // 识别争议「维持原账单」等结案后订单仍 PAID：允许规则内自助/运营退款，重开同会话工单承载退款流水。
            // 已退款订单在 executeFullRefund 入口已拦截，避免重复退款。
            ticket.setStatus(DisputeTicketTransitions.OPEN);
            ticket.setClosedAt(null);
            ticket.setResolvedAt(null);
            ticket.setReopenedAt(Instant.now());
            ticket.setOperatorNote(null);
            // M01：save/updateById 忽略 null 列，清空字段须显式 set(null)（后续 finalize 再写回非空值）
            disputeRepository.update(null, reopenUpdateWrapper(ticket));
        }
        ticket.setReason(reason);
        ticket.setCategory(USER_APPEAL);
        return ticket;
    }

    private void bindFullRefundEvidence(Long actorId, CabinetOrder order, DisputeTicket ticket,
                                        OrderRefundRequest request, boolean operator) {
        if (!operator) {
            fileAttachmentService.bindEvidenceToDispute(actorId, ticket.getTicketId(),
                    request != null ? request.evidenceFileIds() : null);
            return;
        }
        if (request != null && request.evidenceFileIds() != null && !request.evidenceFileIds().isEmpty()) {
            fileAttachmentService.bindEvidenceToDispute(order.getUserId(), ticket.getTicketId(),
                    request.evidenceFileIds());
        }
    }

    private static void finalizeFullRefundTicket(DisputeTicket ticket, boolean operator,
                                                 String reason, boolean restoreInventory) {
        ticket.setStatus(STATUS_RESOLVED);
        ticket.setResolutionItems("[]");
        ticket.setResolvedAt(Instant.now());
        if (operator) {
            ticket.setOperatorNote("运营直接退款: " + reason
                    + (restoreInventory ? " [回库]" : " [不回库]"));
        }
    }

    private record OpenTicketDraft(
            Long userId, String sessionId, String reason, String itemsJson,
            String category, String priority, String reviewCode, String detectedClassesJson) {}

    private DisputeTicketDto saveOpenTicket(OpenTicketDraft draft) {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId(newTicketId());
        ticket.setSessionId(draft.sessionId());
        ticket.setReason(draft.reason());
        ticket.setStatus("OPEN");
        ticket.setCategory(draft.category());
        // V625 优先级落库：入参优先级与按金额/类型计算取更紧急者（P0 最紧急）
        Integer amountCents = orderRepository.findBySessionId(draft.sessionId())
                .map(CabinetOrder::getTotalAmountCents).orElse(null);
        String computed = CustomerServicePolicy.computePriority(
                amountCents, draft.category(), draft.reviewCode());
        String requested = normalizePriority(draft.priority());
        // 仅显式紧急（P0/P1）保留入参紧急度；其余按金额/类型计算（小额可落 P3）
        ticket.setPriority(CustomerServicePolicy.priorityRank(requested) <= 1
                && CustomerServicePolicy.priorityRank(requested)
                        < CustomerServicePolicy.priorityRank(computed)
                ? requested : computed);
        ticket.setItems(draft.itemsJson());
        if (draft.reviewCode() != null && !draft.reviewCode().isBlank()) {
            ticket.setReviewCode(draft.reviewCode().trim().toUpperCase());
        }
        if (draft.detectedClassesJson() != null && !draft.detectedClassesJson().isBlank()
                && !"null".equals(draft.detectedClassesJson())) {
            ticket.setDetectedClasses(draft.detectedClassesJson());
        }
        Instant now = Instant.now();
        // V625 SLA 分档 P0 4h/P1 24h/P2 48h/P3 72h（统一口径）
        ticket.setSlaDueAt(CustomerServicePolicy.slaDueAt(ticket.getPriority(), now));
        disputeRepository.save(ticket);
        riskControlService.onDisputeCreated(draft.userId(), draft.sessionId());
        return toDto(ticket);
    }

    private static String newTicketId() {
        return BizIds.nextNumeric();
    }

    @Transactional(readOnly = true)
    public List<DisputeTicketDto> listMyTickets(Long userId) {
        // 消费者列表不签发录像地址（CB-030 后消费端无视频面）
        List<DisputeTicket> tickets = disputeRepository.findByUserIdOrderByCreatedAtDesc(userId);
        java.util.Set<String> jiangyiVideoSessions = prefetchJiangyiVideoSessions(tickets);
        return tickets.stream().map(t -> toDto(t, false, jiangyiVideoSessions)).toList();
    }

    /**
     * 消费者按 ticketId 或 sessionId 查询本人争议单；非本人返回 404，避免枚举泄露。
     */
    @Transactional(readOnly = true)
    public DisputeTicketDto getMyTicket(Long userId, String ticketId, String sessionId) {
        DisputeTicket ticket = null;
        if (ticketId != null && !ticketId.isBlank()) {
            ticket = disputeRepository.findById(ticketId.trim()).orElse(null);
        }
        if (ticket == null && sessionId != null && !sessionId.isBlank()) {
            ticket = disputeRepository.findBySessionId(sessionId.trim()).orElse(null);
        }
        if (ticket == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND);
        }
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId()).orElse(null);
        if (session == null || session.getUserId() == null || !session.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND);
        }
        return toDto(ticket);
    }

    /**
     * 消费者补充证据（2026-12-30 残留闭环）：申诉提交后此前不能再补图/补说明，
     * 运营只能按首批材料裁决。仅本人、仅 OPEN 工单：附图走既有
     * bindEvidenceToDispute（归属/未绑定校验同申诉入口），总量仍守单争议
     * 5 张上限（已有 + 新增去重后判定，超限整体拒绝不部分绑定）；
     * 补充说明落 USER 争议消息进沟通记录，运营/商户详情同串可见。
     * 附图与说明至少给一项；已结案补充走既有结案后重开申诉路径，不在此放行。
     */
    @Transactional
    public DisputeTicketDto supplementEvidenceByConsumer(Long userId, String ticketId,
                                                         List<Long> evidenceFileIds,
                                                         String note) {
        return supplementEvidenceByConsumer(userId, ticketId, evidenceFileIds, note, null);
    }

    /**
     * V672 带幂等键补充：同用户同键同载荷回放原结果不重复追加（含争议此后
     * 已结案），同键异载荷 409，超长键 400；无键保持旧追加行为。
     */
    @Transactional
    public DisputeTicketDto supplementEvidenceByConsumer(Long userId, String ticketId,
                                                         List<Long> evidenceFileIds,
                                                         String note, String idempotencyKey) {
        String key = IdempotencyKeys.normalize(idempotencyKey);
        if (key != null && supplementIdempotencyRepository == null) {
            // 凭证仓储未注入时带键补充 fail-closed，禁止无凭证追加后假装幂等
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "补充服务暂不可用，请稍后重试");
        } 
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (ticketId == null || ticketId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ticketId required");
        }
        String text = trimToNull(note);
        if (text != null && text.length() > 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "补充说明不能超过 1024 字");
        }
        List<Long> fileIds = evidenceFileIds == null ? List.of()
                : evidenceFileIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (fileIds.isEmpty() && text == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请至少补充一张附图或一段说明");
        }
        String id = ticketId.trim();
        // 指纹含争议单 id 与排序后附图 id：同键换单/换图/改说明均为异载荷 409。
        String payloadFingerprint = key == null ? null : IdempotencyKeys.fingerprint(
                id,
                fileIds.stream().sorted().map(String::valueOf)
                        .collect(Collectors.joining(",")),
                text);
        return runWithDisputeTicketLock(id, () -> {
            DisputeTicket ticket = disputeRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
            ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                    .orElse(null);
            // 非本人统一 404，避免枚举泄露（同 getMyTicket 口径）
            if (session == null || !userId.equals(session.getUserId())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND);
            }
            DisputeSupplementIdempotency credential = null;
            if (key != null) {
                // V672 回放在结案拒绝之前：补充成功后争议结案，原样重试回放
                // 原结果而不是 409 假失败；异载荷同键 409 且不追加。
                var replay = supplementIdempotencyRepository
                        .findByUserIdAndIdempotencyKey(userId, key);
                if (replay.isPresent()) {
                    if (!payloadFingerprint.equals(replay.get().getPayloadFingerprint())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "idempotencyKey 已用于不同补充内容，请更换后重新提交");
                    }
                    return toDto(ticket);
                }
            }
            if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该争议已结案，不能补充证据；如对结果有异议可在申诉窗口内重新申诉");
            }
            if (key != null) {
                // 凭证先行与追加同事务：跨争议单同键并发由唯一索引兜底，
                // ON CONFLICT DO NOTHING 返回 0 后回查核对（禁 DuplicateKey 同事务回查）；
                // 后续绑定/消息失败整事务回滚，不留假凭证。
                credential = new DisputeSupplementIdempotency();
                credential.setUserId(userId);
                credential.setIdempotencyKey(key);
                credential.setTicketId(id);
                credential.setPayloadFingerprint(payloadFingerprint);
                credential.setCreatedAt(Instant.now());
                if (supplementIdempotencyRepository.insertIfAbsent(credential) == 0) {
                    var concurrent = supplementIdempotencyRepository
                            .findByUserIdAndIdempotencyKey(userId, key)
                            .orElseThrow(() -> new ResponseStatusException(
                                    HttpStatus.CONFLICT, "补充幂等键并发冲突，请重试"));
                    if (!payloadFingerprint.equals(concurrent.getPayloadFingerprint())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "idempotencyKey 已用于不同补充内容，请更换后重新提交");
                    }
                    return toDto(ticket);
                }
            } 
            if (!fileIds.isEmpty()) {
                int existing = fileAttachmentService.listDisputeEvidence(id).size();
                if (existing + fileIds.size() > 5) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "申诉附图最多 5 张，当前已有 " + existing + " 张");
                }
                fileAttachmentService.bindEvidenceToDispute(userId, id, fileIds);
            }
            Long messageId = null;
            if (text != null) {
                DisputeMessage message = new DisputeMessage();
                message.setTicketId(id);
                message.setAuthorType("USER");
                message.setAuthorId(userId);
                message.setBody(text);
                disputeMessageRepository.save(message);
                messageId = message.getMessageId();
            }
            if (credential != null && messageId != null) {
                credential.setMessageId(messageId);
                supplementIdempotencyRepository.updateById(credential);
            } 
            auditService.appendLog(userId, "DISPUTE_SUPPLEMENT_EVIDENCE", DISPUTE, id,
                    SESSION + ticket.getSessionId() + "; evidenceCount=" + fileIds.size()
                            + ",noteLength=" + (text == null ? 0 : text.length())
                            + ",messageId=" + messageId);
            return toDto(disputeRepository.findById(id).orElseThrow());
        });
    }

    /** 撤回口径判定结果：billPaid=null 表示当前不可自助撤回（fail-closed）。 */
    record WithdrawQuote(Boolean billPaid, Integer chargeAmountCents, String blockedReason) {
        static WithdrawQuote blocked(String reason) {
            return new WithdrawQuote(null, null, reason);
        }
    }

    private static final String WITHDRAWN_MARKER = "CONSUMER_WITHDRAWN:";

    private static boolean isWithdrawnByConsumer(DisputeTicket ticket) {
        // 严格整段匹配：operatorNote 是运营可写文本，contains 判据可被备注里
        // 随手/故意写入的标记字符串伪造，令撤回幂等短路跳过扣款。
        return ticket.getOperatorNote() != null
                && java.util.regex.Pattern.compile(
                        "(^|\\| )" + WITHDRAWN_MARKER + "(PAID|CHARGED:[0-9]+)($| \\|)")
                        .matcher(ticket.getOperatorNote()).find();
    }

    /**
     * 消费者撤回标记里的实扣金额（P2-1）：PAID/CHARGED:0 = 0；CHARGED:n = n；
     * 非消费者撤回返回 null。用于结案文案区分「本次实扣 0」与真扣款，避免误报「扣款 ¥x」。
     */
    private static Integer withdrawnChargeCents(DisputeTicket ticket) {
        if (ticket == null || ticket.getOperatorNote() == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(^|\\| )" + WITHDRAWN_MARKER + "(PAID|CHARGED:([0-9]+))($| \\|)")
                .matcher(ticket.getOperatorNote());
        if (!m.find()) {
            return null;
        }
        if ("PAID".equals(m.group(2))) {
            return 0;
        }
        try {
            return Integer.valueOf(m.group(3));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 运营备注清洗：剔除撤回标记段，防经 close/reopen note 伪造幂等标记。 */
    private static String stripWithdrawnMarker(String note) {
        if (note == null) {
            return null;
        }
        String cleaned = note.replaceAll(
                "(^| \\| )" + WITHDRAWN_MARKER + "(PAID|CHARGED:[0-9]+)", "").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    /**
     * 撤回已付/未付判定（与 DTO billPaid/withdrawChargeAmountCents 同源，前端二次确认
     * 文案与后端扣款分支不得各算一套）：
     * <ul>
     *   <li>已付 = 订单应付为 0，或已全额退款（不得二次扣款），或**有效实收净额（已扣已退）**
     *       覆盖应付，或订单状态已 REFUNDED；</li>
     *   <li>未付 = 无订单且有识别清单（撤回按清单确认落单扣款），或订单 PENDING
     *       （报价 = 应付 − 净实收，clamp 到 [0, 应付]，即不超过剩余可收）；</li>
     *   <li>其余（无清单、订单 CANCELLED、非 PENDING 但净实收不足等）不可自助撤回，留运营处置。</li>
     * </ul>
     * P1-5（2026-12-31 复审）：旧实现拿**毛额**当已付证据（毛额 1000 已退 300 仍判「已付」⇒
     * 少收 300），现按净额报价并扣掉已退。
     */
    WithdrawQuote withdrawQuote(DisputeTicket ticket, CabinetOrder order,
                                Integer claimedAmountCents) {
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            return WithdrawQuote.blocked(null);
        }
        if (order == null) {
            if (claimedAmountCents != null && claimedAmountCents > 0) {
                return new WithdrawQuote(false, claimedAmountCents, null);
            }
            return WithdrawQuote.blocked(
                    "本单暂无可确认的账单清单，不能自助撤回，请等待客服核实处理");
        }
        int totalCents = Math.max(0, order.getTotalAmountCents());
        if (totalCents <= 0) {
            return new WithdrawQuote(true, 0, null);
        }
        // P1-5（2026-12-31 复审）：报价必须**扣掉已退**（净额口径），不能拿毛额当已付证据——
        //   毛额 1000 已退 300 的单，净实收只有 700，若按毛额判「已付」就少收了 300。
        // 口径（单源）：已全额退 ⇒ 不再扣（不得二次扣款）；净实收 ≥ 应付 ⇒ 已付；
        //   否则应扣 = 应付 − 净实收（clamp 到 [0, 应付]，即不超过剩余可收范围）。
        if (orderPaymentService.fullyRefunded(order)) {
            return new WithdrawQuote(true, 0, null);
        }
        int effectivePaidCents = Math.max(0, orderPaymentService.effectivePaidNetCents(order));
        String status = order.getStatus() == null ? "" : order.getStatus().toUpperCase();
        if (effectivePaidCents >= totalCents) {
            return new WithdrawQuote(true, 0, null);
        }
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(status)) {
            return new WithdrawQuote(true, 0, null);
        }
        int remainingCents = Math.min(totalCents, Math.max(0, totalCents - effectivePaidCents));
        if (remainingCents <= 0) {
            return new WithdrawQuote(true, 0, null);
        }
        if ("PENDING".equals(status)) {
            return new WithdrawQuote(false, remainingCents, null);
        }
        if (Set.of("PAID", STATUS_COMPLETED, PARTIAL_REFUNDED, "DISPUTED").contains(status)) {
            // 净实收不足但订单不是待支付：报价照实给差额（不静默按 0 扣款），
            // 自助补缴走不通时由调用方转人工（见 doWithdrawByConsumer 的状态闸）。
            return new WithdrawQuote(false, remainingCents, null);
        }
        return WithdrawQuote.blocked(
                "关联订单当前状态（" + status + "）不支持自助撤回，请联系客服处理");
    }

    /**
     * 消费者撤回争议（2026-12-30 拍板口径）：仅本人、仅 OPEN。
     * 已付款撤回不动钱（维持原账单结案）；未付款撤回按确认账单扣款——
     * 无订单走既有 confirmDisputedItems 按识别清单落单扣款，已有待支付订单
     * 走既有 collectByUser 补缴链（券/分账/收口同补缴口径，不另造扣款）。
     * 刻意不开外层事务（同 resolveTicket：扣款含渠道 HTTP）；工单分布式锁与
     * 运营/商户结案、补充证据同锁串行化。扣款未完成（余额不足/支付分异步）
     * 争议保持 OPEN 可重试；扣款成功但收尾失败时重试走已付分支，不重复扣款。
     * 重复撤回（已落撤回标记）幂等返回，不重复审计/通知/扣款。
     */
    public DisputeTicketDto withdrawByConsumer(Long userId, String ticketId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (ticketId == null || ticketId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ticketId required");
        }
        String id = ticketId.trim();
        return runWithDisputeTicketLock(id, () -> doWithdrawByConsumer(userId, id));
    }

    private DisputeTicketDto doWithdrawByConsumer(Long userId, String ticketId) {
        DisputeTicket ticket = disputeRepository.findById(ticketId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                .orElse(null);
        // 非本人统一 404，避免枚举泄露（同 getMyTicket/supplementEvidence 口径）
        if (session == null || !userId.equals(session.getUserId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND);
        }
        if (isWithdrawnByConsumer(ticket)
                && DisputeTicketTransitions.canReopen(ticket.getStatus())) {
            return toDto(ticket);
        }
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该争议已结案，不能撤回");
        }
        CabinetOrder order = orderRepository.findBySessionId(ticket.getSessionId())
                .orElse(null);
        WithdrawQuote quote = withdrawQuote(ticket, order,
                resolveClaimedAmountCents(ticket));
        if (quote.billPaid() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    quote.blockedReason() != null ? quote.blockedReason()
                            : "当前不能自助撤回，请联系客服处理");
        }
        boolean paid = quote.billPaid();
        int chargeCents = paid ? 0 : Math.max(0, quote.chargeAmountCents());
        String orderId = order == null ? null : order.getOrderId();
        if (!paid && order == null) {
            List<RecognizedItem> items = parseItems(ticket.getItems()).stream()
                    .filter(line -> line.skuId() != null && !line.skuId().isBlank()
                            && line.quantity() > 0)
                    .map(line -> new RecognizedItem(line.skuId(), line.quantity(), 1.0f))
                    .toList();
            if (items.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "本单暂无可确认的账单清单，不能自助撤回，请等待客服核实处理");
            }
            SettlementService.ConfirmDisputeResult settled =
                    settlementService.confirmDisputedItems(session, items);
            orderId = settled.order() == null ? null : settled.order().orderId();
            chargeCents = Math.max(0, settled.finalAmountCents());
            CabinetOrder chargedOrder = orderRepository.findBySessionId(ticket.getSessionId())
                    .orElse(null);
            if (!Boolean.TRUE.equals(withdrawQuote(ticket, chargedOrder,
                    resolveClaimedAmountCents(ticket)).billPaid())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "确认账单扣款未完成（应付 ¥" + String.format("%.2f", chargeCents / 100.0)
                                + "），争议保持处理中；请充值后重试撤回，或到订单中补缴");
            }
        } else if (!paid) {
            if (unpaidOrderService == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "补缴服务未装配，暂不能撤回未付争议");
            }
            // P1-5（2026-12-31 复审）：净实收不足的订单只有在 PENDING 时才能走补缴链
            // （collectByUser 的 prepareForUser 要求 STATUS_PENDING）；非 PENDING 直接给明确
            // 提示转人工，不能把 409 抛给用户看不懂、更不能按 0 扣款放行。
            if (order != null && order.getStatus() != null
                    && !"PENDING".equalsIgnoreCase(order.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "订单净实收不足且当前状态（" + order.getStatus() + "）不支持自助补缴，请联系客服处理");
            }
            // P1-2（2026-12-31）：本次实扣差额 = 有效实收增量（单源），不再用 total-chargeCents 反推。
            int paidBeforeCents = orderPaymentService.effectivePaidNetCents(order);
            unpaidOrderService.collectByUser(userId, orderId, null);
            CabinetOrder chargedOrder = orderRepository.findBySessionId(ticket.getSessionId())
                    .orElse(null);
            if (!Boolean.TRUE.equals(withdrawQuote(ticket, chargedOrder,
                    resolveClaimedAmountCents(ticket)).billPaid())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "确认账单扣款未完成（应付 ¥" + String.format("%.2f", chargeCents / 100.0)
                                + "），争议保持处理中；请充值后重试撤回，或到订单中补缴");
            }
            int netAfterCents = orderPaymentService.effectivePaidNetCents(
                    chargedOrder != null ? chargedOrder : order);
            chargeCents = Math.max(0, netAfterCents - paidBeforeCents);
        }
        try {
            // 经 self 代理进短事务（无代理的单测直调本类）；不用 target 变量中转，
            // 否则写端点归因静态链断在变量上（审计 DISPUTE_WITHDRAW_BY_CONSUMER 真实存在）。
            if (self != null) {
                return self.finalizeWithdrawByConsumer(userId, ticketId, paid,
                        chargeCents, orderId);
            }
            return finalizeWithdrawByConsumer(userId, ticketId, paid, chargeCents, orderId);
        } catch (RuntimeException e) {
            if (!paid) {
                // 钱已扣、工单未收尾：落 HIGH 异常留痕；重试撤回走已付分支收尾，不重复扣款
                try {
                    // P1-1（复审）：下面马上 rethrow，主事务回滚会把同事务的 HIGH 卡一并吞掉
                    // ⇒ 走独立事务上报（REQUIRES_NEW，自带去重与失败隔离）。
                    opsExceptionService.reportHighIndependent("DISPUTE_WITHDRAW_FINALIZE_FAILED",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                    session.getDeviceId(), session.getSessionId(), orderId, userId),
                            null,
                            "消费者撤回争议已扣款但工单收尾失败",
                            "ticketId=" + ticketId + " chargeCents=" + chargeCents
                                    + " error=" + e.getClass().getSimpleName()
                                    + ":" + e.getMessage());
                } catch (Exception reportFailure) {
                    log.error("failed to report dispute withdraw finalize failure ticket={}",
                            ticketId, reportFailure);
                }
            }
            throw e;
        }
    }

    /** 撤回收尾短事务：工单 RESOLVED（撤回标记）+ 会话/订单对齐 + 消息/审计/通知运营。 */
    @Transactional
    public DisputeTicketDto finalizeWithdrawByConsumer(Long userId, String ticketId,
                                                       boolean paid, int chargeCents,
                                                       String orderId) {
        DisputeTicket ticket = disputeRepository.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                .orElse(null);
        if (session == null || !userId.equals(session.getUserId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND);
        }
        if (isWithdrawnByConsumer(ticket)
                && DisputeTicketTransitions.canReopen(ticket.getStatus())) {
            return toDto(ticket);
        }
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该争议已结案，不能撤回");
        }
        ticket.setStatus(STATUS_RESOLVED);
        ticket.setResolvedAt(Instant.now());
        ticket.setResolutionItems(withdrawResolutionItems(ticket));
        String marker = WITHDRAWN_MARKER + (paid ? "PAID" : "CHARGED:" + chargeCents);
        String priorNote = stripWithdrawnMarker(ticket.getOperatorNote());
        ticket.setOperatorNote(priorNote == null || priorNote.isBlank()
                ? marker : priorNote + " | " + marker);
        disputeRepository.save(ticket);
        DisputeMessage message = new DisputeMessage();
        message.setTicketId(ticketId);
        message.setAuthorType("USER");
        message.setAuthorId(userId);
        message.setBody(paid ? "我已撤回争议，确认维持原账单"
                : "我已撤回争议，确认按账单扣款 ¥"
                        + String.format("%.2f", chargeCents / 100.0));
        disputeMessageRepository.save(message);
        opsExceptionService.resolveOpenForSession(userId, session.getSessionId(),
                "消费者撤回争议同步关闭异常");
        sessionService.transition(session, SessionState.COMPLETED);
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order ->
                alignOrderStatusAfterDisputeResolve(order, paid ? "KEEP" : CONFIRM));
        auditService.appendLog(userId, "DISPUTE_WITHDRAW_BY_CONSUMER", DISPUTE, ticketId,
                SESSION + ticket.getSessionId() + ";paid=" + paid
                        + ",chargeCents=" + chargeCents + ",orderId=" + orderId);
        notifyOpsWithdrawnAfterCommit(ticket, session, paid, chargeCents);
        notifyConsumerResolved(session, ticketId, paid ? "KEEP" : CONFIRM);
        return toDto(ticket);
    }

    /** 撤回结案清单：识别清单优先；申诉单清单为空时回填订单行，避免结案明细空白。 */
    private String withdrawResolutionItems(DisputeTicket ticket) {
        if (ticket.getItems() != null && !ticket.getItems().isBlank()
                && !"[]".equals(ticket.getItems().trim())) {
            return ticket.getItems();
        }
        if (orderLineRepository != null) {
            var order = orderRepository.findBySessionId(ticket.getSessionId());
            if (order.isPresent()) {
                List<RecognizedItem> lines = orderLineRepository
                        .findByOrderId(order.get().getOrderId()).stream()
                        .filter(line -> line.getSkuId() != null && line.getQuantity() > 0)
                        .map(line -> new RecognizedItem(line.getSkuId(), line.getQuantity(), 1.0f))
                        .toList();
                if (!lines.isEmpty()) {
                    return toJson(lines);
                }
            }
        }
        return ticket.getResolutionItems() != null ? ticket.getResolutionItems() : "[]";
    }

    /**
     * 通知运营：已认领单站内信直达处理人；未认领单走运营告警渠道广播。
     * 挂事务提交后执行，通知失败不毒化/回滚撤回事务（同 notifyDisputeRejectedIfKeep）。
     */
    private void notifyOpsWithdrawnAfterCommit(DisputeTicket ticket, ShoppingSession session,
                                               boolean paid, int chargeCents) {
        Long handlerId = ticket.getHandlerId();
        String title = "消费者已撤回争议";
        String body = "争议单 " + ticket.getTicketId() + "（会话 " + session.getSessionId()
                + "）已由消费者撤回结案，" + (paid ? "原账单已付，未再扣款"
                        : "已按确认账单扣款 ¥" + String.format("%.2f", chargeCents / 100.0))
                + "，无需再处理";
        Runnable notify = () -> {
            try {
                if (notificationService != null && handlerId != null
                        && handlerId >= CabinetConstants.OPERATOR_USER_ID_START) {
                    notificationService.notifyOpsInApp(handlerId, title, body,
                            DISPUTE, ticket.getTicketId());
                } else if (opsAlertDispatcher != null) {
                    opsAlertDispatcher.send("DISPUTE_WITHDRAWN", title, body);
                }
            } catch (RuntimeException e) {
                log.warn("dispute withdraw ops notify failed ticket={} err={}",
                        ticket.getTicketId(), e.getMessage());
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(new org.springframework.transaction.support
                            .TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            notify.run();
                        }
                    });
        } else {
            notify.run();
        }
    }

    @Transactional(readOnly = true)
    public List<DisputeTicketDto> listOpenTickets(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE);
        List<DisputeTicket> tickets = disputeRepository.findByStatusOrderByCreatedAtDesc("OPEN");
        java.util.Set<String> jiangyiVideoSessions = prefetchJiangyiVideoSessions(tickets);
        return tickets.stream().map(t -> toDto(t, false, jiangyiVideoSessions)).toList();
    }

    @Transactional(readOnly = true)
    public PageResult<DisputeTicketDto> listTickets(Long operatorId, DisputeTicketListQuery query) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE);
        // page<0 / size<=0 此前 PageRequest 直接抛 IllegalArgumentException 变 500；钳到合法区间
        Pageable pageable = PageRequest.of(Math.max(0, query.page()),
                Math.min(Math.max(1, query.size()), 100));
        // 全局账号无 deviceId 时 pushdown 返回 null ⇒ 走无范围 search，与工作台计数
        // countByStatus("OPEN") 同源：会话已删/设备不在 device_info 的孤儿工单也计得进、
        // 列得出。旧 intersectDeviceFilter 把「不限」物化为全表设备集合，孤儿工单被
        // searchByDeviceIds 的会话联表滤掉（有计数无明细）。域受限账号语义不变：
        // 传 deviceId 先过 requireDeviceAccess，不传则限定在 allowedDeviceIds 内。
        // 全局账号传非法 deviceId 时 pushdown 返回单值集合，列表为空而非 400/403。
        Collection<String> deviceScope = merchantScopeService.pushdownDeviceIds(operatorId, query.deviceId());
        Page<DisputeTicket> result;
        if (deviceScope != null && deviceScope.isEmpty()) {
            result = Page.empty(pageable);
        } else if (deviceScope != null) {
            result = disputeRepository.searchByDeviceIds(
                    blankToNull(query.status()), blankToNull(query.sessionId()), deviceScope, blankToNull(query.orderId()),
                    blankToNull(query.category()), blankToNull(query.reviewCode()),
                    blankToNull(query.keyword()), pageable);
        } else {
            result = disputeRepository.search(
                    blankToNull(query.status()), blankToNull(query.sessionId()), blankToNull(query.deviceId()),
                    blankToNull(query.orderId()),
                    blankToNull(query.category()), blankToNull(query.reviewCode()),
                    blankToNull(query.keyword()), pageable);
        }
        java.util.Set<String> jiangyiVideoSessions = prefetchJiangyiVideoSessions(result.getContent());
        return new PageResult<>(
                result.getContent().stream().map(t -> toDto(t, false, jiangyiVideoSessions)).toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    public record DisputeTicketListQuery(
            int page, int size, String status, String sessionId, String deviceId,
            String orderId, String category, String reviewCode, String keyword) {
        public DisputeTicketListQuery(int page, int size, String status, String sessionId,
                                      String deviceId, String orderId, String category,
                                      String reviewCode) {
            this(page, size, status, sessionId, deviceId, orderId, category, reviewCode, null);
        }
    }

    /** 运营按工单号取详情（深链 / 跨页打开）。 */
    @Transactional(readOnly = true)
    public DisputeTicketDto getTicket(Long operatorId, String ticketId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE);
        DisputeTicket ticket = disputeRepository.findById(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        return toDto(ticket);
    }

    @Transactional
    public DisputeTicketDto claimTicket(Long operatorId, String ticketId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE_RESOLVE);
        return runWithDisputeTicketLock(ticketId, () -> doClaimTicket(operatorId, ticketId, true));
    }

    @Transactional
    public DisputeTicketDto claimAsMerchant(Long userId, String ticketId) {
        permissionService.requirePermission(userId, "merchant:disputes:resolve");
        merchantPortalGuard.requireAccess(userId);
        return runWithDisputeTicketLock(ticketId, () -> doClaimTicket(userId, ticketId, false));
    }

    private DisputeTicketDto doClaimTicket(Long actorId, String ticketId, boolean ops) {
        DisputeTicket ticket = disputeRepository.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.TICKET_ALREADY_RESOLVED);
        }
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        if (ops) {
            merchantScopeService.requireDeviceAccess(actorId, session.getDeviceId());
        } else {
            merchantScopeService.requireDeviceAccess(actorId, session.getDeviceId());
        }
        String display = resolveActorDisplayName(actorId);
        String existing = ticket.getAssignee();
        if (existing != null && !existing.isBlank() && !existing.equals(display)) {
            // 运营可强抢；商户不可抢走他人认领
            if (!ops) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "工单已被「" + existing + "」认领");
            }
            log.info("dispute claim override ticketId={} from={} to={} actorId={}",
                    ticketId, existing, display, actorId);
        }
        applyAssignee(ticket, actorId);
        disputeRepository.save(ticket);
        // 认领/强抢变更工单归属：运营侧与商户侧均留审计（覆盖单条 claim、批量 batchClaim、商户认领）
        auditService.appendLog(actorId, ops ? "DISPUTE_CLAIM" : "MERCHANT_DISPUTE_CLAIM", DISPUTE,
                ticketId, "assignee=" + display + ",override=" + (existing != null && !existing.isBlank()));
        return toDto(ticket);
    }

    public ResolveDisputeResultDto resolveTicket(Long operatorId, String ticketId, ResolveDisputeRequest request) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE_RESOLVE);
        return runWithDisputeTicketLock(ticketId, () -> doResolveTicket(operatorId, ticketId, request));
    }

    /**
     * P3-4：系统自动免单（争议超时兜底，docs/P3_4_DISPUTE_AUTO_WAIVE_DESIGN.md）。
     * 跳过人工权限/设备范围校验——门控（超时来源/未认领/超时阈/防薅上限）由调度方负责；
     * 落账与状态对齐与人工 WAIVE 完全同链（resolveWaive + recordRecognitionVerdict +
     * 异常同步关闭 + 会话 COMPLETED + 订单对齐），operatorNote 打 AUTO_WAIVE 标记供防薅统计。
     * 已结案（并发/重复扫描）幂等返回 null。
     */
    @Transactional
    public ResolveDisputeResultDto autoWaiveTicket(String ticketId) {
        return runWithDisputeTicketLock(ticketId, () -> {
            DisputeTicket ticket = disputeRepository.findByIdForUpdate(ticketId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
            if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
                return null;
            }
            ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
            // 🔴 零资金不变量（结构性守卫）：自动免单仅限「从未扣款」的超时单（天然无订单）。
            // 会话挂有订单 ⇒ 可能产生真实退款（PAID 单退款走渠道 HTTP）⇒ 一律留人工。
            // 现状靠 assignee 门控「碰巧」挡住重开单（两条重开路径都不清认领人），此守卫把偶然变必然。
            if (orderRepository.findBySessionId(ticket.getSessionId()).isPresent()) {
                log.info("dispute auto-waive skipped (session has order, human only) ticket={}", ticketId);
                return null;
            }
            ResolveDisputeResultDto result =
                    resolveWaive(SystemConfigService.SYSTEM_OPERATOR_ID, ticket, session, false);
            ticket.setOperatorNote("AUTO_WAIVE");
            disputeRepository.save(ticket);
            recordRecognitionVerdict(ticket, WAIVE);
            opsExceptionService.resolveOpenForSession(SystemConfigService.SYSTEM_OPERATOR_ID,
                    session.getSessionId(), "争议结案(" + WAIVE + ")同步关闭异常");
            sessionService.transition(session, SessionState.COMPLETED);
            orderRepository.findBySessionId(session.getSessionId()).ifPresent(order ->
                    alignOrderStatusAfterDisputeResolve(order, WAIVE));
            notifyConsumerResolved(session, ticket.getTicketId(), WAIVE);
            return result;
        });
    }

    record DisputeResolvePlan(
            Long operatorId, String ticketId, String sessionId, String deviceId, String orderId, Long userId,
            String resolutionType, ResolveDisputeRequest body, String reason, boolean merchant,
            CsMoneyGuardService.Permit moneyPermit) {}

    private ResolveDisputeResultDto doResolveTicket(Long operatorId, String ticketId, ResolveDisputeRequest request) {
        DisputeResolvePlan plan = self.prepareResolveTicket(operatorId, ticketId, request);
        try {
            ShoppingSession session = requireSession(plan.sessionId());
            ResolveDisputeResultDto result = switch (plan.resolutionType()) {
                case "KEEP" -> executeKeep(plan, session);
                case WAIVE -> executeWaive(plan, session);
                case ADJUST, CONFIRM -> executeConfirm(plan, session);
                default -> throw new IllegalStateException("unexpected resolution: " + plan.resolutionType()); // NOSONAR java:S2583
            };
            try {
                return self.finalizeResolveTicket(plan, result);
            } catch (RuntimeException e) {
                reportFinalizeFailure(plan, e);
                throw e;
            }
        } catch (RuntimeException e) {
            // V625 执行/收尾失败释放额度预留，不占用日累计
            if (csMoneyGuardService != null) {
                csMoneyGuardService.release(plan.moneyPermit());
            }
            throw e;
        }
    }

    @Transactional
    public DisputeResolvePlan prepareResolveTicket(Long operatorId, String ticketId, ResolveDisputeRequest request) {
        DisputeTicket ticket = disputeRepository.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.TICKET_ALREADY_RESOLVED);
        }
        ShoppingSession session = requireSession(ticket.getSessionId());
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());

        ResolveDisputeRequest body = requireResolveRequest(request);
        String resolutionType = requireResolutionType(body.effectiveResolutionType());
        if ((ADJUST.equals(resolutionType) || CONFIRM.equals(resolutionType))
                && (body.items() == null || body.items().isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DISPUTE_ITEMS_REQUIRED);
        }
        validateVideoReviewGate(session, body);
        CabinetOrder order = orderRepository.findBySessionId(session.getSessionId()).orElse(null);
        if (order != null && CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())
                && !WAIVE.equals(resolutionType) && !"KEEP".equals(resolutionType)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_ALREADY_REFUNDED);
        }
        // V625 驳回/拒绝类裁决（KEEP）必须带具体理由，落消息并通知消费者（finalize）
        requireRejectReasonIfKeep(resolutionType, body);
        // V625 客服动钱额度守卫：免单/改单按订单额（无订单按申诉清单额）估算，
        // 超单笔/日累计或责任方 PLATFORM 抛 409 待审批（批准后相同参数重试放行）。
        if (csMoneyGuardService == null && !"KEEP".equals(resolutionType)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "客服动钱额度守卫未装配，拒绝动钱裁决");
        }
        CsMoneyGuardService.Permit moneyPermit = CsMoneyGuardService.Permit.none();
        if (!"KEEP".equals(resolutionType)) {
            int estimateCents = order != null ? Math.max(0, order.getTotalAmountCents()) : 0;
            Integer claimed = resolveClaimedAmountCents(ticket);
            if (claimed != null) {
                estimateCents = Math.max(estimateCents, claimed);
            }
            moneyPermit = csMoneyGuardService.reserve(new CsMoneyGuardService.MoneyIntent(
                    operatorId, WAIVE.equals(resolutionType) ? "WAIVE" : "ADJUST",
                    ticketId + ":" + resolutionType, ticketId,
                    order == null ? null : order.getOrderId(), estimateCents,
                    RefundResponsibility.normalize(body.responsibilityParty()),
                    "resolutionType=" + resolutionType));
        }
        try {
            // V605：prepare 事务内落责任方（工单+订单戳记），execute 的渠道退款/finalize 重读订单行。
            String responsibilityParty = stampRefundResponsibility(order, body.responsibilityParty(), true);
            ticket.setResponsibilityParty(responsibilityParty);
            disputeRepository.save(ticket);
            return new DisputeResolvePlan(operatorId, ticketId, session.getSessionId(), session.getDeviceId(),
                    order == null ? null : order.getOrderId(), session.getUserId(), resolutionType, body,
                    ticket.getReason(), false, moneyPermit);
        } catch (RuntimeException e) {
            // U-B5：reserve 已以 REQUIRES_NEW 独立提交 RESERVED 台账，prepare 后续
            // 失败时 plan 尚未返回、调用方拿不到 permit 释放，额度会被永久占用。
            // 此处释放（release 同样 REQUIRES_NEW，不随 prepare 回滚）再上抛。
            if (csMoneyGuardService != null) {
                csMoneyGuardService.release(moneyPermit);
            }
            throw e;
        }
    }

    @Transactional
    public ResolveDisputeResultDto finalizeResolveTicket(DisputeResolvePlan plan, ResolveDisputeResultDto result) {
        DisputeTicket ticket = disputeRepository.findByIdForUpdate(plan.ticketId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        ShoppingSession session = requireSession(plan.sessionId());
        if (plan.merchant()) {
            requireTicketDeviceAccess(plan.operatorId(), ticket);
        } else {
            merchantScopeService.requireDeviceAccess(plan.operatorId(), session.getDeviceId());
        }
        // prepare→execute→finalize 跨事务：锁过期/异常中心同步结案竞态下工单可能已非 OPEN。
        // 不复检会重复落 RESOLVED、重复计识别真值与消费者通知；宁可抛错走 finalize 失败上报。
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.TICKET_ALREADY_RESOLVED);
        }
        ticket.setStatus(STATUS_RESOLVED);
        ticket.setResolutionItems(resolutionItems(ticket, plan));
        ticket.setResolvedAt(Instant.now());
        applyAssignee(ticket, plan.operatorId());
        disputeRepository.save(ticket);
        recordRecognitionVerdict(ticket, plan.resolutionType());
        notifyDisputeRejectedIfKeep(plan.resolutionType(), plan.userId(), plan.sessionId());
        opsExceptionService.resolveOpenForSession(plan.operatorId(), session.getSessionId(),
                "争议结案(" + plan.resolutionType() + ")同步关闭异常");
        sessionService.transition(session, SessionState.COMPLETED);
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order ->
                alignOrderStatusAfterDisputeResolve(order, plan.resolutionType()));
        appendResolveAudit(plan, result);
        // V625 动钱台账落 EXECUTED（实际金额取调整额绝对值，免单取退款额）
        if (csMoneyGuardService != null && plan.moneyPermit() != null) {
            int actualCents = Math.abs(result.adjustmentCents());
            csMoneyGuardService.markExecuted(plan.moneyPermit(), actualCents);
        }
        // V625 驳回裁决理由落争议消息（sender=PLATFORM/MERCHANT）并站内信通知消费者
        if ("KEEP".equals(plan.resolutionType())
                && plan.body() != null && plan.body().rejectReason() != null
                && !plan.body().rejectReason().isBlank()) {
            String rejectReason = plan.body().rejectReason().trim();
            DisputeMessage message = new DisputeMessage();
            message.setTicketId(ticket.getTicketId());
            message.setAuthorType(plan.merchant() ? "MERCHANT" : "PLATFORM");
            message.setAuthorId(plan.operatorId());
            message.setBody("经核实维持原账单：" + rejectReason);
            disputeMessageRepository.save(message);
            if (notificationService != null && session.getUserId() != null) {
                try {
                    notificationService.notifyConsumerDirectInApp(session.getUserId(),
                            "dispute_rejected", "争议处理结果",
                            "经核实维持原账单：" + rejectReason, "DISPUTE",
                            ticket.getTicketId(),
                            "dispute-rejected:" + ticket.getTicketId() + ":" + message.getMessageId());
                } catch (RuntimeException e) {
                    log.warn("dispute reject notify failed ticket={} err={}",
                            ticket.getTicketId(), e.getMessage());
                }
            }
        } else {
            notifyConsumerResolved(session, ticket.getTicketId(), plan.resolutionType());
        }
        return result;
    }

    private ResolveDisputeResultDto executeKeep(DisputeResolvePlan plan, ShoppingSession session) {
        int originalAmount = orderRepository.findBySessionId(session.getSessionId())
                .filter(order -> !CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus()))
                .map(CabinetOrder::getTotalAmountCents)
                .orElse(0);
        return new ResolveDisputeResultDto(null, "KEEP", originalAmount, originalAmount, 0,
                "已复核，维持原账单");
    }

    private ResolveDisputeResultDto executeWaive(DisputeResolvePlan plan, ShoppingSession session) {
        boolean restore = RefundInventoryPolicy.resolve(
                plan.body().restoreInventory(), plan.body().reasonCode(), true);
        int refunded = settlementService.waiveAndRefund(session, restore);
        String message = refunded > 0
                ? "已免单，退还 ¥" + String.format("%.2f", refunded / 100.0)
                : "已免单，无需扣款";
        return new ResolveDisputeResultDto(null, WAIVE, refunded, 0, -refunded, message);
    }

    private ResolveDisputeResultDto executeConfirm(DisputeResolvePlan plan, ShoppingSession session) {
        List<RecognizedItem> manualItems = plan.body().items().stream()
                .filter(i -> i != null && i.quantity() > 0)
                .map(i -> new RecognizedItem(i.skuId(), i.quantity(), 1.0f))
                .toList();
        SettlementService.ConfirmDisputeResult settled =
                settlementService.confirmDisputedItems(session, manualItems);
        return new ResolveDisputeResultDto(settled.order(), plan.resolutionType(),
                settled.originalAmountCents(), settled.finalAmountCents(), settled.adjustmentCents(),
                buildAdjustMessage(settled));
    }

    private String resolutionItems(DisputeTicket ticket, DisputeResolvePlan plan) {
        if (WAIVE.equals(plan.resolutionType())) {
            return "[]";
        }
        if ("KEEP".equals(plan.resolutionType())) {
            return ticket.getItems() != null ? ticket.getItems() : "[]";
        }
        return toJson(plan.body().items());
    }

    private void appendResolveAudit(DisputeResolvePlan plan, ResolveDisputeResultDto result) {
        if (plan.merchant()) {
            return;
        }
        switch (plan.resolutionType()) {
            case WAIVE -> auditService.appendLog(plan.operatorId(), "DISPUTE_WAIVE", DISPUTE, plan.ticketId(),
                    "refund=" + Math.max(0, -result.adjustmentCents()));
            case "KEEP" -> auditService.appendLog(plan.operatorId(), "DISPUTE_KEEP_BILL", DISPUTE, plan.ticketId(),
                    SESSION + plan.sessionId() + " amount=" + result.originalAmountCents());
            case ADJUST, CONFIRM -> auditService.appendLog(plan.operatorId(), "DISPUTE_RESOLVE", DISPUTE, plan.ticketId(),
                    "type=" + plan.resolutionType() + " order=" + result.order().orderId()
                            + " delta=" + result.adjustmentCents());
            default -> throw new IllegalStateException("unexpected resolution: " + plan.resolutionType());
        }
    }

    private void reportFinalizeFailure(DisputeResolvePlan plan, RuntimeException failure) {
        try {
            opsExceptionService.reportHighIndependent("DISPUTE_FINALIZE_FAILED",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            plan.deviceId(), plan.sessionId(), plan.orderId(), plan.userId()),
                    null,
                    "争议资金已处理但工单收尾失败",
                    "ticketId=" + plan.ticketId() + " type=" + plan.resolutionType()
                            + " error=" + failure.getClass().getSimpleName() + ":" + failure.getMessage());
        } catch (Exception reportFailure) {
            log.error("failed to report dispute finalize failure ticket={}", plan.ticketId(), reportFailure);
        }
    }

    private ShoppingSession requireSession(String sessionId) {
        return sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
    }

    /** 消费者触达：结案/自动免单发 dispute_resolved 站内信（模板缺字段或未启用由 NotificationService 兜底）。 */
    private void notifyConsumerResolved(ShoppingSession session, String ticketId, String resolutionType) {
        notifyConsumerDispute(session, String.valueOf(ticketId), resolutionType,
                resolutionNotice(resolutionType));
    }

    private String resolutionNotice(String resolutionType) {
        return switch (resolutionType) {
            case WAIVE -> "经核实免单，本单不收费";
            case "KEEP" -> "维持原判定，订单费用保持";
            case "ADJUST" -> "已按实际商品调整订单费用";
            case "CONFIRM" -> "已确认消费，订单费用结清";
            default -> "已处理完成";
        };
    }

    /** 结案后订单状态与真实入账对齐，避免未支付却被标 PAID。 */
    private void alignOrderStatusAfterDisputeResolve(CabinetOrder order, String resolutionType) {
        if (!CabinetConstants.ORDER_STATUS_DISPUTED.equals(order.getStatus())) {
            return;
        }
        if (WAIVE.equals(resolutionType)) {
            order.setStatus(CabinetConstants.ORDER_STATUS_REFUNDED);
            if (order.getRefundedAt() == null) {
                order.setRefundedAt(Instant.now());
            }
            orderRepository.save(order);
            return;
        }
        int totalCents = Math.max(0, order.getTotalAmountCents());
        // P1-2（2026-12-31）：有效实收单源（max(流水净额, 冻结实收−已退)）——历史已付单可能
        // 没有 payment_operation 流水（paid_amount_cents 已冻结实收），只认流水会把已付单
        // 错置回 PENDING ⇒ pending-count+1 且 /pay 可再扣一次。
        int netPaid = orderPaymentService.effectivePaidNetCents(order);
        // P1-4（2026-12-31 复审）：已全额退款 ⇒ 必须落 REFUNDED（旧逻辑净额 0 ⇒ 落 PENDING ⇒
        // /pay 可再扣一次）。只看净额分不清「没付过」和「付过又全额退」。
        boolean fullyRefunded = orderPaymentService.fullyRefunded(order);
        // 毛额付足证据：曾经收满过全额（流水毛额 + 显式历史基数，或 冻结毛额）才允许落 PARTIAL_REFUNDED。
        int grossPaid = Math.max(
                Math.max(0, orderPaymentService.chargedCompletedCents(order.getOrderId()))
                        + Math.max(0, orderPaymentService.historicalBaseCents(order.getOrderId())),
                order.getPaidAmountCents());
        if (totalCents <= 0) {
            order.setStatus("PAID");
        } else if (fullyRefunded) {
            order.setStatus(CabinetConstants.ORDER_STATUS_REFUNDED);
        } else if (netPaid <= 0) {
            order.setStatus("PENDING");
        } else if (order.getRefundedCents() > 0 && netPaid < totalCents
                && grossPaid >= totalCents) {
            // P1-3（2026-12-31）：PARTIAL_REFUNDED 只在「毛额付足过、退了一部分」时落。
            // 部分支付 + 部分退款（毛额没付足）落该态会把差额锁死：该状态不能补缴，
            // 剩余应付永远收不回 ⇒ 保持 PENDING 保留补缴入口。
            order.setStatus(PARTIAL_REFUNDED);
        } else if (netPaid >= totalCents) {
            order.setStatus("PAID");
        } else {
            // 部分支付（0 < 有效实收 < 应付）：仍欠差额，保持待支付可补缴
            order.setStatus("PENDING");
        }
        orderRepository.save(order);
    }

    /**
     * Marks an open dispute ticket resolved when settlement was already applied elsewhere
     * (for example ops exception manual-resolve). Idempotent when no open ticket exists.
     */
    @Transactional
    public void closeOpenTicketForSession(Long operatorId, String sessionId, String resolutionType,
                                          List<ResolveDisputeRequest.ManualLineItem> lines) {
        disputeRepository.findBySessionId(sessionId).ifPresent(ticket -> {
            if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
                return;
            }
            String type = normalizeResolutionType(resolutionType);
            ticket.setStatus(STATUS_RESOLVED);
            ticket.setResolvedAt(Instant.now());
            applyAssignee(ticket, operatorId);
            if (WAIVE.equals(type)) {
                ticket.setResolutionItems("[]");
            } else if ("KEEP".equals(type)) {
                ticket.setResolutionItems(ticket.getItems() != null ? ticket.getItems() : "[]");
            } else {
                var manualItems = (lines == null ? List.<ResolveDisputeRequest.ManualLineItem>of() : lines).stream()
                        .filter(line -> line.quantity() > 0)
                        .map(line -> new RecognizedItem(line.skuId(), line.quantity(), 1.0f))
                        .toList();
                ticket.setResolutionItems(toJson(manualItems));
            }
            disputeRepository.save(ticket);
            recordRecognitionVerdict(ticket, type);
            sessionRepository.findById(sessionId).ifPresent(session ->
                    notifyDisputeRejectedIfKeep(type, session.getUserId(), sessionId));
            auditService.appendLog(operatorId, "DISPUTE_SYNC_FROM_OPS_EXCEPTION", DISPUTE, ticket.getTicketId(),
                    SESSION + sessionId + "; type=" + type);
            sessionRepository.findById(sessionId).ifPresent(session ->
                    notifyConsumerResolved(session, ticket.getTicketId(), type));
        });
    }

    @Transactional
    public DisputeTicketDto closeTicket(Long operatorId, String ticketId, CloseDisputeRequest request) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE_RESOLVE);
        // 行锁与 claim/resolve/reopen 串行化，避免 close 与 reopen 并发互相覆盖状态
        DisputeTicket ticket = disputeRepository.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        if (!DisputeTicketTransitions.canClose(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已解决的争议可关闭归档");
        }
        ticket.setStatus(STATUS_CLOSED);
        ticket.setClosedAt(Instant.now());
        // 未带 note（单条空体/批量归档）不得抹掉既有 operatorNote（如 AUTO_WAIVE 标记）
        String closeNote = stripWithdrawnMarker(trimToNull(request == null ? null : request.note()));
        if (closeNote != null) {
            ticket.setOperatorNote(closeNote);
        }
        disputeRepository.save(ticket);
        // R16-MA-175 家族：operatorNote 清空后 updateById 跳 null ⇒ 旧值残留。补 wrapper。
        if (ticket.getOperatorNote() == null) {
            disputeRepository.update(null, Wrappers.<DisputeTicket>lambdaUpdate()
                    .eq(DisputeTicket::getTicketId, ticketId)
                    .set(DisputeTicket::getOperatorNote, null));
        }
        auditService.appendLog(operatorId, "DISPUTE_CLOSE", DISPUTE, ticketId,
                SESSION + ticket.getSessionId());
        return toDto(ticket);
    }

    @Transactional
    public DisputeTicketDto reopenTicket(Long operatorId, String ticketId, ReopenDisputeRequest request) {
        permissionService.requirePermission(operatorId, PERM_OPS_DISPUTE_RESOLVE);
        DisputeTicket ticket = disputeRepository.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        if (DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            return toDto(ticket);
        }
        if (!DisputeTicketTransitions.canReopen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.TICKET_ALREADY_RESOLVED);
        }
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order -> {
            if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "已退款订单不可重新打开争议，避免重复退款");
            }
        });
        ticket.setStatus(DisputeTicketTransitions.OPEN);
        ticket.setPriority(normalizePriority(request != null ? request.priority() : ticket.getPriority()));
        // 重开即清除撤回幂等标记（无论是否带新备注）：重开后的工单再撤回必须重新走扣款判定，
        // 不能被旧标记短路成已撤回。运营备注同样清洗标记段防伪造。
        String reopenNote = stripWithdrawnMarker(trimToNull(request == null ? null : request.note()));
        ticket.setOperatorNote(reopenNote != null ? reopenNote
                : stripWithdrawnMarker(ticket.getOperatorNote()));
        ticket.setClosedAt(null);
        // 重开后仍带旧 resolvedAt 会让列表/详情/SLA 报表把 OPEN 单当已结案（wrapper 注释称置 NULL 却传旧值）
        ticket.setResolvedAt(null);
        ticket.setReopenedAt(Instant.now());
        if (ticket.getSlaDueAt() == null || !ticket.getSlaDueAt().isAfter(Instant.now())) {
            ticket.setSlaDueAt(CustomerServicePolicy.slaDueAt(ticket.getPriority(), Instant.now()));
        }
        sessionService.transition(session, SessionState.DISPUTED);
        // 三端一致：重开争议时订单也应回到 DISPUTED（与消费者申诉 fileByConsumer 对齐）
        orderRepository.findBySessionId(session.getSessionId()).ifPresent(order -> {
            if ("PAID".equals(order.getStatus()) || STATUS_COMPLETED.equals(order.getStatus())) {
                order.setStatus(CabinetConstants.ORDER_STATUS_DISPUTED);
                orderRepository.save(order);
            }
        });
        // M01：updateById 默认忽略 null 列，closedAt 等清空字段必须走显式 set(null) 的 wrapper 更新
        disputeRepository.update(null, reopenUpdateWrapper(ticket));
        auditService.appendLog(operatorId, "DISPUTE_REOPEN", DISPUTE, ticketId,
                SESSION + ticket.getSessionId());
        return toDto(ticket);
    }

    /** M01：重开工单的显式字段更新——实体值全量覆盖，closedAt/resolvedAt 显式置 NULL。 */
    private com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<DisputeTicket>
            reopenUpdateWrapper(DisputeTicket ticket) {
        return com.baomidou.mybatisplus.core.toolkit.Wrappers.<DisputeTicket>lambdaUpdate()
                .eq(DisputeTicket::getTicketId, ticket.getTicketId())
                .set(DisputeTicket::getStatus, ticket.getStatus())
                .set(DisputeTicket::getPriority, ticket.getPriority())
                .set(DisputeTicket::getOperatorNote, ticket.getOperatorNote())
                .set(DisputeTicket::getClosedAt, null)
                .set(DisputeTicket::getResolvedAt, null)
                .set(DisputeTicket::getReopenedAt, ticket.getReopenedAt())
                .set(DisputeTicket::getSlaDueAt, ticket.getSlaDueAt());
    }

    /**
     * 人工结案结论 → 识别准确率的**真值**（P0-1 阶段 B）。
     *
     * <p>不做云端识别的前提下，唯一的人工标注就是争议结案本身：
     * {@code KEEP}（维持原账单）= 人工认定账单与实物一致 ⇒ 识别**正确**；
     * {@code WAIVE}/{@code ADJUST}/{@code CONFIRM}（免单/改单/按确认清单）= 原账单与实物不符 ⇒ 识别**有误**。
     *
     * <p>唯一的三处调用点都在「人工把工单从 OPEN 处置掉」的分支上（运营结案 / 商户结案 / 异常中心同步结案），
     * 三者互斥（都要求 {@code canActWhileOpen}）⇒ 同一工单只计一次，分母不会被重复计数。
     */
    private void recordRecognitionVerdict(DisputeTicket ticket, String resolutionType) {
        String verdict = "KEEP".equals(resolutionType) ? "correct" : "wrong";
        metrics.recordHumanVerdict(verdict, resolveReviewCode(ticket));
    }

    /**
     * 裁决驳回（KEEP=维持原账单/用户责任）→ 风控驳回计数（2026-12-24 拍板：申诉本身不再
     * 触发拉黑，只统计驳回；达阈值降级+待人工确认，见 RiskControlService#onDisputeRejected）。
     *
     * <p>挂事务提交后执行：①裁决回滚不计数；②风控写失败不毒化裁决事务、不阻断裁决
     * （同事务内 catch 降级会把共享事务标 rollback-only）。三处人工结案入口互斥
     * （都要求 canActWhileOpen），同一工单只计一次。自动免单 WAIVE 不进此路。
     */
    private void notifyDisputeRejectedIfKeep(String resolutionType, Long userId, String sessionId) {
        if (!"KEEP".equals(resolutionType) || userId == null) {
            return;
        }
        Runnable notify = () -> {
            try {
                riskControlService.onDisputeRejected(userId, sessionId);
            } catch (RuntimeException e) {
                log.warn("onDisputeRejected failed userId={} sessionId={} err={}",
                        userId, sessionId, e.getMessage());
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(new org.springframework.transaction.support
                            .TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            notify.run();
                        }
                    });
        } else {
            notify.run();
        }
    }

    private ResolveDisputeResultDto resolveWaive(Long operatorId, DisputeTicket ticket, ShoppingSession session,
                                                 Boolean restoreInventoryFlag) {
        // CONCURRENCY: autoWaiveTicket 持争议分布式锁，且仅允许无订单零资金路径。
        // 自动免单无原因代码（误识别场景）：不猜工单文案，显式标记或默认回库
        boolean restore = RefundInventoryPolicy.resolve(restoreInventoryFlag, null, true);
        int refunded = settlementService.waiveAndRefund(session, restore);
        ticket.setStatus(STATUS_RESOLVED);
        ticket.setResolutionItems("[]");
        ticket.setResolvedAt(Instant.now());
        applyAssignee(ticket, operatorId);
        disputeRepository.save(ticket);
        auditService.appendLog(operatorId, "DISPUTE_WAIVE", DISPUTE, ticket.getTicketId(),
                "refund=" + refunded + "; restoreInventory=" + restore);
        String message;
        if (refunded > 0) {
            message = "已免单，退还 ¥" + String.format("%.2f", refunded / 100.0)
                    + (restore ? "，库存已回库" : "，库存未回库");
        } else {
            message = "已免单，无需扣款";
        }
        return new ResolveDisputeResultDto(null, WAIVE, refunded, 0, -refunded, message);
    }

    private static String buildAdjustMessage(SettlementService.ConfirmDisputeResult settled) {
        int delta = settled.adjustmentCents();
        if (settled.originalAmountCents() == 0) {
            return "已确认商品并扣款 ¥" + String.format("%.2f", settled.finalAmountCents() / 100.0);
        }
        if (delta > 0) {
            return "已改单，补扣 ¥" + String.format("%.2f", delta / 100.0);
        }
        if (delta < 0) {
            return "已改单，退还 ¥" + String.format("%.2f", (-delta) / 100.0);
        }
        return "已确认商品，金额不变";
    }

    /**
     * C 方案录像合规闸：
     * <ul>
     *   <li>会话有录像（video_uri 非空）⇒ 必须 {@code videoReviewed=true}</li>
     *   <li>会话无录像 ⇒ 必须 {@code noVideoAck=true}（运营确认无录像仍结案）</li>
     *   <li>两者不能同时为 true（互斥）；也不能同时为 null/false（未完成核验）</li>
     * </ul>
     * 适用于 ops / merchant 争议结案，以及异常中心人工处置（{@code OpsExceptionService}）。
     */
    void validateVideoReviewGate(ShoppingSession session, ResolveDisputeRequest body) {
        validateVideoReviewGate(session, body.videoReviewed(), body.noVideoAck());
    }

    /** 供异常中心等非争议请求体复用同一录像核验判据，避免另写一套阈值漂移。 */
    void validateVideoReviewGate(ShoppingSession session, Boolean reviewed, Boolean ack) {
        validateVideoReviewGate(hasVideoForReview(session), reviewed, ack);
    }

    /** 纯布尔重载：调用方已按统一“有录像”判据算好 hasVideo。 */
    static void validateVideoReviewGate(boolean hasVideo, Boolean reviewed, Boolean ack) {
        if (Boolean.TRUE.equals(reviewed) && Boolean.TRUE.equals(ack)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "录像核验冲突：不能同时勾选已核对和无录像");
        }
        if (hasVideo && !Boolean.TRUE.equals(reviewed)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该会话存在录像，结案前必须勾选「已对照录像核对」");
        }
        if (!hasVideo && !Boolean.TRUE.equals(ack)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该会话无可用录像，结案前必须勾选「无录像仍结案」");
        }
    }

    /**
     * MA-513：录像核验闸判据的<b>唯一真值源</b>——会话是否带录像（{@code shopping_session.video_uri} 非空）。
     *
     * <p>闸校验（{@link #validateVideoReviewGate}）与商户详情下发的
     * {@code MerchantDisputeDetailDto.videoReviewRequired} 共用本方法，杜绝两处判据漂移；
     * 客户端不得用「有无可播地址」或列表 {@code hasVideo} 反推（那两个判据与本判据不同源）。
     */
    static boolean hasSessionVideo(String videoUri) {
        return videoUri != null && !videoUri.isBlank();
    }

    /**
     * 2026-12-23：核验闸“有录像”统一判据 = 旧边缘 video_uri 非空 或 将邑视频台账存在非空 video_urls。
     * 将邑柜机从不上报 shopping_session.video_uri，只读它会把将邑单误判成无录像。
     */
    boolean hasVideoForReview(ShoppingSession session) {
        if (session == null) {
            return false;
        }
        if (hasSessionVideo(session.getVideoUri())) {
            return true;
        }
        return jiangyiOrderVideoService.hasPlayableVideo(session.getSessionId());
    }

    /** 列表路径批量预取将邑台账可播订单，避免逐行查库。 */
    private java.util.Set<String> prefetchJiangyiVideoSessions(List<DisputeTicket> tickets) {
        if (tickets == null || tickets.isEmpty()) {
            return java.util.Set.of();
        }
        List<String> ids = tickets.stream().map(DisputeTicket::getSessionId)
                .filter(id -> id != null && !id.isBlank()).map(String::trim).distinct().toList();
        if (ids.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<String> found = jiangyiOrderVideoService.orderNosWithPlayableVideo(ids);
        return found == null ? java.util.Set.of() : found;
    }

    /** 结案类型必填；兼容历史脚本把字段写成 action（由 DTO @JsonAlias 映射）。 */
    private static ResolveDisputeRequest requireResolveRequest(ResolveDisputeRequest request) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        return request;
    }

    /** V625 驳回/拒绝类裁决（KEEP=维持原账单）必须带具体理由（至少 4 字）。 */
    static void requireRejectReasonIfKeep(String resolutionType, ResolveDisputeRequest body) {
        if ("KEEP".equals(resolutionType)
                && !CustomerServicePolicy.isValidRejectReason(body == null ? null : body.rejectReason())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "驳回/维持原账单裁决必须填写具体理由（rejectReason，至少 4 字）");
        }
    }

    private static String requireResolutionType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DISPUTE_RESOLUTION_TYPE_REQUIRED);
        }
        String type = normalizeResolutionType(raw);
        if (!List.of("KEEP", WAIVE, CONFIRM, ADJUST).contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DISPUTE_RESOLUTION_TYPE_REQUIRED);
        }
        return type;
    }

    private static String normalizeResolutionType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return switch (raw.trim().toUpperCase()) {
            case "KEEP", "REJECT", "KEEP_BILL" -> "KEEP";
            case WAIVE, "FREE", "REFUND_ALL" -> WAIVE;
            case ADJUST, "补差", "退差" -> ADJUST;
            case CONFIRM, "CHARGE" -> CONFIRM;
            default -> raw.trim().toUpperCase();
        };
    }

    /**
     * 争议录像的将邑兜底（CB-030 一致性）。
     *
     * <p>旧边缘链路把购物录像写进 {@code shopping_session.video_uri}，而将邑柜机从不写这一列
     * —— 它的取货视频落在 {@code jiangyi_order_video}（{@code order_no} 即我方 {@code sessionId}，
     * 免映射枢纽约定）。所以只按会话列签发地址时，将邑柜机的争议页永远看不到录像，而同行与
     * 我们自己（商户端订单录像）都已能看 ⇒ 这里回退取将邑台账第一条可播放分片。</p>
     *
     * <p>任何一步失败都返回 {@code null}：复核是「能看就更好」，不能让 OSS 不可达把整个争议
     * 详情页拖垮（presign 走 gateway，存在真实网络调用）。</p>
     */
    /** 可播地址全集：MinIO 预签名优先（单段），将邑台账兜底并返回全部可播分片（双摄左/右两段）。 */
    private java.util.List<String> previewUrlsFor(String videoUri, String sessionId) {
        var minio = minioVideoService.presignPlaybackUrl(videoUri);
        if (minio.isPresent()) {
            return java.util.List.of(minio.get());
        }
        return jiangyiVideoFallbackUrls(sessionId);
    }

    private java.util.List<String> jiangyiVideoFallbackUrls(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return java.util.List.of();
        }
        java.util.List<String> urls = new java.util.ArrayList<>();
        try {
            for (JiangyiOrderVideoService.PlayUrlView view : jiangyiOrderVideoService.playByOrderNo(sessionId)) {
                for (JiangyiOrderVideoService.PlayUrlItem item : view.items()) {
                    if (item.playable() && item.url() != null && !item.url().isBlank()) {
                        urls.add(item.url());
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("争议录像回退将邑台账失败 sessionId={} reason={}", sessionId, e.toString());
        }
        return urls;
    }

    private DisputeTicketDto toDto(DisputeTicket ticket) {
        return toDto(ticket, true, null);
    }

    /**
     * @param includeVideoPreview 录像地址是否现场签发。列表路径传 false：
     *        presign 走 MinIO/将邑网关都是真实网络调用，逐行签发会把列表拖成 N+1
     *        （2026-10-11 收尾D）。运营要看录像时经详情端点（getTicket）按单签发。
     */
    private DisputeTicketDto toDto(DisputeTicket ticket, boolean includeVideoPreview) {
        return toDto(ticket, includeVideoPreview, null);
    }

    private DisputeTicketDto toDto(DisputeTicket ticket, boolean includeVideoPreview,
                                   java.util.Set<String> jiangyiVideoSessions) {
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId()).orElse(null);
        String deviceId = session != null ? session.getDeviceId() : null;
        List<OrderLineDto> suggested = enrichLines(parseItems(ticket.getItems()), deviceId);
        List<OrderLineDto> resolved = enrichLines(parseItems(ticket.getResolutionItems()), deviceId);
        String videoUri = session != null ? session.getVideoUri() : null;
        boolean videoReviewRequired = session != null && (hasSessionVideo(session.getVideoUri())
                || (jiangyiVideoSessions != null
                ? jiangyiVideoSessions.contains(session.getSessionId())
                : jiangyiOrderVideoService.hasPlayableVideo(session.getSessionId())));
        String sessionState = session != null ? session.getState().name() : null;
        String orderId = session != null ? session.getOrderId() : null;
        var orderOpt = orderRepository.findBySessionId(ticket.getSessionId());
        Integer billedAmountCents = orderOpt.map(this::resolveBilledAmountCents).orElse(null);
        Integer refundedAmountCents = orderOpt.map(this::resolveRefundedAmountCents).orElse(null);
        Integer claimedAmountCents = sumLineAmountCents(suggested);
        int memberDiscount = orderOpt.map(o -> o.getMemberDiscountCents()).orElse(0);
        int couponDiscount = orderOpt.map(o -> o.getCouponDiscountCents()).orElse(0);
        java.util.List<String> previewUrls = includeVideoPreview
                ? previewUrlsFor(videoUri, ticket.getSessionId())
                : java.util.List.of();
        String previewUrl = previewUrls.isEmpty() ? null : previewUrls.get(0);
        Instant now = Instant.now();
        boolean slaOverdue = DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())
                && ticket.getSlaDueAt() != null
                && !ticket.getSlaDueAt().isAfter(now);
        Long slaHoursRemaining = null;
        if (DisputeTicketTransitions.canActWhileOpen(ticket.getStatus()) && ticket.getSlaDueAt() != null && !slaOverdue) {
            slaHoursRemaining = ChronoUnit.HOURS.between(now, ticket.getSlaDueAt());
        }
        String reviewCode = resolveReviewCode(ticket);
        String displayReason = com.aicabinet.trade.support.MerchantNameSupport.disputeReason(
                reviewCode, ticket.getReason());
        var consumerCopy = com.aicabinet.common.util.DisputeConsumerCopy.reviewCopy(
                ticket.getStatus(), displayReason, billedAmountCents, refundedAmountCents);
        String statusLabel = com.aicabinet.common.util.DisputeConsumerCopy.statusLabel(
                ticket.getStatus(), billedAmountCents, refundedAmountCents);
        // P2-1（2026-12-31）：消费者撤回且本次实扣 0（已付维持原账单 / 0 元单）时，
        // 结案文案不得报「扣款 ¥x」，否则与撤回确认「不会再扣款」自相矛盾。
        Integer withdrawnCharge = withdrawnChargeCents(ticket);
        if (withdrawnCharge != null && withdrawnCharge <= 0) {
            consumerCopy = com.aicabinet.common.util.DisputeConsumerCopy.withdrawnNoChargeCopy();
            statusLabel = com.aicabinet.common.util.DisputeConsumerCopy.statusLabel(
                    "RESOLVED", 0, refundedAmountCents);
        }
        String amountDiff = com.aicabinet.common.util.DisputeConsumerCopy.amountDiffNote(
                claimedAmountCents, billedAmountCents, memberDiscount, couponDiscount);
        WithdrawQuote withdrawQuote = withdrawQuote(ticket, orderOpt.orElse(null),
                claimedAmountCents);
        return new DisputeTicketDto(
                ticket.getTicketId(), ticket.getSessionId(), deviceId, displayReason,
                ticket.getStatus(), suggested, resolved, ticket.getCreatedAt(), ticket.getResolvedAt(),
                videoUri, previewUrl, sessionState, orderId, billedAmountCents,
                ticket.getSlaDueAt(), slaOverdue, slaHoursRemaining,
                ticket.getCategory(), ticket.getPriority(), ticket.getOperatorNote(),
                ticket.getClosedAt(), ticket.getReopenedAt(), loadMessages(ticket.getTicketId()),
                fileAttachmentService.listDisputeEvidence(ticket.getTicketId()),
                reviewCode,
                parseDetectedClasses(ticket.getDetectedClasses()),
                refundedAmountCents,
                claimedAmountCents,
                session != null ? session.getDeviceName() : null,
                // 脱敏车道：存量 assignee 可能存了明文电话，DTO 出口再兜底脱敏
                com.aicabinet.trade.support.AuditPiiMask.maskText(ticket.getAssignee()),
                statusLabel,
                consumerCopy.title(),
                consumerCopy.detail(),
                amountDiff,
                previewUrls,
                videoReviewRequired,
                withdrawQuote.billPaid(),
                withdrawQuote.chargeAmountCents());
    }

    @Transactional(readOnly = true)
    public MerchantDisputeDetailDto getMerchantDetail(Long userId, String ticketId) {
        permissionService.requirePermission(userId, "merchant:disputes:list");
        merchantPortalGuard.requireAccess(userId);
        DisputeTicket ticket = requireTicket(ticketId);
        requireTicketDeviceAccess(userId, ticket);
        DisputeTicketDto dto = toMerchantDto(ticket);
        List<DisputeMessageDto> messages = loadMessages(ticket.getTicketId());
        boolean canReply = DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())
                && permissionService.hasPermission(userId, "merchant:disputes:reply");
        boolean canResolve = DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())
                && permissionService.hasPermission(userId, "merchant:disputes:resolve");
        return new MerchantDisputeDetailDto(dto, messages, canReply, canResolve,
                dto.videoReviewRequired());
    }

    /**
     * 商户有限结案：仅 KEEP / WAIVE / CONFIRM（不可 ADJUST 随意改价）。
     */
    public ResolveDisputeResultDto resolveAsMerchant(Long userId, String ticketId, ResolveDisputeRequest request) {
        permissionService.requirePermission(userId, "merchant:disputes:resolve");
        merchantPortalGuard.requireAccess(userId);
        return runWithDisputeTicketLock(ticketId, () -> doResolveAsMerchant(userId, ticketId, request));
    }

    private ResolveDisputeResultDto doResolveAsMerchant(Long userId, String ticketId, ResolveDisputeRequest request) {
        DisputeResolvePlan plan = self.prepareResolveAsMerchant(userId, ticketId, request);
        ShoppingSession session = requireSession(plan.sessionId());
        ResolveDisputeResultDto result = switch (plan.resolutionType()) {
            case "KEEP" -> executeKeep(plan, session);
            case WAIVE -> executeWaive(plan, session);
            case CONFIRM -> executeConfirm(plan, session);
            default -> throw new IllegalStateException("unexpected resolution: " + plan.resolutionType()); // NOSONAR java:S2583
        };
        ResolveDisputeResultDto finalized;
        try {
            finalized = self.finalizeResolveTicket(plan, result);
        } catch (RuntimeException e) {
            reportFinalizeFailure(plan, e);
            throw e;
        }
        auditService.appendLog(userId, "MERCHANT_DISPUTE_RESOLVE", DISPUTE, ticketId,
                "type=" + plan.resolutionType());
        return finalized;
    }

    @Transactional
    public DisputeResolvePlan prepareResolveAsMerchant(Long userId, String ticketId, ResolveDisputeRequest request) {
        DisputeTicket ticket = disputeRepository.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.TICKET_NOT_FOUND));
        requireTicketDeviceAccess(userId, ticket);
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.TICKET_ALREADY_RESOLVED);
        }
        ShoppingSession session = requireSession(ticket.getSessionId());

        ResolveDisputeRequest body = requireResolveRequest(request);
        String resolutionType = requireResolutionType(body.effectiveResolutionType());
        if (!Set.of("KEEP", WAIVE, CONFIRM).contains(resolutionType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户结案仅支持：维持原单 / 免单退款 / 按确认清单");
        }
        // M-3：商户「按确认清单结案」必须显式回传 items（前端已展示清单与金额后再确认）；
        // 识别结果本身正是争议对象，服务端不得再用识别建议清单静默补全并真实扣款。
        if (CONFIRM.equals(resolutionType) && (body.items() == null || body.items().isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.DISPUTE_ITEMS_REQUIRED);
        }
        validateVideoReviewGate(session, body);
        CabinetOrder order = orderRepository.findBySessionId(session.getSessionId()).orElse(null);
        if (order != null && CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())
                && !WAIVE.equals(resolutionType) && !"KEEP".equals(resolutionType)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.ORDER_ALREADY_REFUNDED);
        }
        requireRejectReasonIfKeep(resolutionType, body);
        // V605：商户结案强制 MERCHANT（商户不得把自家免单成本转嫁平台）。
        ticket.setResponsibilityParty(stampRefundResponsibility(order, body.responsibilityParty(), false));
        disputeRepository.save(ticket);
        return new DisputeResolvePlan(userId, ticketId, session.getSessionId(), session.getDeviceId(),
                order == null ? null : order.getOrderId(), session.getUserId(), resolutionType, body,
                ticket.getReason(), true, CsMoneyGuardService.Permit.none());
    }

    @Transactional
    public MerchantDisputeDetailDto replyAsMerchant(Long userId, String ticketId,
                                                    MerchantReplyDisputeRequest request) {
        permissionService.requirePermission(userId, "merchant:disputes:reply");
        merchantPortalGuard.requireAccess(userId);
        DisputeTicket ticket = requireTicket(ticketId);
        requireTicketDeviceAccess(userId, ticket);
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待处理工单可回复");
        }
        String body = request != null && request.body() != null ? request.body().trim() : "";
        if (body.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "回复内容不能为空");
        }
        if (body.length() > 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "回复内容不能超过 1024 字");
        }
        DisputeMessage message = new DisputeMessage();
        message.setTicketId(ticket.getTicketId());
        message.setAuthorType("MERCHANT");
        message.setAuthorId(userId);
        message.setBody(body);
        disputeMessageRepository.save(message);
        auditService.appendLog(userId, "MERCHANT_DISPUTE_REPLY", DISPUTE, ticket.getTicketId(), body);
        return self.getMerchantDetail(userId, ticketId);
    }

    private DisputeTicketDto toMerchantDto(DisputeTicket ticket) {
        return toMerchantDto(ticket, true);
    }

    /** 同 toDto：列表路径传 false，避免逐行签发（收尾D）。 */
    private DisputeTicketDto toMerchantDto(DisputeTicket ticket, boolean includeVideoPreview) {
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId()).orElse(null);
        String deviceId = session != null ? session.getDeviceId() : null;
        List<OrderLineDto> suggested = enrichLines(parseItems(ticket.getItems()), deviceId);
        List<OrderLineDto> resolved = enrichLines(parseItems(ticket.getResolutionItems()), deviceId);
        String sessionState = session != null ? session.getState().name() : null;
        String orderId = session != null ? session.getOrderId() : null;
        String videoUri = session != null ? session.getVideoUri() : null;
        boolean videoReviewRequired = hasVideoForReview(session);
        java.util.List<String> previewUrls = includeVideoPreview
                ? previewUrlsFor(videoUri, ticket.getSessionId())
                : java.util.List.of();
        String previewUrl = previewUrls.isEmpty() ? null : previewUrls.get(0);
        var orderOpt = orderRepository.findBySessionId(ticket.getSessionId());
        Integer billedAmountCents = orderOpt.map(this::resolveBilledAmountCents).orElse(null);
        Integer refundedAmountCents = orderOpt.map(this::resolveRefundedAmountCents).orElse(null);
        Integer claimedAmountCents = sumLineAmountCents(suggested);
        int memberDiscount = orderOpt.map(o -> o.getMemberDiscountCents()).orElse(0);
        int couponDiscount = orderOpt.map(o -> o.getCouponDiscountCents()).orElse(0);
        Instant now = Instant.now();
        boolean slaOverdue = DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())
                && ticket.getSlaDueAt() != null
                && !ticket.getSlaDueAt().isAfter(now);
        Long slaHoursRemaining = null;
        if (DisputeTicketTransitions.canActWhileOpen(ticket.getStatus()) && ticket.getSlaDueAt() != null && !slaOverdue) {
            slaHoursRemaining = ChronoUnit.HOURS.between(now, ticket.getSlaDueAt());
        }
        String reviewCode = resolveReviewCode(ticket);
        String displayReason = com.aicabinet.trade.support.MerchantNameSupport.disputeReason(
                reviewCode, ticket.getReason());
        var consumerCopy = com.aicabinet.common.util.DisputeConsumerCopy.reviewCopy(
                ticket.getStatus(), displayReason, billedAmountCents, refundedAmountCents);
        String statusLabel = com.aicabinet.common.util.DisputeConsumerCopy.statusLabel(
                ticket.getStatus(), billedAmountCents, refundedAmountCents);
        // P2-1（2026-12-31）：消费者撤回且本次实扣 0（已付维持原账单 / 0 元单）时，
        // 结案文案不得报「扣款 ¥x」，否则与撤回确认「不会再扣款」自相矛盾。
        Integer withdrawnCharge = withdrawnChargeCents(ticket);
        if (withdrawnCharge != null && withdrawnCharge <= 0) {
            consumerCopy = com.aicabinet.common.util.DisputeConsumerCopy.withdrawnNoChargeCopy();
            statusLabel = com.aicabinet.common.util.DisputeConsumerCopy.statusLabel(
                    "RESOLVED", 0, refundedAmountCents);
        }
        String amountDiff = com.aicabinet.common.util.DisputeConsumerCopy.amountDiffNote(
                claimedAmountCents, billedAmountCents, memberDiscount, couponDiscount);
        WithdrawQuote withdrawQuote = withdrawQuote(ticket, orderOpt.orElse(null),
                claimedAmountCents);
        return new DisputeTicketDto(
                ticket.getTicketId(), ticket.getSessionId(), deviceId, displayReason,
                ticket.getStatus(), suggested, resolved, ticket.getCreatedAt(), ticket.getResolvedAt(),
                videoUri, previewUrl, sessionState, orderId, billedAmountCents,
                ticket.getSlaDueAt(), slaOverdue, slaHoursRemaining,
                ticket.getCategory(), ticket.getPriority(), ticket.getOperatorNote(),
                ticket.getClosedAt(), ticket.getReopenedAt(), List.of(),
                // H58：商户无既有附件下载接口权限（仅 operator/上传者），改发带签名的临时 URL
                fileAttachmentService.listDisputeEvidenceRows(ticket.getTicketId()).stream()
                        .map(fileAttachmentService::toMerchantEvidenceDto)
                        .toList(),
                reviewCode,
                parseDetectedClasses(ticket.getDetectedClasses()),
                refundedAmountCents,
                claimedAmountCents,
                session != null ? session.getDeviceName() : null,
                com.aicabinet.trade.support.AuditPiiMask.maskText(ticket.getAssignee()),
                statusLabel,
                consumerCopy.title(),
                consumerCopy.detail(),
                amountDiff,
                previewUrls,
                videoReviewRequired,
                withdrawQuote.billPaid(),
                withdrawQuote.chargeAmountCents());
    }

    Integer resolveBilledAmountCents(CabinetOrder order) {
        if (order == null) {
            return null;
        }
        int charged = Math.max(0, orderPaymentService.chargedCompletedCents(order.getOrderId()));
        if (charged > 0) {
            return charged;
        }
        int original = Math.max(0, order.getOriginalAmountCents());
        if (original > 0) {
            return original;
        }
        int total = Math.max(0, order.getTotalAmountCents());
        return total > 0 ? total : null;
    }

    Integer resolveRefundedAmountCents(CabinetOrder order) {
        if (order == null) {
            return null;
        }
        int refundedOps = Math.max(0, orderPaymentService.refundedCompletedCents(order.getOrderId()));
        if (refundedOps > 0) {
            return refundedOps;
        }
        int refunded = Math.max(0, order.getRefundedCents());
        if (refunded > 0) {
            int charged = Math.max(0, orderPaymentService.chargedCompletedCents(order.getOrderId()));
            if (charged > 0) {
                return Math.min(refunded, charged);
            }
            return refunded;
        }
        if (CabinetConstants.ORDER_STATUS_REFUNDED.equals(order.getStatus())) {
            int original = Math.max(0, order.getOriginalAmountCents());
            int total = Math.max(0, order.getTotalAmountCents());
            int amount = original > 0 ? original : total;
            return amount > 0 ? amount : null;
        }
        return null;
    }

    private static Integer sumLineAmountCents(List<OrderLineDto> lines) {
        if (lines == null || lines.isEmpty()) {
            return null;
        }
        int sum = 0;
        for (OrderLineDto line : lines) {
            if (line == null) {
                continue;
            }
            sum += Math.max(0, line.lineAmountCents());
        }
        return sum > 0 ? sum : null;
    }

    /** 争议建议行金额合计（SKU 现价 × 数量），供商户列表等轻量映射复用。 */
    public Integer resolveClaimedAmountCents(DisputeTicket ticket) {
        if (ticket == null) {
            return null;
        }
        String deviceId = sessionRepository.findById(ticket.getSessionId())
                .map(ShoppingSession::getDeviceId)
                .orElse(null);
        return sumLineAmountCents(enrichLines(parseItems(ticket.getItems()), deviceId));
    }

    private DisputeTicket requireTicket(String ticketId) {
        return disputeRepository.findById(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "争议工单不存在"));
    }

    private void requireTicketDeviceAccess(Long userId, DisputeTicket ticket) {
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId()).orElse(null);
        if (session == null || session.getDeviceId() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND);
        }
        merchantFeaturePackService.requireDevicePack(
                userId, session.getDeviceId(), MerchantFeaturePacks.BIZ);
    }

    private List<DisputeMessageDto> loadMessages(String ticketId) {
        List<DisputeMessage> rows = disputeMessageRepository.findByTicketIdOrderByCreatedAtAsc(ticketId);
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<Long> authorIds = rows.stream()
                .map(DisputeMessage::getAuthorId)
                .filter(id -> id != null && id > 0)
                .collect(Collectors.toSet());
        Map<Long, String> names = userInfoRepository.findAllById(authorIds).stream()
                .collect(Collectors.toMap(
                        com.aicabinet.trade.domain.UserInfo::getUserId,
                        // 脱敏车道：作者无姓名时回落电话必须脱敏（消费者/商户/运营互看）
                        u -> u.getName() != null && !u.getName().isBlank()
                                ? u.getName()
                                : com.aicabinet.common.util.PhoneMask.mask(u.getPhoneNumber()),
                        (a, b) -> a, java.util.HashMap::new));
        return rows.stream()
                .map(m -> new DisputeMessageDto(
                        m.getMessageId(),
                        m.getAuthorType(),
                        m.getAuthorId(),
                        resolveAuthorName(m, names),
                        m.getBody(),
                        m.getCreatedAt()))
                .toList();
    }

    private static String resolveAuthorName(DisputeMessage message, Map<Long, String> names) {
        if (message.getAuthorId() != null && names.containsKey(message.getAuthorId())) {
            return names.get(message.getAuthorId());
        }
        return switch (message.getAuthorType() != null ? message.getAuthorType() : "") {
            case "MERCHANT" -> "商户";
            case "PLATFORM" -> "平台客服";
            case "OPERATOR" -> "平台运营";
            case "SYSTEM" -> "系统";
            default -> message.getAuthorType();
        };
    }

    /** 结案时写入处理人展示名（姓名优先，否则手机号，再否则 userId）。 */
    private void applyAssignee(DisputeTicket ticket, Long actorId) {
        if (ticket == null || actorId == null) {
            return;
        }
        ticket.setAssignee(resolveActorDisplayName(actorId));
        if (actorId > 0) {
            ticket.setHandlerId(actorId);
        }
    }

    private String resolveActorDisplayName(Long actorId) {
        return userInfoRepository.findById(actorId)
                .map(u -> {
                    if (u.getName() != null && !u.getName().isBlank()) {
                        return u.getName().trim();
                    }
                    if (u.getPhoneNumber() != null && !u.getPhoneNumber().isBlank()) {
                        // 脱敏车道：assignee 落库展示名不得存明文电话
                        return com.aicabinet.common.util.PhoneMask.mask(u.getPhoneNumber().trim());
                    }
                    return String.valueOf(actorId);
                })
                .orElse(String.valueOf(actorId));
    }

    private List<OrderLineDto> parseItems(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<RecognizedItem> items = objectMapper.readValue(json,
                    new TypeReference<>() {});
            return items.stream()
                    .map(i -> new OrderLineDto(i.skuId(), i.skuId(), i.quantity(), 0, 0))
                    .toList();
        } catch (Exception e) {
            log.warn("dispute parseItems failed, return empty", e);
            return List.of();
        }
    }

    private List<OrderLineDto> enrichLines(List<OrderLineDto> lines, String deviceId) {
        if (lines.isEmpty()) {
            return lines;
        }
        List<String> skuIds = lines.stream().map(OrderLineDto::skuId).distinct().toList();
        var catalogs = skuCatalogRepository.findAllById(skuIds);
        Map<String, com.aicabinet.trade.domain.SkuCatalog> byId = catalogs.stream()
                .collect(Collectors.toMap(com.aicabinet.trade.domain.SkuCatalog::getSkuId, c -> c, (a, b) -> a, java.util.HashMap::new));
        return lines.stream()
                .map(line -> {
                    var sku = byId.get(line.skuId());
                    int unit = sku != null ? Math.max(0, sku.getPriceCents()) : 0;
                    if (skuPricingService != null && deviceId != null && !deviceId.isBlank() && sku != null) {
                        unit = Math.max(0, skuPricingService.resolveUnitPriceCents(deviceId, sku));
                    }
                    int qty = line.quantity();
                    return new OrderLineDto(
                            line.skuId(),
                            sku != null ? sku.getSkuName() : line.skuName(),
                            qty,
                            unit,
                            unit * qty,
                            line.batchNo(),
                            line.slotId(),
                            line.imageUrl(),
                            sku != null && sku.getUnit() != null && !sku.getUnit().isBlank()
                                    ? sku.getUnit().trim()
                                    : line.unit());
                })
                .toList();
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim())) {
            return null;
        }
        return value.trim();
    }

    private static String normalizeCategory(String raw) {
        if (raw == null || raw.isBlank()) {
            return USER_APPEAL;
        }
        return switch (raw.trim().toUpperCase()) {
            case USER_APPEAL, RECOGNITION, "VIDEO_MISSING", "PAYMENT", "INVENTORY", "OTHER" ->
                    raw.trim().toUpperCase();
            default -> "OTHER";
        };
    }

    /** V625 统一 P0-P3（历史 URGENT/HIGH/NORMAL/LOW 归一，见 CustomerServicePolicy）。 */
    private static String normalizePriority(String raw) {
        return CustomerServicePolicy.normalizePriority(raw);
    }

    private static String priorityForRecognition(RecognitionOutcome recognition) {
        if (recognition == null) {
            return "P1";
        }
        if (recognition.items() == null || recognition.items().isEmpty()) {
            return "P1";
        }
        return recognition.overallConfidence() < 0.6f ? "P1" : "P2";
    }

    static String reviewCodeFor(RecognitionOutcome recognition, String reason) {
        List<String> detected = recognition != null && recognition.detectedClasses() != null
                ? recognition.detectedClasses() : List.of();
        boolean emptyItems = recognition == null
                || recognition.items() == null
                || recognition.items().isEmpty();
        String r = reason != null ? reason : "";
        String version = recognition != null && recognition.modelVersion() != null
                ? recognition.modelVersion().toLowerCase() : "";
        String gravityOrMock = reviewCodeForGravityOrMock(version, r);
        if (gravityOrMock != null) {
            return gravityOrMock;
        }
        if (emptyItems && !detected.isEmpty()) {
            return "UNMAPPED";
        }
        if (emptyItems || r.contains("未识别")) {
            return "EMPTY";
        }
        if (r.contains("置信") || r.contains("阈值")) {
            return "LOW_CONF";
        }
        if (r.contains("白名单") || r.contains("视觉状态") || r.contains("未登记")) {
            return "WHITELIST";
        }
        return "NEED_REVIEW";
    }

    private static String reviewCodeForGravityOrMock(String version, String reason) {
        if (version.contains("gravity-mismatch") || reason.contains("视觉与重力")) {
            return "GRAVITY_MISMATCH";
        }
        if (version.contains("mock") || version.contains("fallback")
                || reason.contains("模拟") || reason.contains("非生产精度")) {
            return "MOCK";
        }
        if (version.contains("gravity-fill") || reason.contains("仅有重力")) {
            return "GRAVITY_FILL";
        }
        return null;
    }

    private static String resolveReviewCode(DisputeTicket ticket) {
        if (ticket.getReviewCode() != null && !ticket.getReviewCode().isBlank()) {
            return ticket.getReviewCode().trim().toUpperCase();
        }
        if (!RECOGNITION.equals(ticket.getCategory())) {
            return null;
        }
        return reviewCodeFor(null, ticket.getReason());
    }

    private List<String> parseDetectedClasses(String raw) {
        if (raw == null || raw.isBlank() || "null".equals(raw) || "[]".equals(raw.trim())) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            log.warn("dispute parseDetectedClasses failed raw={}", raw, e);
            return List.of();
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String disputeTicketLockKey(String ticketId) {
        return "dispute:ticket:" + ticketId;
    }

    @FunctionalInterface
    private interface LockedOrderSupplier<T> {
        T get(CabinetOrder order);
    }

    /**
     * 订单支付锁 + 行锁。
     *
     * <p>审计 §10#60（锁序反转）：全仓结算链的锁序是 <b>session:settle → order-pay</b>
     * ——{@code settleManual} / {@code confirmDisputedItems} 先拿会话锁，随后
     * {@code chargeOrder} / {@code applyPaymentDelta} 再拿订单锁。本方法原来反着来
     * （先订单锁，动作里的 {@code waiveAndRefund} 再取会话锁），于是「消费者结算」与
     * 「运营退款」并发时：A 持会话锁等订单锁、B 持订单锁等会话锁，双方各等 5s 后各抛 409。
     * 现按统一锁序把会话锁提到最外层（会话 id 由订单只读查出；订单不存在时退化为只拿订单锁，
     * 动作内会按 404 报出）。Redisson 锁同线程可重入，内层 {@code waiveAndRefund} 再取同一把
     * 会话锁是加计数，不会自锁。</p>
     */
    private <T> T runWithOrderPaymentLock(String orderId, LockedOrderSupplier<T> action) {
        String sessionId = orderRepository.findById(orderId)
                .map(CabinetOrder::getSessionId)
                .orElse(null);
        if (sessionId == null) {
            return runWithOrderLockOnly(orderId, action);
        }
        return settlementService.runWithSessionSettleLock(sessionId,
                () -> runWithOrderLockOnly(orderId, action));
    }

    private <T> T runWithOrderLockOnly(String orderId, LockedOrderSupplier<T> action) {
        if (!distributedLockService.tryLock(OrderPaymentService.orderPaymentLockKey(orderId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单支付处理中，请稍后重试");
        }
        try {
            CabinetOrder locked = orderRepository.findByIdForUpdate(orderId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
            return action.get(locked);
        } catch (ResponseStatusException | BalanceInsufficientException e) {
            // 原样穿透：同 OrderPaymentService（审计 P1-1），包成 500 会毒化事务并打断 F1-B 信号链
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(OrderPaymentService.orderPaymentLockKey(orderId));
        }
    }

    private <T> T runWithDisputeTicketLock(String ticketId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(disputeTicketLockKey(ticketId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "争议处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException | BalanceInsufficientException e) {
            // 原样穿透：同 OrderPaymentService（审计 P1-1）
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(disputeTicketLockKey(ticketId));
        }
    }
}

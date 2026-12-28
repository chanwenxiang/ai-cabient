package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.*;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.RecognitionResult;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.RecognitionResultMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.service.view.OrderViewAssembler;
import com.aicabinet.trade.support.ApiMessages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 运营会话/订单查询与导出（原 AdminDashboardService 会话订单簇）。
 * Pass 3F：Catalog/Device 之后切片。
 */
@Service
public class OpsSessionOrderQueryService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(OpsSessionOrderQueryService.class);

    /** 交付上限 5000 行（ExportGuardAspect 封顶）；查询多取 1 行探截断——
     *  只取恰好 5000 时切面无从区分「正好 5000」与「还有更多」，会把截断标成未截断（第15轮）。 */
    private static final int EXPORT_QUERY_LIMIT = 5001;
    /** 工作台「待支付」与订单页 overdue=1 对齐：超过该分钟仍 PENDING 计入。 */
    public static final int UNPAID_OPS_OVERDUE_MINUTES = 30;
    private static final String STATUS_PENDING = "PENDING";
    private static final String CREATEDAT = "createdAt";
    /** 与工作台 staleSessions / 前端「仅滞留」一致：仅未终态活跃会话。 */
    static final List<SessionState> STUCK_ACTIVE_STATES = List.of(
            SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING,
            SessionState.RECOGNIZING, SessionState.WAITING_UPLOAD, SessionState.SETTLING
    );

    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final OrderRevenueSplitMapper splitRepository;
    private final SettlementService settlementService;
    private final AdminAuditService auditService;
    private final PaymentService paymentService;
    private final RefundPolicyService refundPolicyService;
    private final OrderViewAssembler orderViewAssembler;
    private final SessionService sessionService;
    private final ConsumerPreauthService consumerPreauthService;
    private final DisputeService disputeService;

    /**
     * 识别结果（可选注入）：开门记录识别时长 = 识别结果落库时刻 - 关门时刻。
     * 构造器不加参，避免打断既有手工构造点；未注入（单测）时识别时长为 null（前端显暂无），
     * 绝不回落会话 updated_at 假算——updated_at 会被后续运维动作刷新，越旧的单时长越大。
     */
    private RecognitionResultMapper recognitionResultRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecognitionResultRepository(RecognitionResultMapper recognitionResultRepository) {
        this.recognitionResultRepository = recognitionResultRepository;
    }

    public OpsSessionOrderQueryService(PermissionService permissionService,
                                       MerchantScopeService merchantScopeService,
                                       ShoppingSessionMapper sessionRepository,
                                       CabinetOrderMapper orderRepository,
                                       CabinetOrderLineMapper orderLineMapper,
                                       OrderRevenueSplitMapper splitRepository,
                                       SettlementService settlementService,
                                       AdminAuditService auditService,
                                       PaymentService paymentService,
                                       RefundPolicyService refundPolicyService,
                                       OrderViewAssembler orderViewAssembler,
                                       SessionService sessionService,
                                       ConsumerPreauthService consumerPreauthService,
                                       @org.springframework.context.annotation.Lazy DisputeService disputeService) {
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineMapper;
        this.splitRepository = splitRepository;
        this.settlementService = settlementService;
        this.auditService = auditService;
        this.paymentService = paymentService;
        this.refundPolicyService = refundPolicyService;
        this.orderViewAssembler = orderViewAssembler;
        this.sessionService = sessionService;
        this.consumerPreauthService = consumerPreauthService;
        this.disputeService = disputeService;
    }

    public PageResult<AdminSessionDto> listSessions(Long operatorId, int page, int size,
                                                      String deviceId, SessionState state) {
        return listSessions(operatorId, new SessionListQuery(
                page, size, deviceId, state, null, null, null, null, null, false, 30, null));
    }

    public PageResult<AdminSessionDto> listSessions(Long operatorId, SessionListQuery query) {
        permissionService.requirePermission(operatorId, "ops:session:list");
        requireValidSessionRange(query.from(), query.to());
        Pageable pageable = pageRequest(query.page(), query.size());
        if (stuckFilterMatchesNothing(query.stuckOnly(), query.state())) {
            return new PageResult<>(List.of(), pageable.getPageNumber(), pageable.getPageSize(), 0);
        }
        Instant updatedBefore = query.stuckOnly()
                ? Instant.now().minus(Math.max(query.stuckMinutes(), 1), ChronoUnit.MINUTES)
                : null;
        // 滞留 = 活跃态 + updated_at 早于阈值；禁止只按时间，否则已完成历史单全进「仅滞留」
        Collection<SessionState> stuckStates = query.stuckOnly() && query.state() == null
                ? STUCK_ACTIVE_STATES
                : null;
        Page<ShoppingSession> result = querySessions(
                operatorId,
                new SessionQueryCriteria(
                        query.deviceId(), query.state(), stuckStates, query.sessionId(), query.userId(),
                        query.from(), query.to(), query.keyword(), updatedBefore, query.sessionKind()),
                pageable);
        Map<String, Instant> recognitionEndBySession = loadRecognitionEndBySession(result.getContent());
        return new PageResult<>(
                result.getContent().stream()
                        .map(s -> toSessionDto(s, recognitionEndBySession.get(s.getSessionId())))
                        .toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    public record SessionListQuery(
            int page, int size, String deviceId, SessionState state,
            String sessionId, Long userId, Instant from, Instant to, String keyword,
            boolean stuckOnly, int stuckMinutes,
            /** 会话类型（CONSUMER/RESTOCK/OPS/STOCKTAKE），MA-007 起服务端化；空=不筛。 */
            String sessionKind) {}

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long operatorId, int page, int size, String deviceId) {
        return listOrders(operatorId, new OrderListQuery(
                page, size, deviceId, null, false, null, null, null, null, null, null, null, null, false));
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(
            Long operatorId, int page, int size, String deviceId, String status) {
        return listOrders(operatorId, new OrderListQuery(
                page, size, deviceId, status, false, null, null, null, null, null, null, null, null, false));
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(
            Long operatorId, int page, int size, String deviceId, String status, boolean overdueOnly) {
        return listOrders(operatorId, new OrderListQuery(
                page, size, deviceId, status, overdueOnly, null, null, null, null, null, null, null, null, false));
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long operatorId, OrderListQuery query) {
        permissionService.requirePermission(operatorId, "ops:order:list");
        requireValidOrderRange(query.from(), query.to());
        Pageable pageable = pageRequest(query.page(), query.size());
        String status = query.status();
        Instant createdBefore = null;
        if (query.overdueOnly()) {
            createdBefore = Instant.now().minus(UNPAID_OPS_OVERDUE_MINUTES, ChronoUnit.MINUTES);
            if (status == null || status.isBlank()) {
                status = STATUS_PENDING;
            } else if (!STATUS_PENDING.equals(status.trim())) {
                // overdue 是「超时未付」口径：带其它状态时此前变成「该状态且创建时间够早」，
                // 与页面/工作台计数口径分叉，宁可 400 也不静默给错集合
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "overdue 仅适用于待支付订单");
            }
        }
        Page<CabinetOrder> result = queryOrders(
                operatorId,
                new OrderQueryCriteria(
                        query.deviceId(), status, createdBefore, query.from(), query.to(),
                        query.orderId(), query.userId(), query.sessionId(),
                        query.payTradeNo(), query.payChannel(), query.keyword(),
                        query.excludeZeroAmount()),
                pageable);
        List<String> orderIds = result.getContent().stream().map(CabinetOrder::getOrderId).toList();
        Map<String, List<CabinetOrderLine>> linesByOrder = loadOrderLinesByOrderIds(orderIds);
        Map<String, String> splitStatusByOrder = loadSplitStatusByOrderIds(orderIds);
        Map<String, String> skuImages = preloadSkuImages(linesByOrder);
        Map<String, String> refundPolicyByDevice = new java.util.HashMap<>();
        return new PageResult<>(
                result.getContent().stream()
                        .map(o -> toOrderSummary(
                                o,
                                linesByOrder.getOrDefault(o.getOrderId(), List.of()),
                                splitStatusByOrder.get(o.getOrderId()),
                                skuImages, refundPolicyByDevice))
                        .toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    public record OrderListQuery(
            int page, int size, String deviceId, String status, boolean overdueOnly,
            String orderId, Long userId, String sessionId, String payTradeNo, String payChannel,
            Instant from, Instant to, String keyword, boolean excludeZeroAmount) {}

    public long countOverdueUnpaidOrders(Long operatorId) {
        Instant cutoff = Instant.now().minus(UNPAID_OPS_OVERDUE_MINUTES, ChronoUnit.MINUTES);
        return queryOrders(operatorId, null, STATUS_PENDING, cutoff, PageRequest.of(0, 1)).getTotalElements();
    }

    @Transactional(readOnly = true)
    public OrderReadModel getOrder(Long operatorId, String orderId) {
        permissionService.requirePermission(operatorId, "ops:order:list");
        CabinetOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, order.getDeviceId());
        if (order.getSessionId() == null || order.getSessionId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
        }
        OrderReadModel detail = settlementService.getOrderBySession(order.getSessionId());
        // 按 session 取单：同 session 多单/脏数据时可能取回另一单，范围校验查的是请求单的柜，
        // 不校验身份会把别柜订单详情发给无权运营，且抽屉退款会对着错单出款
        if (detail == null || !order.getOrderId().equals(detail.orderId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ORDER_NOT_FOUND);
        }
        return detail;
    }

    @Transactional
    public AdminSessionDto cancelSession(Long operatorId, String sessionId) {
        permissionService.requirePermission(operatorId, "ops:session:cancel");
        ShoppingSession session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        if (EnumSet.of(SessionState.COMPLETED, SessionState.CANCELLED, SessionState.FAILED).contains(session.getState())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.SESSION_FINISHED);
        }
        // 识别/结算中请走异常中心，避免截断库存与录像链路
        if (EnumSet.of(SessionState.WAITING_UPLOAD, SessionState.RECOGNIZING, SessionState.SETTLING, SessionState.DISPUTED)
                .contains(session.getState())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "识别/结算中的会话请到异常中心处理，不可直接取消");
        }
        SessionState previous = session.getState();
        if (previous == SessionState.SHOPPING) {
            // R20-7（2026-11-12）：购物中直接取消=免单——用户已把货拿走，会话被置 CANCELLED 后
            // 既无订单也无争议单，且预授权 FROZEN 没有清扫器覆盖（FAILED 清扫器只扫 FAILED）。
            // 与 C09/开门超时同口径：先释放 hold，再转 DISPUTED 并建争议工单，由异常中心
            // 按视频/识别结果人工判定收款还是免单。
            cancelShoppingSessionAsDispute(operatorId, session);
            return toSessionDto(session);
        }
        // CREATED/OPENING：门未开或刚开门，取消合法；但必须释放预授权，否则 FROZEN 悬挂
        consumerPreauthService.releaseIfFrozen(session);
        sessionService.transition(session, SessionState.CANCELLED);
        auditService.appendLog(operatorId, "SESSION_CANCEL", "SESSION", sessionId,
                "device=" + session.getDeviceId() + " previous=" + previous);
        return toSessionDto(session);
    }

    /** R20-7：购物中会话的运营取消 → 转争议（可收可退），不做免单。 */
    private void cancelShoppingSessionAsDispute(Long operatorId, ShoppingSession session) {
        String sessionId = session.getSessionId();
        String reason = "运营尝试取消购物中会话，转人工核验是否已取货";
        try {
            consumerPreauthService.releaseIfFrozen(session);
        } catch (Exception e) {
            log.error("ops cancel 释放预授权失败，继续转争议 sessionId={}", sessionId, e);
        }
        session.setFailReason(reason);
        sessionService.transition(session, SessionState.DISPUTED);
        try {
            disputeService.createTimeoutTicket(session, reason);
        } catch (Exception ticketEx) {
            log.warn("ops cancel 转争议建单失败 sessionId={}", sessionId, ticketEx);
        }
        auditService.appendLog(operatorId, "SESSION_CANCEL_TO_DISPUTE", "SESSION", sessionId,
                "device=" + session.getDeviceId() + " 购物中取消转争议（R20-7）：" + reason);
        log.warn("ops cancel shopping session converted to dispute session={} device={} operator={}",
                sessionId, session.getDeviceId(), operatorId);
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long operatorId, String deviceId) {
        return exportOrdersCsv(operatorId, new OrderExportQuery(
                deviceId, null, "orders", null, null, null, null, null, null, null, null, false));
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long operatorId, String deviceId, String status, String mode) {
        return exportOrdersCsv(operatorId, new OrderExportQuery(
                deviceId, status, mode, null, null, null, null, null, null, null, null, false));
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long operatorId, OrderExportQuery query) {
        permissionService.requirePermission(operatorId, "ops:order:export");
        requireValidOrderRange(query.from(), query.to());
        String status = query.status();
        Instant createdBefore = null;
        if (query.overdueOnly()) {
            createdBefore = Instant.now().minus(UNPAID_OPS_OVERDUE_MINUTES, ChronoUnit.MINUTES);
            if (status == null || status.isBlank()) {
                status = STATUS_PENDING;
            } else if (!STATUS_PENDING.equals(status.trim())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "overdue 仅适用于待支付订单");
            }
        }
        Pageable pageable = PageRequest.of(0, EXPORT_QUERY_LIMIT, Sort.by(Sort.Direction.DESC, CREATEDAT));
        Page<CabinetOrder> page = queryOrders(
                operatorId,
                new OrderQueryCriteria(
                        query.deviceId(), status, createdBefore, query.from(), query.to(),
                        query.orderId(), query.userId(), query.sessionId(),
                        query.payTradeNo(), query.payChannel(), query.keyword(),
                        query.excludeZeroAmount()),
                pageable);
        boolean byLines = query.mode() != null
                && (query.mode().equalsIgnoreCase("lines") || query.mode().equalsIgnoreCase("product"));
        if (byLines) {
            // R20 P2-14：逐单 findByOrderId 是 N+1（一页 EXPORT_QUERY_LIMIT 单 ⇒ 同量级查询）。
            // 一次 in(...) 取回再分组；顺序由 findByOrderIds 的 line id ASC 保证（见 loadOrderLinesByOrderIds）。
            Map<String, List<CabinetOrderLine>> linesByOrderId = loadOrderLinesByOrderIds(
                    page.getContent().stream().map(CabinetOrder::getOrderId).toList());
            StringBuilder sb = new StringBuilder(
                    "orderId,deviceId,status,skuId,skuName,quantity,unitPriceCents,lineAmountCents,createdAt,batchNo\n");
            for (CabinetOrder o : page.getContent()) {
                List<CabinetOrderLine> lines =
                        linesByOrderId.getOrDefault(o.getOrderId(), List.of());
                if (lines.isEmpty()) {
                    // 无订单行：数量/单价/行金额未知，留空列——此前导 0,0,0 假零，
                    // 对账方会把缺行订单读成 0 元成交（未知金额不得导假 0）。
                    sb.append(csv(o.getOrderId())).append(',')
                            .append(csv(o.getDeviceId())).append(',')
                            .append(csv(o.getStatus())).append(',')
                            .append(',').append(',').append(",,,,")
                            .append(csv(o.getCreatedAt() == null ? "" : String.valueOf(o.getCreatedAt())))
                            .append(',').append('\n');
                    continue;
                }
                for (CabinetOrderLine line : lines) {
                    sb.append(csv(o.getOrderId())).append(',')
                            .append(csv(o.getDeviceId())).append(',')
                            .append(csv(o.getStatus())).append(',')
                            .append(csv(line.getSkuId())).append(',')
                            .append(csvText(line.getSkuName())).append(',')
                            .append(line.getQuantity()).append(',')
                            .append(line.getUnitPriceCents()).append(',')
                            .append(line.getLineAmountCents()).append(',')
                            .append(csv(o.getCreatedAt() == null ? "" : String.valueOf(o.getCreatedAt())))
                            .append(',').append(csv(line.getBatchNo())).append('\n');
                }
            }
            return sb.toString().getBytes(StandardCharsets.UTF_8);
        }
        List<String> orderIds = page.getContent().stream().map(CabinetOrder::getOrderId).toList();
        Map<String, List<CabinetOrderLine>> linesByOrder = loadOrderLinesByOrderIds(orderIds);
        Map<String, String> splitStatusByOrder = loadSplitStatusByOrderIds(orderIds);
        Map<String, String> skuImages = preloadSkuImages(linesByOrder);
        Map<String, String> refundPolicyByDevice = new java.util.HashMap<>();
        StringBuilder sb = new StringBuilder(
                "orderId,sessionId,userId,deviceId,merchantId,totalAmountCents,originalAmountCents,status,payChannel,"
                        + "payTradeNo,paymentOperationId,lineCount,lineSummary,inventoryDeducted,"
                        + "couponDiscountCents,memberDiscountCents,refundPolicy,refundedCents,refundedAt,createdAt,splitStatus,"
                        + "activityDiscountCents,grossAmountCents,paidAt\n");
        for (CabinetOrder o : page.getContent()) {
            OrderReadModel row = toOrderSummary(
                    o,
                    linesByOrder.getOrDefault(o.getOrderId(), List.of()),
                    splitStatusByOrder.get(o.getOrderId()),
                    skuImages, refundPolicyByDevice);
            sb.append(csv(row.orderId())).append(',')
                    .append(csv(row.sessionId())).append(',')
                    .append(row.userId() == null ? "" : row.userId()).append(',')
                    .append(csv(row.deviceId())).append(',')
                    .append(csv(row.merchantId())).append(',')
                    .append(row.totalAmountCents()).append(',')
                    .append(row.originalAmountCents()).append(',')
                    .append(csv(row.status())).append(',')
                    .append(csv(row.payChannel())).append(',')
                    .append(csv(row.payTradeNo())).append(',')
                    .append(csv(row.paymentOperationId())).append(',')
                    .append(row.lineCount()).append(',')
                    .append(csvText(row.lineSummary())).append(',')
                    .append(row.inventoryDeducted()).append(',')
                    .append(row.couponDiscountCents()).append(',')
                    .append(row.memberDiscountCents()).append(',')
                    .append(csv(row.refundPolicy())).append(',')
                    .append(row.refundedCents()).append(',')
                    .append(csv(row.refundedAt() == null ? "" : String.valueOf(row.refundedAt()))).append(',')
                    .append(csv(row.createdAt() == null ? "" : String.valueOf(row.createdAt()))).append(',')
                    .append(csv(row.splitStatus() == null ? "" : row.splitStatus())).append(',')
                    .append(row.activityDiscountCents()).append(',')
                    .append(row.grossAmountCents()).append(',')
                    .append(csv(row.paidAt() == null ? "" : String.valueOf(row.paidAt()))).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public record OrderExportQuery(
            String deviceId, String status, String mode,
            String orderId, Long userId, String sessionId, String payTradeNo, String payChannel,
            Instant from, Instant to, String keyword, boolean excludeZeroAmount,
            boolean overdueOnly) {
        /** 兼容既有构造点：不带 overdue = 不按超时未付过滤。 */
        public OrderExportQuery(String deviceId, String status, String mode,
                                String orderId, Long userId, String sessionId, String payTradeNo,
                                String payChannel, Instant from, Instant to, String keyword,
                                boolean excludeZeroAmount) {
            this(deviceId, status, mode, orderId, userId, sessionId, payTradeNo, payChannel,
                    from, to, keyword, excludeZeroAmount, false);
        }
    }

    public record SessionExportQuery(
            String deviceId, SessionState state,
            String sessionId, Long userId, Instant from, Instant to, String keyword,
            boolean stuckOnly, int stuckMinutes,
            /** 与列表同一套类型口径（MA-007）：导出必须跟筛选走，否则导出结果与页面不一致。 */
            String sessionKind) {}

    public byte[] exportSessionsCsv(Long operatorId, String deviceId, SessionState state) {
        return exportSessionsCsv(operatorId, new SessionExportQuery(
                deviceId, state, null, null, null, null, null, false, 30, null));
    }

    public byte[] exportSessionsCsv(Long operatorId, SessionExportQuery query) {
        permissionService.requirePermission(operatorId, "ops:session:export");
        requireValidSessionRange(query.from(), query.to());
        Pageable pageable = PageRequest.of(0, EXPORT_QUERY_LIMIT, Sort.by(Sort.Direction.DESC, CREATEDAT));
        Instant updatedBefore = query.stuckOnly()
                ? Instant.now().minus(Math.max(query.stuckMinutes(), 1), ChronoUnit.MINUTES)
                : null;
        Collection<SessionState> stuckStates = query.stuckOnly() && query.state() == null
                ? STUCK_ACTIVE_STATES
                : null;
        Page<ShoppingSession> page = stuckFilterMatchesNothing(query.stuckOnly(), query.state())
                ? Page.empty(pageable)
                : querySessions(
                        operatorId,
                        new SessionQueryCriteria(
                                query.deviceId(), query.state(), stuckStates, query.sessionId(), query.userId(),
                                query.from(), query.to(), query.keyword(), updatedBefore, query.sessionKind()),
                        pageable);
        StringBuilder sb = new StringBuilder(
                "sessionId,userId,deviceId,state,sessionKind,entryChannel,orderId,failReason,"
                        + "openTime,closeTime,createdAt,updatedAt,preauthCents,preauthStatus,shoppingDurationMs\n");
        for (ShoppingSession s : page.getContent()) {
            Integer preauthCents = preauthCentsForDisplay(s.getPreauthCents(), s.getPreauthStatus());
            Long shoppingMs = shoppingDurationMs(s.getOpenTime(), s.getCloseTime());
            sb.append(csv(s.getSessionId())).append(',')
                    .append(s.getUserId() == null ? "" : s.getUserId()).append(',')
                    .append(csv(s.getDeviceId())).append(',')
                    .append(s.getState() == null ? "" : s.getState()).append(',')
                    .append(csv(DeviceValidationService.sessionKind(s))).append(',')
                    .append(csv(s.getEntryChannel())).append(',')
                    .append(csv(s.getOrderId())).append(',')
                    .append(csvText(s.getFailReason())).append(',')
                    .append(csv(instantText(s.getOpenTime()))).append(',')
                    .append(csv(instantText(s.getCloseTime()))).append(',')
                    .append(csv(instantText(s.getCreatedAt()))).append(',')
                    .append(csv(instantText(s.getUpdatedAt()))).append(',')
                    .append(preauthCents == null ? "" : preauthCents).append(',')
                    .append(csv(s.getPreauthStatus())).append(',')
                    .append(shoppingMs == null ? "" : shoppingMs).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** 第14轮：page<0 / size<=0 此前 PageRequest.of 直接抛 IllegalArgument 变 500；钳制到合法域。 */
    static Pageable pageRequest(int page, int size) {
        return PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
    }

    private static String csv(String value) {
        // S3/审计 P1-7：统一走 CsvCells——补公式注入中和与 \r 覆盖（订单/开门记录导出，流量最大）
        return com.aicabinet.trade.support.CsvCells.escape(value);
    }

    /** 自由文本列（商品名/行摘要/失败原因）：嵌入 PII 脱敏后再转义。 */
    private static String csvText(String value) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(value);
    }

    private record SessionQueryCriteria(
            String deviceId, SessionState state, Collection<SessionState> states,
            String sessionId, Long userId,
            Instant from, Instant to, String keyword, Instant updatedBefore, String sessionKind) {}

    private record OrderQueryCriteria(
            String deviceId, String status, Instant createdBefore, Instant createdFrom, Instant createdTo,
            String orderId, Long userId, String sessionId, String payTradeNo, String payChannel,
            String keyword, boolean excludeZeroAmount) {}

    private Page<ShoppingSession> querySessions(
            Long operatorId, SessionQueryCriteria criteria, Pageable pageable) {
        Collection<String> deviceScope = merchantScopeService.intersectDeviceFilter(operatorId, criteria.deviceId());
        if (deviceScope != null && deviceScope.isEmpty()) {
            return Page.empty(pageable);
        }
        String deviceFilter = (criteria.deviceId() != null && !criteria.deviceId().isBlank())
                ? criteria.deviceId().trim() : null;
        Collection<String> scopeFilter = deviceFilter == null ? deviceScope : null;
        return sessionRepository.findByFiltersOrderByUpdatedAtDesc(
                new ShoppingSessionMapper.SessionFilterCriteria(
                        deviceFilter,
                        scopeFilter,
                        criteria.state(),
                        criteria.states(),
                        blankToNull(criteria.sessionId()),
                        criteria.userId(),
                        criteria.from(),
                        criteria.to(),
                        blankToNull(criteria.keyword()),
                        criteria.updatedBefore(),
                        criteria.sessionKind()),
                pageable);
    }

    private Page<CabinetOrder> queryOrders(
            Long operatorId, String deviceId, String status, Instant createdBefore, Pageable pageable) {
        return queryOrders(operatorId,
                new OrderQueryCriteria(deviceId, status, createdBefore, null, null,
                        null, null, null, null, null, null, false),
                pageable);
    }

    private Page<CabinetOrder> queryOrders(
            Long operatorId, OrderQueryCriteria criteria, Pageable pageable) {
        Collection<String> deviceScope = merchantScopeService.intersectDeviceFilter(operatorId, criteria.deviceId());
        if (deviceScope != null && deviceScope.isEmpty()) {
            return Page.empty(pageable);
        }
        String statusFilter = (criteria.status() != null && !criteria.status().isBlank())
                ? criteria.status().trim() : null;
        String deviceFilter = (criteria.deviceId() != null && !criteria.deviceId().isBlank())
                ? criteria.deviceId().trim() : null;
        Collection<String> scopeFilter = deviceFilter == null ? deviceScope : null;
        return orderRepository.findByFiltersOrderByCreatedAtDesc(
                new CabinetOrderMapper.OrderFilterCriteria(
                        deviceFilter,
                        scopeFilter,
                        statusFilter,
                        criteria.createdBefore(),
                        criteria.createdFrom(),
                        criteria.createdTo(),
                        blankToNull(criteria.orderId()),
                        criteria.userId(),
                        blankToNull(criteria.sessionId()),
                        blankToNull(criteria.payTradeNo()),
                        blankToNull(criteria.payChannel()),
                        blankToNull(criteria.keyword()),
                        criteria.excludeZeroAmount()),
                pageable);
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    /**
     * 批量取订单行并按下单号分组（R20 P2-14）。
     *
     * <p>走 {@code findByOrderIds} 而不是内联 {@code selectList(in(...))}：后者不带排序，
     * 行摘要（{@code lineSummary}）与导出 CSV 的行顺序会随执行计划漂移；前者按
     * {@code line id ASC} 排，与逐单版 {@code findByOrderId} 同序——这是一条**导出产物**，
     * 顺序变了就是 diff 变了。分组容器用 {@link LinkedHashMap} 保持同样顺序。</p>
     */
    private Map<String, List<CabinetOrderLine>> loadOrderLinesByOrderIds(List<String> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return orderLineRepository.findByOrderIds(orderIds).stream()
                .collect(Collectors.groupingBy(CabinetOrderLine::getOrderId,
                        LinkedHashMap::new, Collectors.toList()));
    }

    static String buildAdminLineSummary(List<CabinetOrderLine> lines) {
        return OrderViewAssembler.buildLineSummary(lines);
    }

    /**
     * 批量取识别结束时刻（识别结果落库 created_at），按会话归组取最早的有效行。
     * 无识别结果行（未识别完/识别超时转争议/存量单无时间戳）不入表 ⇒ 时长 null，
     * 前端显暂无，不假算。
     */
    private Map<String, Instant> loadRecognitionEndBySession(List<ShoppingSession> sessions) {
        if (recognitionResultRepository == null || sessions == null || sessions.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, Instant> closeBySession = new java.util.HashMap<>();
        for (ShoppingSession s : sessions) {
            if (s.getCloseTime() != null && s.getSessionId() != null) {
                closeBySession.putIfAbsent(s.getSessionId(), s.getCloseTime());
            }
        }
        if (closeBySession.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return pickRecognitionEnds(closeBySession,
                recognitionResultRepository.findBySessionIds(closeBySession.keySet()));
    }

    /**
     * 从识别结果行中按会话挑识别结束时刻：取不早于关门时刻的最早一行。
     * <ul>
     *   <li>V222 demo seed 行（{@code demo-rec-*} / {@code demo-v1}）剔除：其 created_at
     *       是迁移执行时刻，不是识别事件，混入会给存量单算出数天假时长
     *       （V344 仅 prod 清理，测试服仍在）。</li>
     *   <li>早于关门的行（事件乱序/时钟异常/存量脏数据）不作结束时刻：若另有正常行
     *       用正常行；只有这类行则不入表显暂无，不钳成 0 假装秒识别。</li>
     *   <li>多行（重投竞态等）取最早有效行 = 首次采纳结果，迟到二次上报不拉长时长。</li>
     * </ul>
     */
    static Map<String, Instant> pickRecognitionEnds(Map<String, Instant> closeBySession,
                                                    List<RecognitionResult> rows) {
        Map<String, Instant> out = new java.util.HashMap<>();
        if (closeBySession == null || rows == null) {
            return out;
        }
        for (RecognitionResult row : rows) {
            if (row.getSessionId() == null || row.getCreatedAt() == null || isDemoRecognition(row)) {
                continue;
            }
            Instant close = closeBySession.get(row.getSessionId());
            if (close == null || row.getCreatedAt().isBefore(close)) {
                continue;
            }
            out.merge(row.getSessionId(), row.getCreatedAt(),
                    (a, b) -> a.isBefore(b) ? a : b);
        }
        return out;
    }

    /** V222 demo seed 识别行识别（与 V344 清理锚点同口径）。 */
    static boolean isDemoRecognition(RecognitionResult row) {
        return (row.getTaskId() != null && row.getTaskId().startsWith("demo-rec-"))
                || "demo-v1".equals(row.getModelVersion());
    }

    /**
     * 识别时长（毫秒）= 识别结果落库时刻 - 关门时刻。起点与识别超时判定同锚
     * （{@code SessionExpireService.resolveRecognizingAnchor} 优先 closeTime），
     * 终点为平台采纳结果落库（{@code recognition_result.created_at}，列默认 NOW()
     * 即结算事务时刻），不含其后扣款/争议等运维动作。任一时刻缺失或结束早于关门
     * （时钟/存量数据异常）返回 null 显暂无；严禁用当前时间或会话 updated_at 兜底，
     * 那会让历史单的「识别时长」随年龄无限放大（实测 1608m33s）。迟到识别（超时转
     * 争议后才落库）如实显示大值，不钳制——那是真等待，靠前端 h/d 格式化呈现。
     *
     * <p>口径局限（将邑模式一）：固件无可用关门上报，closeTime 由 gateway 在识别
     * 上报到达时合成（见 {@code DeviceReportController} 类注），故将邑单的本时长
     * 实为「识别上报到达→结果落库」的平台处理耗时，厂商侧关门→识别的等待含在
     * 购物时长里、无法从现有时间戳拆出；不得把将邑单的秒级值读成厂商识别速度。</p>
     */
    static Long recognitionDurationMs(Instant closeTime, Instant recognitionEnd) {
        if (closeTime == null || recognitionEnd == null || recognitionEnd.isBefore(closeTime)) {
            return null;
        }
        return java.time.Duration.between(closeTime, recognitionEnd).toMillis();
    }

    private AdminSessionDto toSessionDto(ShoppingSession s) {
        return toSessionDto(s, null);
    }

    /**
     * 「仅滞留」与显式状态取交集：滞留只定义在活跃态上。
     * 原先 stuckOnly + state=COMPLETED 时只剩 updatedBefore 条件，
     * 历史已完成单整批被标成「滞留会话」；终态/争议态与滞留无交集 ⇒ 空结果。
     */
    static boolean stuckFilterMatchesNothing(boolean stuckOnly, SessionState state) {
        return stuckOnly && state != null && !STUCK_ACTIVE_STATES.contains(state);
    }

    private static void requireValidSessionRange(Instant from, Instant to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "会话筛选时间范围无效：开始时间晚于结束时间");
        }
    }

    private static String instantText(Instant value) {
        return value == null ? null : value.toString();
    }

    /**
     * 购物时长 = 关门 - 开门。关门早于开门（时钟/存量脏数据）返回 null 显暂无，
     * 与识别时长同口径；原先钳成 0 会把异常单伪装成「秒关门」。
     */
    static Long shoppingDurationMs(Instant openTime, Instant closeTime) {
        if (openTime == null || closeTime == null || closeTime.isBefore(openTime)) {
            return null;
        }
        return java.time.Duration.between(openTime, closeTime).toMillis();
    }

    /**
     * 预授权金额展示值（整数分）：无预授权（NONE/空状态且金额 0）⇒ null 显无；
     * 状态已是 FROZEN/CAPTURED/RELEASED 等却金额 0 ⇒ 如实回 0（真零/异常可见，
     * 不再被 {@code > 0} 过滤成空白）；负值如实回传暴露脏数据，不藏。
     */
    static Integer preauthCentsForDisplay(int preauthCents, String preauthStatus) {
        boolean noPreauth = preauthStatus == null || preauthStatus.isBlank()
                || "NONE".equalsIgnoreCase(preauthStatus.trim());
        if (noPreauth && preauthCents == 0) {
            return null;
        }
        return preauthCents;
    }

    private AdminSessionDto toSessionDto(ShoppingSession s, Instant recognitionEnd) {
        Long shoppingMs = shoppingDurationMs(s.getOpenTime(), s.getCloseTime());
        Long recognitionMs = recognitionDurationMs(s.getCloseTime(), recognitionEnd);
        return new AdminSessionDto(
                s.getSessionId(), s.getUserId(), s.getDeviceId(), s.getState(),
                s.getOpenTime(), s.getCloseTime(), s.getOrderId(),
                s.getFailReason(),
                s.getCreatedAt(), s.getUpdatedAt(),
                DeviceValidationService.sessionKind(s),
                s.getReplenishmentTaskId(),
                s.getEntryChannel(),
                // payChannel 不是入口渠道：原先把 entryChannel 复制一份填进来，
                // 前端 entryChannel || payChannel 永远同值，掩盖「无支付渠道」事实。
                null,
                preauthCentsForDisplay(s.getPreauthCents(), s.getPreauthStatus()),
                s.getPreauthStatus(),
                shoppingMs,
                recognitionMs,
                s.getDeviceName()
        );
    }

    private OrderReadModel toOrderSummary(
            CabinetOrder o, List<CabinetOrderLine> lines, String splitStatus,
            Map<String, String> skuImages, Map<String, String> refundPolicyByDevice) {
        // 退款策略按柜缓存：resolveForDevice 每单查 device_info，整页/导出同柜重复查
        String deviceKey = o.getDeviceId() == null ? "" : o.getDeviceId();
        String refundPolicy = refundPolicyByDevice.computeIfAbsent(
                deviceKey, this::resolveRefundPolicyName);
        return orderViewAssembler.assembleSummary(
                o,
                lines,
                splitStatus,
                resolvePaidAt(o),
                refundPolicy,
                resolvePayTradeNo(o),
                skuImages);
    }

    private Map<String, String> preloadSkuImages(
            Map<String, List<CabinetOrderLine>> linesByOrder) {
        return orderViewAssembler.preloadSkuImages(
                linesByOrder.values().stream().flatMap(List::stream).toList());
    }

    private static void requireValidOrderRange(Instant from, Instant to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "订单筛选时间范围无效：开始时间晚于结束时间");
        }
    }

    private Map<String, String> loadSplitStatusByOrderIds(List<String> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return splitRepository.findByOrderIdIn(orderIds).stream()
                .filter(s -> s.getOrderId() != null && s.getStatus() != null && !s.getStatus().isBlank())
                .collect(Collectors.toMap(OrderRevenueSplit::getOrderId, OrderRevenueSplit::getStatus, (a, b) -> a, java.util.HashMap::new));
    }

    /** 优先订单上的渠道流水号；空则回退支付操作上的网关单号。 */
    private String resolvePayTradeNo(CabinetOrder o) {
        if (o.getPayTradeNo() != null && !o.getPayTradeNo().isBlank()) {
            return o.getPayTradeNo();
        }
        String opId = o.getPaymentOperationId();
        if (opId == null || opId.isBlank()) {
            return null;
        }
        try {
            return paymentService.findGatewayTradeNo(opId).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 已产生扣款的订单返回支付操作时刻；无支付操作/查不到返回 null（未知）。
     * 此前回退订单创建时间冒充到账时刻，对账会把下单时刻读成扣款时刻。
     * 待支付/关单/失败返回 null；DISPUTED 未扣款单无支付操作同样 null。
     */
    private Instant resolvePaidAt(CabinetOrder o) {
        String status = o.getStatus();
        if (status == null
                || STATUS_PENDING.equals(status)
                || "CANCELLED".equals(status)
                || CabinetConstants.ORDER_STATUS_FAILED.equals(status)) {
            return null;
        }
        String opId = o.getPaymentOperationId();
        if (opId != null && !opId.isBlank()) {
            try {
                Instant at = paymentService.findOperationCreatedAt(opId).orElse(null);
                if (at != null) {
                    return at;
                }
            } catch (Exception e) {
                log.error("resolve paidAt failed orderId={} opId={}", o.getOrderId(), opId, e);
            }
        }
        return null;
    }

    private String resolveRefundPolicyName(String deviceId) {
        try {
            return refundPolicyService.resolveForDevice(deviceId).name();
        } catch (Exception ignored) {
            return null;
        }
    }

}

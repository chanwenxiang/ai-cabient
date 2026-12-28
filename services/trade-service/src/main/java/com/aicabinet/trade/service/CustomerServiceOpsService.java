package com.aicabinet.trade.service;

import com.aicabinet.common.dto.FileAttachmentDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DisputeMessage;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.UserFeedback;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DisputeMessageMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserFeedbackMapper;
import com.aicabinet.trade.mapper.UserFeedbackMessageMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.CustomerServicePolicy;
import com.aicabinet.trade.support.DisputeTicketTransitions;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 第六轮【售后客服-后端】运营面服务：证据聚合、运营回复消费者、
 * 重复投诉聚合、满意度评分与报表。动钱额度见 {@link CsMoneyGuardService}。
 * 金额整数分。
 */
@Service
public class CustomerServiceOpsService {

    private static final Logger log = LoggerFactory.getLogger(CustomerServiceOpsService.class);

    public static final String PERM_EVIDENCE = "ops:dispute:evidence";
    public static final String PERM_REPLY = "ops:dispute:reply";
    public static final String PERM_SATISFACTION = "ops:dispute:satisfaction";

    private final DisputeTicketMapper disputeRepository;
    private final DisputeMessageMapper disputeMessageRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final PaymentOperationMapper paymentOperationRepository;
    private final UserFeedbackMapper feedbackRepository;
    private final UserFeedbackMessageMapper feedbackMessageRepository;
    private final FileAttachmentService fileAttachmentService;
    private final MinioVideoService minioVideoService;
    private final JiangyiOrderVideoService jiangyiOrderVideoService;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final NotificationService notificationService;
    private final OpsExceptionService opsExceptionService;
    private final SystemConfigService systemConfigService;
    private final AdminAuditService auditService;
    private final JdbcTemplate jdbcTemplate;

    public CustomerServiceOpsService(DisputeTicketMapper disputeRepository,
                                     DisputeMessageMapper disputeMessageRepository,
                                     ShoppingSessionMapper sessionRepository,
                                     CabinetOrderMapper orderRepository,
                                     CabinetOrderLineMapper orderLineRepository,
                                     PaymentOperationMapper paymentOperationRepository,
                                     UserFeedbackMapper feedbackRepository,
                                     UserFeedbackMessageMapper feedbackMessageRepository,
                                     FileAttachmentService fileAttachmentService,
                                     MinioVideoService minioVideoService,
                                     JiangyiOrderVideoService jiangyiOrderVideoService,
                                     PermissionService permissionService,
                                     MerchantScopeService merchantScopeService,
                                     NotificationService notificationService,
                                     OpsExceptionService opsExceptionService,
                                     SystemConfigService systemConfigService,
                                     AdminAuditService auditService,
                                     JdbcTemplate jdbcTemplate) {
        this.disputeRepository = disputeRepository;
        this.disputeMessageRepository = disputeMessageRepository;
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.paymentOperationRepository = paymentOperationRepository;
        this.feedbackRepository = feedbackRepository;
        this.feedbackMessageRepository = feedbackMessageRepository;
        this.fileAttachmentService = fileAttachmentService;
        this.minioVideoService = minioVideoService;
        this.jiangyiOrderVideoService = jiangyiOrderVideoService;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.notificationService = notificationService;
        this.opsExceptionService = opsExceptionService;
        this.systemConfigService = systemConfigService;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
    }

    // ── 证据聚合 ─────────────────────────────────────────────────────

    public record EvidenceView(
            String ticketId, String sessionId, String deviceId, String orderId,
            String status, String priority, Instant slaDueAt,
            List<FileAttachmentDto> evidenceImages,
            List<String> videoPreviewUrls,
            String recognitionItemsJson, String detectedClassesJson,
            String category, String reviewCode,
            List<Map<String, Object>> timeline,
            List<Map<String, Object>> paymentOperations,
            Integer orderTotalAmountCents, Integer orderRefundedCents, String orderStatus) {
    }

    @Transactional
    public EvidenceView evidence(Long operatorId, String ticketId) {
        permissionService.requirePermission(operatorId, PERM_EVIDENCE);
        DisputeTicket ticket = requireTicket(ticketId);
        ShoppingSession session = requireSession(ticket);
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        CabinetOrder order = orderRepository.findBySessionId(ticket.getSessionId()).orElse(null);

        // 证据图：预签名可预览 URL（本地存储回退既有下载端点），与商户端同口径。
        List<FileAttachmentDto> images = fileAttachmentService.listDisputeEvidenceRows(ticketId)
                .stream().map(fileAttachmentService::toMerchantEvidenceDto).toList();

        List<String> videos = new ArrayList<>();
        minioVideoService.presignPlaybackUrl(session.getVideoUri()).ifPresent(videos::add);
        if (videos.isEmpty()) {
            try {
                for (JiangyiOrderVideoService.PlayUrlView view
                        : jiangyiOrderVideoService.playByOrderNo(session.getSessionId())) {
                    for (JiangyiOrderVideoService.PlayUrlItem item : view.items()) {
                        if (item.playable() && item.url() != null && !item.url().isBlank()) {
                            videos.add(item.url());
                        }
                    }
                }
            } catch (RuntimeException e) {
                log.warn("evidence jiangyi video fallback failed session={} err={}",
                        session.getSessionId(), e.toString());
            }
        }

        List<Map<String, Object>> timeline = new ArrayList<>();
        addTimeline(timeline, "SESSION_CREATED", session.getCreatedAt());
        addTimeline(timeline, "DOOR_OPENED", session.getOpenTime());
        addTimeline(timeline, "DOOR_CLOSED", session.getCloseTime());
        if (order != null) {
            addTimeline(timeline, "ORDER_CREATED", order.getCreatedAt());
        }
        addTimeline(timeline, "DISPUTE_CREATED", ticket.getCreatedAt());
        addTimeline(timeline, "DISPUTE_RESOLVED", ticket.getResolvedAt());
        addTimeline(timeline, "DISPUTE_CLOSED", ticket.getClosedAt());
        addTimeline(timeline, "DISPUTE_REOPENED", ticket.getReopenedAt());
        timeline.sort((a, b) -> String.valueOf(a.get("at")).compareTo(String.valueOf(b.get("at"))));

        List<Map<String, Object>> payments = new ArrayList<>();
        if (order != null) {
            List<PaymentOperation> ops = paymentOperationRepository.selectList(
                    Wrappers.<PaymentOperation>lambdaQuery()
                            .eq(PaymentOperation::getOrderId, order.getOrderId())
                            .orderByAsc(PaymentOperation::getCreatedAt)
                            .last("LIMIT 100"));
            for (PaymentOperation op : ops) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("operationId", op.getOperationId());
                row.put("operationType", op.getOperationType());
                row.put("amountCents", op.getAmountCents());
                row.put("channel", op.getChannel());
                row.put("status", op.getStatus());
                row.put("reason", op.getReason());
                row.put("createdAt", op.getCreatedAt());
                payments.add(row);
            }
        }

        auditService.appendLog(operatorId, "DISPUTE_EVIDENCE_VIEW", "DISPUTE", ticketId,
                "session=" + ticket.getSessionId());
        return new EvidenceView(ticketId, ticket.getSessionId(), session.getDeviceId(),
                order == null ? null : order.getOrderId(),
                ticket.getStatus(), CustomerServicePolicy.normalizePriority(ticket.getPriority()),
                ticket.getSlaDueAt(), images, videos,
                ticket.getItems(), ticket.getDetectedClasses(),
                ticket.getCategory(), ticket.getReviewCode(),
                timeline, payments,
                order == null ? null : order.getTotalAmountCents(),
                order == null ? null : order.getRefundedCents(),
                order == null ? null : order.getStatus());
    }

    private static void addTimeline(List<Map<String, Object>> timeline, String event, Instant at) {
        if (at == null) {
            return;
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("event", event);
        row.put("at", at);
        timeline.add(row);
    }

    // ── 运营回复消费者 ───────────────────────────────────────────────

    public record ReplyView(Long messageId, String ticketId, String authorType, String body,
                            Instant createdAt) {
    }

    @Transactional
    public ReplyView replyToConsumer(Long operatorId, String ticketId, String body) {
        permissionService.requirePermission(operatorId, PERM_REPLY);
        String text = body == null ? "" : body.trim();
        if (text.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "回复内容不能为空");
        }
        if (text.length() > 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "回复内容不能超过 1024 字");
        }
        DisputeTicket ticket = requireTicket(ticketId);
        // 与商户回复/状态机注释同口径：仅 OPEN 可回复。此前已结案/已关闭也能发并通知消费者，
        // 消费者收到回复却无处申诉，且与结案通知时序冲突。
        if (!DisputeTicketTransitions.canActWhileOpen(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待处理工单可回复消费者");
        }
        ShoppingSession session = requireSession(ticket);
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        DisputeMessage message = new DisputeMessage();
        message.setTicketId(ticketId);
        message.setAuthorType("PLATFORM");
        message.setAuthorId(operatorId);
        message.setBody(text);
        disputeMessageRepository.save(message);
        auditService.appendLog(operatorId, "DISPUTE_PLATFORM_REPLY", "DISPUTE", ticketId, text);
        notifyConsumer(session.getUserId(), "dispute_reply", "客服回复",
                text, "DISPUTE", ticketId, "dispute-reply:" + message.getMessageId());
        return new ReplyView(message.getMessageId(), ticketId, "PLATFORM", text,
                message.getCreatedAt());
    }

    private void notifyConsumer(Long userId, String templateCode, String title, String body,
                                String bizType, String bizId, String clientMsgId) {
        if (notificationService == null || userId == null) {
            return;
        }
        try {
            notificationService.notifyConsumerDirectInApp(userId, templateCode, title, body,
                    bizType, bizId, clientMsgId);
        } catch (RuntimeException e) {
            log.warn("cs notify consumer failed userId={} biz={}:{} err={}",
                    userId, bizType, bizId, e.getMessage());
        }
    }

    // ── 重复投诉聚合 ─────────────────────────────────────────────────

    public record RelatedView(
            String ticketId, Long userId, String deviceId, List<String> skuIds,
            long sameUserDisputeCount30d, long sameDeviceDisputeCount30d,
            long sameSkuDisputeCount30d, long sameUserFeedbackCount30d,
            long sameDeviceFeedbackCount30d, long sameDeviceRepairCount30d,
            long sameDeviceDisputeCount7d, boolean badCabinetSuspect,
            List<Map<String, Object>> disputesByUser,
            List<Map<String, Object>> disputesByDevice,
            List<Map<String, Object>> disputesBySku,
            List<Map<String, Object>> feedbacks,
            List<Map<String, Object>> repairs) {
    }

    @Transactional(readOnly = true)
    public RelatedView related(Long operatorId, String ticketId) {
        permissionService.requirePermission(operatorId, "ops:dispute");
        DisputeTicket ticket = requireTicket(ticketId);
        ShoppingSession session = requireSession(ticket);
        merchantScopeService.requireDeviceAccess(operatorId, session.getDeviceId());
        CabinetOrder order = orderRepository.findBySessionId(ticket.getSessionId()).orElse(null);
        List<String> skuIds = order == null ? List.of()
                : orderLineRepository.selectList(Wrappers
                        .<com.aicabinet.trade.domain.CabinetOrderLine>lambdaQuery()
                        .eq(com.aicabinet.trade.domain.CabinetOrderLine::getOrderId, order.getOrderId())
                        .select(com.aicabinet.trade.domain.CabinetOrderLine::getSkuId))
                        .stream()
                        .map(com.aicabinet.trade.domain.CabinetOrderLine::getSkuId)
                        .filter(s -> s != null && !s.isBlank()).distinct().toList();

        Instant since30 = Instant.now().minus(30, ChronoUnit.DAYS);
        Instant since7 = Instant.now().minus(7, ChronoUnit.DAYS);
        String disputeCols = "SELECT t.ticket_id, t.status, t.category, t.priority, t.created_at,"
                + " s.user_id, s.device_id FROM dispute_ticket t"
                + " JOIN shopping_session s ON s.session_id = t.session_id";
        List<Map<String, Object>> byUser = session.getUserId() == null ? List.of()
                : jdbcTemplate.queryForList(disputeCols
                        + " WHERE s.user_id = ? AND t.created_at >= ?"
                        + " ORDER BY t.created_at DESC LIMIT 20",
                        session.getUserId(), java.sql.Timestamp.from(since30));
        List<Map<String, Object>> byDevice = jdbcTemplate.queryForList(disputeCols
                        + " WHERE s.device_id = ? AND t.created_at >= ?"
                        + " ORDER BY t.created_at DESC LIMIT 20",
                        session.getDeviceId(), java.sql.Timestamp.from(since30));
        List<Map<String, Object>> bySku = skuIds.isEmpty() ? List.of()
                : jdbcTemplate.queryForList(
                        "SELECT DISTINCT t.ticket_id, t.status, t.category, t.priority,"
                                + " t.created_at, s.user_id, s.device_id, l.sku_id"
                                + " FROM dispute_ticket t"
                                + " JOIN shopping_session s ON s.session_id = t.session_id"
                                + " JOIN cabinet_order o ON o.session_id = t.session_id"
                                + " JOIN cabinet_order_line l ON l.order_id = o.order_id"
                                + " WHERE l.sku_id IN (" + placeholders(skuIds.size()) + ")"
                                + " AND t.created_at >= ? ORDER BY t.created_at DESC LIMIT 20",
                        appendArg(skuIds, java.sql.Timestamp.from(since30)));
        List<Map<String, Object>> feedbacks = jdbcTemplate.queryForList(
                "SELECT feedback_id, user_id, device_id, feedback_type, status, created_at"
                        + " FROM user_feedback WHERE (user_id = ? OR device_id = ?)"
                        + " AND created_at >= ? ORDER BY created_at DESC LIMIT 20",
                session.getUserId(), session.getDeviceId(), java.sql.Timestamp.from(since30));
        List<Map<String, Object>> repairs = jdbcTemplate.queryForList(
                "SELECT ticket_id, device_id, title, fault_type, status, created_at"
                        + " FROM repair_ticket WHERE device_id = ? AND created_at >= ?"
                        + " AND COALESCE(is_deleted, FALSE) = FALSE"
                        + " ORDER BY created_at DESC LIMIT 20",
                session.getDeviceId(), java.sql.Timestamp.from(since30));

        long userDisputes = session.getUserId() == null ? 0
                : count(disputeCols.replaceFirst("SELECT .*? FROM", "SELECT COUNT(*) FROM")
                        + " WHERE s.user_id = ? AND t.created_at >= ?",
                        session.getUserId(), since30);
        long deviceDisputes = count(disputeCols.replaceFirst("SELECT .*? FROM", "SELECT COUNT(*) FROM")
                + " WHERE s.device_id = ? AND t.created_at >= ?",
                session.getDeviceId(), since30);
        long deviceDisputes7 = count(disputeCols.replaceFirst("SELECT .*? FROM", "SELECT COUNT(*) FROM")
                + " WHERE s.device_id = ? AND t.created_at >= ?",
                session.getDeviceId(), since7);
        long skuDisputes = skuIds.isEmpty() ? 0 : count(
                "SELECT COUNT(DISTINCT t.ticket_id) FROM dispute_ticket t"
                        + " JOIN cabinet_order o ON o.session_id = t.session_id"
                        + " JOIN cabinet_order_line l ON l.order_id = o.order_id"
                        + " WHERE l.sku_id IN (" + placeholders(skuIds.size()) + ")"
                        + " AND t.created_at >= ?",
                appendArg(skuIds, java.sql.Timestamp.from(since30)));
        long userFeedback = session.getUserId() == null ? 0
                : count("SELECT COUNT(*) FROM user_feedback"
                        + " WHERE user_id = ? AND created_at >= ?", session.getUserId(), since30);
        long deviceFeedback = count("SELECT COUNT(*) FROM user_feedback"
                + " WHERE device_id = ? AND created_at >= ?", session.getDeviceId(), since30);
        long deviceRepairs = count("SELECT COUNT(*) FROM repair_ticket"
                + " WHERE device_id = ? AND created_at >= ?"
                + " AND COALESCE(is_deleted, FALSE) = FALSE", session.getDeviceId(), since30);

        int threshold = Math.max(1, systemConfigService.getInt(
                SystemConfigService.CS_BAD_CABINET_DISPUTE_THRESHOLD_7D, 5));
        boolean badCabinet = deviceDisputes7 >= threshold;
        return new RelatedView(ticketId, session.getUserId(), session.getDeviceId(), skuIds,
                userDisputes, deviceDisputes, skuDisputes, userFeedback, deviceFeedback,
                deviceRepairs, deviceDisputes7, badCabinet,
                byUser, byDevice, bySku, feedbacks, repairs);
    }

    /** 坏柜嫌疑建异常卡（复用既有异常卡机制，去重键按柜）。 */
    @Transactional
    public Map<String, Object> createBadCabinetExceptionCard(Long operatorId, String ticketId) {
        permissionService.requirePermission(operatorId, "ops:dispute:resolve");
        RelatedView view = related(operatorId, ticketId);
        if (!view.badCabinetSuspect()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该柜近 7 天争议 " + view.sameDeviceDisputeCount7d() + " 单，未达坏柜嫌疑阈值");
        }
        DisputeTicket ticket = requireTicket(ticketId);
        ShoppingSession session = requireSession(ticket);
        opsExceptionService.report("BAD_CABINET_SUSPECT", "HIGH",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(
                        view.deviceId(), ticket.getSessionId(), session.getOrderId(),
                        session.getUserId()),
                view.deviceId(),
                "坏柜嫌疑：7 天内争议 " + view.sameDeviceDisputeCount7d() + " 单",
                "ticketId=" + ticketId + "; deviceId=" + view.deviceId()
                        + "; disputes7d=" + view.sameDeviceDisputeCount7d()
                        + "; disputes30d=" + view.sameDeviceDisputeCount30d()
                        + "; repairs30d=" + view.sameDeviceRepairCount30d());
        auditService.appendLog(operatorId, "BAD_CABINET_EXCEPTION_CARD", "DISPUTE", ticketId,
                "deviceId=" + view.deviceId() + "; disputes7d=" + view.sameDeviceDisputeCount7d());
        return Map.of("created", true, "deviceId", view.deviceId(),
                "disputes7d", view.sameDeviceDisputeCount7d(), "badCabinetSuspect", true);
    }

    private long count(String sql, Object... args) {
        Object[] converted = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            converted[i] = args[i] instanceof Instant instant
                    ? java.sql.Timestamp.from(instant) : args[i];
        }
        Long value = jdbcTemplate.queryForObject(sql, Long.class, converted);
        return value == null ? 0 : value;
    }

    private static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    private static Object[] appendArg(List<String> values, Object last) {
        Object[] args = new Object[values.size() + 1];
        for (int i = 0; i < values.size(); i++) {
            args[i] = values.get(i);
        }
        args[values.size()] = last;
        return args;
    }

    // ── 满意度评分 ───────────────────────────────────────────────────

    public record RatingView(String bizType, String bizId, Integer rating, String comment,
                             Instant ratedAt) {
    }

    /** 消费者对争议结案评分：结案后一次，幂等（已评返回首次结果，不覆盖）。 */
    @Transactional
    public RatingView rateDispute(Long userId, String ticketId, Integer rating, String comment) {
        if (!CustomerServicePolicy.isValidRating(rating)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评分须为 1-5 整数");
        }
        DisputeTicket ticket = requireTicket(ticketId);
        ShoppingSession session = requireSession(ticket);
        if (userId == null || !userId.equals(session.getUserId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "争议工单不存在");
        }
        if (!DisputeTicketTransitions.RESOLVED.equals(ticket.getStatus())
                && !DisputeTicketTransitions.CLOSED.equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工单结案后才可评分");
        }
        if (ticket.getSatisfactionRating() != null) {
            return new RatingView("DISPUTE", ticketId, ticket.getSatisfactionRating(),
                    ticket.getSatisfactionComment(), ticket.getSatisfactionRatedAt());
        }
        Instant now = Instant.now();
        int updated = disputeRepository.update(null, Wrappers.<DisputeTicket>lambdaUpdate()
                .eq(DisputeTicket::getTicketId, ticketId)
                .isNull(DisputeTicket::getSatisfactionRating)
                .set(DisputeTicket::getSatisfactionRating, rating)
                .set(DisputeTicket::getSatisfactionComment, trimComment(comment))
                .set(DisputeTicket::getSatisfactionRatedAt, now));
        if (updated == 0) {
            DisputeTicket reread = requireTicket(ticketId);
            return new RatingView("DISPUTE", ticketId, reread.getSatisfactionRating(),
                    reread.getSatisfactionComment(), reread.getSatisfactionRatedAt());
        }
        return new RatingView("DISPUTE", ticketId, rating, trimComment(comment), now);
    }

    /** 消费者对反馈处理评分：处理后一次，幂等（与提交时 rating 分开存）。 */
    @Transactional
    public RatingView rateFeedback(Long userId, Long feedbackId, Integer rating, String comment) {
        if (!CustomerServicePolicy.isValidRating(rating)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评分须为 1-5 整数");
        }
        UserFeedback feedback = feedbackRepository.findById(feedbackId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "反馈不存在"));
        if (userId == null || !userId.equals(feedback.getUserId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "反馈不存在");
        }
        if (!"HANDLED".equals(feedback.getStatus()) && !"CLOSED".equals(feedback.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "反馈处理后才可评分");
        }
        if (feedback.getSatisfactionRating() != null) {
            return new RatingView("FEEDBACK", String.valueOf(feedbackId),
                    feedback.getSatisfactionRating(), feedback.getSatisfactionComment(),
                    feedback.getSatisfactionRatedAt());
        }
        Instant now = Instant.now();
        int updated = feedbackRepository.update(null, Wrappers.<UserFeedback>lambdaUpdate()
                .eq(UserFeedback::getFeedbackId, feedbackId)
                .isNull(UserFeedback::getSatisfactionRating)
                .set(UserFeedback::getSatisfactionRating, rating)
                .set(UserFeedback::getSatisfactionComment, trimComment(comment))
                .set(UserFeedback::getSatisfactionRatedAt, now));
        if (updated == 0) {
            UserFeedback reread = feedbackRepository.findById(feedbackId).orElseThrow();
            return new RatingView("FEEDBACK", String.valueOf(feedbackId),
                    reread.getSatisfactionRating(), reread.getSatisfactionComment(),
                    reread.getSatisfactionRatedAt());
        }
        return new RatingView("FEEDBACK", String.valueOf(feedbackId), rating,
                trimComment(comment), now);
    }

    private static String trimComment(String comment) {
        if (comment == null || comment.isBlank()) {
            return null;
        }
        String trimmed = comment.trim();
        return trimmed.length() > 512 ? trimmed.substring(0, 512) : trimmed;
    }

    // ── 满意度报表 / 反馈消息 ────────────────────────────────────────

    public record SatisfactionReport(int days, List<Map<String, Object>> disputeByHandler,
                                     List<Map<String, Object>> feedbackByHandler) {
    }

    @Transactional(readOnly = true)
    public SatisfactionReport satisfactionReport(Long operatorId, int days) {
        permissionService.requirePermission(operatorId, PERM_SATISFACTION);
        int window = Math.max(1, Math.min(days, 365));
        java.sql.Timestamp since = java.sql.Timestamp.from(
                Instant.now().minus(window, ChronoUnit.DAYS));
        List<Map<String, Object>> dispute = jdbcTemplate.queryForList(
                "SELECT handler_id, assignee, COUNT(*) AS rating_count,"
                        + " ROUND(AVG(satisfaction_rating)::numeric, 2) AS avg_rating"
                        + " FROM dispute_ticket WHERE satisfaction_rating IS NOT NULL"
                        + " AND satisfaction_rated_at >= ?"
                        + " GROUP BY handler_id, assignee ORDER BY avg_rating DESC, rating_count DESC",
                since);
        List<Map<String, Object>> feedback = jdbcTemplate.queryForList(
                "SELECT handler_id, COUNT(*) AS rating_count,"
                        + " ROUND(AVG(satisfaction_rating)::numeric, 2) AS avg_rating"
                        + " FROM user_feedback WHERE satisfaction_rating IS NOT NULL"
                        + " AND satisfaction_rated_at >= ?"
                        + " GROUP BY handler_id ORDER BY avg_rating DESC, rating_count DESC",
                since);
        return new SatisfactionReport(window, dispute, feedback);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> feedbackMessages(Long operatorId, Long feedbackId) {
        permissionService.requireAnyPermission(operatorId, "ops:feedback", "ops:feedback:reply");
        return feedbackMessageRepository.findByFeedbackIdOrderByCreatedAtAsc(feedbackId).stream()
                .map(m -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("messageId", m.getMessageId());
                    row.put("feedbackId", m.getFeedbackId());
                    row.put("authorType", m.getAuthorType());
                    row.put("authorId", m.getAuthorId());
                    row.put("body", m.getBody());
                    row.put("createdAt", m.getCreatedAt());
                    return row;
                }).toList();
    }

    private DisputeTicket requireTicket(String ticketId) {
        return disputeRepository.findById(ticketId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "争议工单不存在"));
    }

    private ShoppingSession requireSession(DisputeTicket ticket) {
        return sessionRepository.findById(ticket.getSessionId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "购物会话不存在"));
    }
}

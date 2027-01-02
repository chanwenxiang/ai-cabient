package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AdminManualNotificationRequest;
import com.aicabinet.common.dto.AdminUpdateNotificationRequest;
import com.aicabinet.common.dto.NotificationDto;
import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.NotificationLog;
import com.aicabinet.trade.domain.NotificationTemplate;
import com.aicabinet.trade.mapper.NotificationLogMapper;
import com.aicabinet.trade.mapper.NotificationTemplateMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 消息触达：模板渲染 + 落库（IN_APP 消息中心）。
 * 预留微信订阅消息 / 短信渠道扩展点：默认先保证站内信与审计留痕。
 */
@Service
public class NotificationService {
    private static final String CONSUMER = "CONSUMER";
    private static final String MERCHANT = "MERCHANT";
    private static final String IN_APP = "IN_APP";

    // V607 营销频控口径：营销类 = 模板 category RECALL（活动与召回）/ MARKETING；
    // 每用户每自然日（Asia/Shanghai）至多 2 条，22:00–08:00 不发（站内信与外部渠道一并抑制，
    // 不做延迟补发——营销时效性弱，夜间补发更扰民）。事务/催缴类（ORDER/RECHARGE/
    // COUPON/DISPUTE/POINTS/MERCHANT 及催缴模板）不受此闸影响。
    static final int MARKETING_DAILY_LIMIT = 2;
    private static final java.time.ZoneId MARKETING_ZONE = java.time.ZoneId.of("Asia/Shanghai");

    /** 测试可注入时钟；生产恒为系统时钟。 */
    private java.time.Clock clock = java.time.Clock.systemUTC();

    void setClockForTest(java.time.Clock clock) {
        this.clock = clock;
    }

    static boolean isMarketingCategory(String category) {
        return category != null
                && ("RECALL".equalsIgnoreCase(category.trim())
                        || "MARKETING".equalsIgnoreCase(category.trim()));
    }

    /** 免打扰时段 [22:00, 08:00) Asia/Shanghai。 */
    static boolean isMarketingQuietHours(java.time.Instant at) {
        int hour = at.atZone(MARKETING_ZONE).getHour();
        return hour >= 22 || hour < 8;
    }
    private static final String LITERAL = "消息不存在";


    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationTemplateMapper templateRepository;
    private final NotificationLogMapper logRepository;
    private final ConsumerNotifyPrefService notifyPrefService;
    private final NotificationDispatchOutboxService outboxService;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;
    private final OpsExceptionService opsExceptionService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final NotificationService self;

    /** 批次2 收件人姓名回填（可选注入，不改构造器签名打挂测试桩）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    public NotificationService(NotificationTemplateMapper templateRepository,
                               NotificationLogMapper logRepository,
                               ConsumerNotifyPrefService notifyPrefService,
                               NotificationDispatchOutboxService outboxService,
                               DistributedLockService distributedLockService,
                               AdminAuditService auditService,
                               OpsExceptionService opsExceptionService,
                               @Lazy NotificationService self) {
        this.templateRepository = templateRepository;
        this.logRepository = logRepository;
        this.notifyPrefService = notifyPrefService;
        this.outboxService = outboxService;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
        this.opsExceptionService = opsExceptionService;
        this.self = self;
    }

    /** 站内信短事务落库；Kafka/外部渠道在事务外。 */
    public void notifyConsumer(Long userId, String templateCode, Map<String, String> params,
                               String bizType, String bizId) {
        self.send(CONSUMER, userId, null, templateCode, params, bizType, bizId);
    }

    public void notifyMerchant(String merchantId, String templateCode, Map<String, String> params,
                               String bizType, String bizId) {
        self.send(MERCHANT, null, merchantId, templateCode, params, bizType, bizId);
    }

    /**
     * 查询某条消费者通知的**短信**是否已真实投递成功（以 notification_log 的 channel=SMS、
     * status=SENT 行为准；该行只在外部渠道真正发送成功后落库）。
     *
     * <p>供催缴等「必须真发短信才打标」的场景判定：总闸关闭 / 无手机号 / 模板未配 SMS 通道 /
     * 用户偏好关闭都不会产生 SMS SENT 行；渠道失败只落 FAILED 行 ⇒ 均返回 false。
     * 幂等键与 {@code sendInternalBody} 同源（bizId 非空时只由 audience/userId/template/bizType/bizId 决定）。
     */
    @Transactional(readOnly = true)
    public boolean isSmsDelivered(Long userId, String templateCode, String bizType, String bizId) {
        if (userId == null || templateCode == null || templateCode.isBlank()
                || bizId == null || bizId.isBlank()) {
            return false;
        }
        String key = NotificationDispatchOutboxService.idempotencyKey(new NotificationDispatchMessage(
                templateCode, userId, null, null, bizType, bizId, null, null, CONSUMER, null));
        Long count = logRepository.selectCount(Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getClientMsgId, key)
                .eq(NotificationLog::getChannel, "SMS")
                .eq(NotificationLog::getStatus, "SENT"));
        return count != null && count > 0;
    }

    /** 运营后台站内信：不依赖消费者偏好开关，直接落库。 */
    @Transactional
    public void notifyOpsInApp(Long userId, String title, String body, String bizType, String bizId) {
        if (userId == null || userId < com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START) {
            return;
        }
        // 消息重复修复（lane D）：此前 clientMsgId=null 走普通 save，调度重试/多实例同轮
        // 每次调用都新增一行 OPS 未读。改走 insertIgnore 唯一键（V521 部分索引）：键 =
        // 不可变字段（userId/bizType/bizId/title/body）哈希 + 10 分钟时间桶——同桶内重放
        // 只留一条，跨桶的同文案新事件（如次日同柜再离线）仍能再报，不永久吞消息。
        // 长度："inapp:ops:" + 32 位哈希 + ":" + 桶号 ≤ 64（client_msg_id 列宽）。
        long bucket = clock.instant().getEpochSecond() / 600;
        String clientMsgId = inAppOpsClientMsgId(userId, bizType, bizId, title, body, bucket);
        saveLog(new NotificationLogDraft("OPS_INBOX", IN_APP,
                new NotificationLogDraft.NotificationTarget("OPS", userId, null),
                new NotificationLogDraft.NotificationContent(title, body, bizType, bizId),
                clientMsgId, null));
    }

    /**
     * V612 消费者站内信直发（不依赖模板行存在）：食品安全召回等必须送达的通知用。
     * category=SAFETY，不走 V607 营销闸（RECALL 类别会被日上限/夜间抑制吞掉）。
     * clientMsgId 为幂等键（insertIgnore 唯一键去重），重复调用不重复落库。
     */
    @Transactional
    public void notifyConsumerDirectInApp(Long userId, String templateCode, String title,
                                          String body, String bizType, String bizId,
                                          String clientMsgId) {
        if (userId == null || title == null || title.isBlank() || body == null || body.isBlank()) {
            return;
        }
        saveLog(new NotificationLogDraft(
                templateCode == null || templateCode.isBlank() ? "direct_in_app" : templateCode,
                IN_APP,
                new NotificationLogDraft.NotificationTarget(CONSUMER, userId, null),
                new NotificationLogDraft.NotificationContent(title, body, bizType, bizId),
                clientMsgId == null || clientMsgId.isBlank() ? null : "inapp:" + clientMsgId,
                "SAFETY"));
    }

    /**
     * 商户站内信直发（不依赖模板行存在）：资质审核结果等必须送达的商户实体事项用。
     * 口径拍板（2026-12-30，测试环境可决定）：商户实体事项全团队可见（audience=MERCHANT
     * 一条），已读按人（V657 merchant_notification_read）；个人事项（如反馈回复）仍只发本人。
     * clientMsgId 为幂等键（insertIgnore 唯一键去重），重复调用不重复落库。
     */
    @Transactional
    public void notifyMerchantDirectInApp(String merchantId, String templateCode, String title,
                                          String body, String bizType, String bizId,
                                          String clientMsgId) {
        if (merchantId == null || merchantId.isBlank()
                || title == null || title.isBlank() || body == null || body.isBlank()) {
            return;
        }
        saveLog(new NotificationLogDraft(
                templateCode == null || templateCode.isBlank() ? "direct_in_app" : templateCode,
                IN_APP,
                new NotificationLogDraft.NotificationTarget(MERCHANT, null, merchantId.trim()),
                new NotificationLogDraft.NotificationContent(title, body, bizType, bizId),
                clientMsgId == null || clientMsgId.isBlank() ? null : "inapp:" + clientMsgId,
                "MERCHANT"));
    }

    @Transactional(readOnly = true)
    public List<NotificationDto> opsNotifications(Long userId, int limit) {
        return logRepository.findOpsRecent(userId, limit).stream().map(this::toDto).toList();
    }

    /** 未读运营站内信列表（倒序），供收件箱与待办去重计数。 */
    @Transactional(readOnly = true)
    public List<NotificationDto> opsUnread(Long userId, int limit) {
        return logRepository.findOpsUnread(userId, limit).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public long opsUnreadCount(Long userId) {
        return logRepository.countUnreadOps(userId);
    }

    @Transactional
    public void markOpsRead(Long userId, Long id) {
        runWithNotificationLogLock(id, () -> {
            NotificationLog logEntry = logRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            if (logEntry.getUserId() == null || !logEntry.getUserId().equals(userId)
                    || !"OPS".equals(logEntry.getAudience())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该消息");
            }
            if (logEntry.getReadAt() == null) {
                logEntry.setReadAt(Instant.now());
                logRepository.save(logEntry);
            }
            return null;
        });
    }

    /**
     * 批量标已读（批次B 收件箱 N+1 闭合）：只标本人 OPS 消息；不存在/非本人/已读跳过不报错
     * （面板批量场景 best-effort）。返回本次实际新标已读条数，供前端按数扣减角标。
     * 与单条版同走 per-id 锁 + 单事务（面板上限 15 条，事务时长可控）。
     */
    @Transactional
    public int markOpsReadBatch(Long userId, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        int marked = 0;
        for (Long id : new LinkedHashSet<>(ids)) {
            if (id == null) {
                continue;
            }
            Boolean newlyRead = runWithNotificationLogLock(id, () -> {
                var found = logRepository.findByIdForUpdate(id);
                if (found.isEmpty()) {
                    return false;
                }
                NotificationLog logEntry = found.get();
                if (logEntry.getUserId() == null || !logEntry.getUserId().equals(userId)
                        || !"OPS".equals(logEntry.getAudience()) || logEntry.getReadAt() != null) {
                    return false;
                }
                logEntry.setReadAt(Instant.now());
                logRepository.save(logEntry);
                return true;
            });
            if (Boolean.TRUE.equals(newlyRead)) {
                marked++;
            }
        }
        return marked;
    }

    public void send(String audience, Long userId, String merchantId, String templateCode,
                     Map<String, String> params, String bizType, String bizId) {
        sendInternal(audience, userId, merchantId, templateCode, params, bizType, bizId, true);
    }

    private void sendInternal(String audience, Long userId, String merchantId, String templateCode,
                              Map<String, String> params, String bizType, String bizId,
                              boolean deferExternal) {
        sendInternal(audience, userId, merchantId, templateCode, params, bizType, bizId,
                deferExternal, null);
    }

    private void sendInternal(String audience, Long userId, String merchantId, String templateCode,
                              Map<String, String> params, String bizType, String bizId,
                              boolean deferExternal, String requestedClientMsgId) {
        NotificationTemplate tpl = templateRepository.findByCode(templateCode).orElse(null);
        if (tpl != null && isMarketingCategory(tpl.getCategory()) && userId != null) {
            String lockKey = acquireMarketingGate(userId, templateCode);
            if (lockKey == null) {
                return;
            }
            try {
                sendInternalBody(audience, userId, merchantId, templateCode, tpl, params, bizType, bizId,
                        deferExternal, requestedClientMsgId);
            } finally {
                distributedLockService.unlock(lockKey);
            }
            return;
        }
        sendInternalBody(audience, userId, merchantId, templateCode, tpl, params, bizType, bizId,
                deferExternal, requestedClientMsgId);
    }

    /**
     * 营销闸：免打扰时段直接抑制；否则拿用户级锁串行「计数 + 落库」防并发绕过日上限，
     * 计数达上限抑制。返回锁键（调用方 finally 解锁）；null = 本条抑制不发。
     */
    private String acquireMarketingGate(Long userId, String templateCode) {
        java.time.Instant now = clock.instant();
        if (isMarketingQuietHours(now)) {
            log.info("marketing suppressed in quiet hours template={} userId={}", templateCode, userId);
            return null;
        }
        String lockKey = "notify:marketing:" + userId;
        if (!distributedLockService.tryLock(lockKey, 30, 3)) {
            log.info("marketing suppressed, lock busy template={} userId={}", templateCode, userId);
            return null;
        }
        java.time.LocalDate today = now.atZone(MARKETING_ZONE).toLocalDate();
        long sentToday = logRepository.countMarketingInAppBetween(userId,
                today.atStartOfDay(MARKETING_ZONE).toInstant(),
                today.plusDays(1).atStartOfDay(MARKETING_ZONE).toInstant());
        if (sentToday >= MARKETING_DAILY_LIMIT) {
            log.info("marketing suppressed, daily limit template={} userId={} sentToday={}",
                    templateCode, userId, sentToday);
            distributedLockService.unlock(lockKey);
            return null;
        }
        return lockKey;
    }

    private void sendInternalBody(String audience, Long userId, String merchantId, String templateCode,
                                  NotificationTemplate tpl,
                                  Map<String, String> params, String bizType, String bizId,
                                  boolean deferExternal, String requestedClientMsgId) {
        if (tpl == null) {
            log.debug("notification template not found or inactive: {}", templateCode);
            return;
        }
        String title = render(tpl.getTitleTemplate(), params);
        String body = render(tpl.getBodyTemplate(), params);
        String clientMsgId = requestedClientMsgId == null || requestedClientMsgId.isBlank()
                ? NotificationDispatchOutboxService.idempotencyKey(new NotificationDispatchMessage(
                        tpl.getTemplateCode(), userId, title, body, bizType, bizId, params, "", audience, merchantId))
                : requestedClientMsgId;
        List<String> channelList = channels(tpl.getChannels(), tpl.getChannel());
        if (channelList.contains(IN_APP)) {
            self.persistInAppLog(new NotificationLogDraft(tpl.getTemplateCode(), IN_APP,
                    new NotificationLogDraft.NotificationTarget(audience, userId, merchantId),
                    new NotificationLogDraft.NotificationContent(title, body, bizType, bizId),
                    "inapp:" + clientMsgId, tpl.getCategory()));
        }
        // 站内信是业务事实，先于外部渠道落库；偏好只控制微信/短信，不阻断消息中心。
        if (!notifyPrefService.isEnabled(userId, tpl.getCategory())) {
            return;
        }
        boolean hasExternal = channelList.stream().anyMatch(c -> !IN_APP.equals(c));
        if (!hasExternal || userId == null) {
            return;
        }
        // 短信结构化参数随消息下发：阿里云通知短信需要模板变量（title/body 是渲染后文本，落不了变量）
        NotificationDispatchMessage message = new NotificationDispatchMessage(
                tpl.getTemplateCode(), userId, title, body, bizType, bizId, params,
                clientMsgId, audience, merchantId);
        boolean enqueued = false;
        try {
            outboxService.enqueue(message);
            enqueued = true;
        } catch (Exception e) {
            log.error("notification outbox enqueue failed template={} userId={}", templateCode, userId, e);
        }
        final boolean useOutbox = enqueued;
        Runnable external = () -> {
            if (useOutbox) {
                outboxService.dispatchByKey(clientMsgId);
            } else if (!outboxService.dispatchDirect(message)) {
                // WA-024 终局收口（2026-11-30）：dispatchDirect 内部已含忙锁等待重试；
                // 走到 false = 渠道持续失败/持续忙且当初 enqueue 失败（无持久化载体）。
                // 补救=再试一次 enqueue（DB 可能已恢复）→ 行落库后交给 outbox 重试调度接管；
                // 若 enqueue 撞唯一键（首次写入实际成功、响应丢失）⇒ dispatchByKey 按
                // 已有行收口；仍失败 ⇒ error 显式留痕（最终送达以 DB 可用为前提）。
                boolean durable = false;
                try {
                    outboxService.enqueue(message);
                    durable = true;
                } catch (Exception e) {
                    log.error("notification fallback enqueue failed key={}", clientMsgId, e);
                    try {
                        durable = outboxService.hasOutbox(clientMsgId);
                    } catch (Exception lookupFailure) {
                        log.error("notification fallback carrier lookup failed key={}", clientMsgId, lookupFailure);
                    }
                }
                if (!durable) {
                    log.error("notification fallback has no durable carrier — dropped key={} template={} userId={}",
                            clientMsgId, message.templateCode(), message.userId());
                    // 2026-12-15 审查 P2：只留一行 error 等于静默丢通知（DEAD 兜底要 outbox 行，这里没有），
                    // 补一条运营看得见的异常卡点；DB 真挂了报不进去，catch 后仍留 error。
                    reportNoCarrier(message, clientMsgId);
                    return;
                }
                try {
                    outboxService.dispatchByKey(clientMsgId);
                } catch (Exception e) {
                    log.error("notification fallback dispatch failed — durable outbox row retained for retry "
                            + "key={} template={} userId={}", clientMsgId, message.templateCode(), message.userId(), e);
                }
            }
        };
        if (deferExternal) {
            dispatchAfterCommit(external);
        } else {
            external.run();
        }
    }

    /**
     * 退款成功通知：站内信随退款终态事务落库，微信/短信/Kafka 在事务提交后发，
     * 避免外部 HTTP 占用资金事务，也避免回滚后假通知。
     *
     * @param orderRefund true=原路退款（深链订单详情）；false=余额退款（深链消息中心）
     */
    public void notifyRefundAfterCommit(Long userId, String orderOrRequestNo, int amountCents,
                                        boolean orderRefund) {
        notifyRefundAfterCommit(userId, orderOrRequestNo, amountCents, orderRefund,
                (orderRefund ? "FULL:" : "BALANCE_REFUND:") + orderOrRequestNo);
    }

    /**
     * @param notificationKey 退款幂等令牌；全额=FULL:orderId，部分=PARTIAL:orderId:行集指纹，
     *                        余额=BALANCE_REFUND:requestNo。同步/续跑必须复用同一令牌。
     */
    public void notifyRefundAfterCommit(Long userId, String orderOrRequestNo, int amountCents,
                                        boolean orderRefund, String notificationKey) {
        if (userId == null || amountCents <= 0 || notificationKey == null || notificationKey.isBlank()) {
            return;
        }
        String clientMsgId = refundClientMsgId(userId, notificationKey);
        try {
            // 站内信立即加入当前退款终态事务；外部渠道仍由 sendInternal 注册到 afterCommit。
            sendInternal(CONSUMER, userId, null, "refund_success",
                    Map.of("orderId", orderOrRequestNo == null ? "" : orderOrRequestNo,
                            "amount", BigDecimal.valueOf(amountCents, 2).toPlainString(),
                            "productName", orderRefund ? "订单商品" : "余额退款"),
                    orderRefund ? "REFUND" : "BALANCE_REFUND", orderOrRequestNo, true, clientMsgId);
        } catch (Exception e) {
            log.warn("refund notification failed userId={} ref={}", userId, orderOrRequestNo, e);
        }
    }

    /** 运营站内信幂等键：定长（10 前缀 + 32 hex + 冒号 + 分钟桶 ≤ 53 < 64），走 sha256Hex16 截断防 MA-616。 */
    private static String inAppOpsClientMsgId(Long userId, String bizType, String bizId,
                                              String title, String body, long bucket) {
        return "inapp:ops:" + sha256Hex16(userId + "|" + bizType + "|" + bizId
                + "|" + title + "|" + body) + ":" + bucket;
    }

    private static String sha256Hex16(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String refundClientMsgId(Long userId, String notificationKey) {
        String raw = "refund_success|" + userId + "|" + notificationKey;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * 外部渠道通知「无载体」被丢弃时补一条异常卡点（2026-12-15 审查 P2）。
     *
     * <p>站内信已随业务事务落库，这里丢的是微信/短信那一路：outbox 入队失败 + 直发失败 +
     * 补救入队仍失败且查不到落库行 ⇒ 只剩一行 error，没有任何运营侧痕迹。
     *
     * <p>在业务事务内不得直接 try/catch 这个 {@code REQUIRED} 的 report（抛错会把外层事务标成
     * rollback-only），所以有事务时统一登记到提交之后再报。
     */
    private void reportNoCarrier(NotificationDispatchMessage message, String clientMsgId) {
        if (opsExceptionService == null) {
            return;
        }
        Runnable action = () -> {
            try {
                opsExceptionService.report("NOTIFICATION_NO_CARRIER", "HIGH",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(
                                null, null, message.bizId(), message.userId()),
                        clientMsgId,
                        "外部通知无载体已丢弃",
                        "template=" + message.templateCode() + " userId=" + message.userId()
                                + " bizType=" + message.bizType() + " bizId=" + message.bizId()
                                + "；outbox 入队与直发均失败且查不到落库行，微信/短信侧未送达，请人工补发或核对渠道");
            } catch (Exception e) {
                log.error("notification no-carrier alert failed key={}", clientMsgId, e);
            }
        };
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            dispatchAfterCommit(action);
        } else {
            action.run();
        }
    }

    /** 站内信随业务事务落库；微信/短信/Kafka 外统一等事务提交后再发，避免回滚后假通知。 */
    private void dispatchAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        action.run();
                    } catch (RuntimeException e) {
                        log.error("notification afterCommit action failed", e);
                    }
                }
            });
        } else {
            action.run();
        }
    }

    @Transactional
    public void persistInAppLog(NotificationLogDraft draft) {
        saveLog(draft);
    }

    private record NotificationLogDraft(
            String templateCode, String channel, NotificationTarget target, NotificationContent content,
            String clientMsgId, String category) {
        private record NotificationTarget(String audience, Long userId, String merchantId) {}
        private record NotificationContent(String title, String body, String bizType, String bizId) {}
    }

    private void saveLog(NotificationLogDraft draft) {
        NotificationLog logEntry = new NotificationLog();
        logEntry.setTemplateCode(draft.templateCode());
        logEntry.setCategory(draft.category());
        logEntry.setChannel(draft.channel());
        logEntry.setAudience(draft.target().audience());
        logEntry.setUserId(draft.target().userId());
        logEntry.setMerchantId(draft.target().merchantId());
        logEntry.setTitle(draft.content().title());
        logEntry.setBody(draft.content().body());
        logEntry.setBizType(draft.content().bizType());
        logEntry.setBizId(draft.content().bizId());
        logEntry.setClientMsgId(draft.clientMsgId());
        logEntry.setStatus("SENT");
        logEntry.setCreatedAt(Instant.now());
        if (draft.clientMsgId() != null) {
            logRepository.insertIgnore(logEntry);
        } else {
            logRepository.save(logEntry);
        }
        log.info("notification sent channel={} template={} audience={} userId={} merchantId={}",
                draft.channel(), draft.templateCode(), draft.target().audience(),
                draft.target().userId(), draft.target().merchantId());
    }

    private static java.util.List<String> channels(String channels, String fallback) {
        String raw = channels != null && !channels.isBlank() ? channels : fallback;
        if (raw == null || raw.isBlank()) {
            return List.of(IN_APP);
        }
        return java.util.Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .map(String::toUpperCase)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<NotificationDto> consumerNotifications(Long userId, int limit) {
        return logRepository.findConsumerRecent(userId, limit).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public long consumerUnreadCount(Long userId) {
        return logRepository.countUnreadConsumer(userId);
    }

    @Transactional
    public void markConsumerRead(Long userId, Long id) {
        runWithNotificationLogLock(id, () -> {
            doMarkConsumerRead(userId, id);
            return null;
        });
    }

    private void doMarkConsumerRead(Long userId, Long id) {
        NotificationLog logEntry = logRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if (logEntry.getUserId() == null || !logEntry.getUserId().equals(userId)
                || !CONSUMER.equals(logEntry.getAudience()) || !IN_APP.equals(logEntry.getChannel())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该消息");
        }
        if (logEntry.getReadAt() == null) {
            logEntry.setReadAt(Instant.now());
            logRepository.save(logEntry);
        }
    }

    @Transactional
    public void markConsumerAllRead(Long userId) {
        runWithConsumerNotificationLock(userId, () -> {
            doMarkConsumerAllRead(userId);
            return null;
        });
    }

    private void doMarkConsumerAllRead(Long userId) {
        // W-6：旧实现只标最近100条，与全量未读计数口径不一致，「全部已读」后
        // 角标仍剩旧未读。改一条批量 UPDATE 全量置已读（与 countUnread 同条件）。
        logRepository.markConsumerAllRead(userId, Instant.now());
    }

    @Transactional(readOnly = true)
    public List<NotificationDto> merchantNotifications(String merchantId, int limit) {
        return merchantNotifications(java.util.List.of(merchantId), null, limit);
    }

    /**
     * M5+M13：消息按组织范围聚合（merchantIds=所选组织或全部绑定商户），
     * 已读按人判定：存量共享 read_at 非空或本人有 merchant_notification_read 行。
     * userId 为 null 时只认存量共享已读（旧调用方兼容）。
     */
    @Transactional(readOnly = true)
    public List<NotificationDto> merchantNotifications(java.util.Collection<String> merchantIds,
                                                       Long userId, int limit) {
        List<NotificationLog> rows = logRepository.findMerchantRecentIn(merchantIds, limit);
        if (userId == null || rows.isEmpty()) {
            return rows.stream().map(this::toDto).toList();
        }
        java.util.Map<Long, Instant> readAtById = new java.util.HashMap<>();
        List<Long> ids = rows.stream().map(NotificationLog::getId).toList();
        for (java.util.Map<String, Object> row : logRepository.findMerchantReadRows(userId, ids)) {
            Object nid = row.get("notification_id");
            Object readAt = row.get("read_at");
            if (nid instanceof Number num) {
                readAtById.put(num.longValue(), toInstantOrNull(readAt));
            }
        }
        return rows.stream().map(n -> {
            Instant perUserReadAt = readAtById.get(n.getId());
            boolean read = n.getReadAt() != null || readAtById.containsKey(n.getId());
            Instant readAt = n.getReadAt() != null ? n.getReadAt() : perUserReadAt;
            return new NotificationDto(n.getId(), n.getTitle(), n.getBody(), n.getTemplateCode(),
                    n.getChannel(), n.getAudience(), n.getBizType(), n.getBizId(), read, readAt,
                    n.getCreatedAt(), n.getUserId(), n.getMerchantId(), null, n.getStatus());
        }).toList();
    }

    private static Instant toInstantOrNull(Object value) {
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        return null;
    }

    @Transactional(readOnly = true)
    public long merchantUnreadCount(String merchantId) {
        return logRepository.countUnreadMerchant(merchantId);
    }

    /** M5+M13：组织范围内本人未读数（存量共享已读 + 本人已读行双口径）。 */
    @Transactional(readOnly = true)
    public long merchantUnreadCount(java.util.Collection<String> merchantIds, Long userId) {
        if (merchantIds == null || merchantIds.isEmpty()) {
            return 0L;
        }
        if (userId == null) {
            long total = 0;
            for (String merchantId : merchantIds) {
                total += logRepository.countUnreadMerchant(merchantId);
            }
            return total;
        }
        return logRepository.countUnreadMerchantForUser(merchantIds, userId);
    }

    @Transactional
    public void markMerchantRead(String merchantId, Long id) {
        markMerchantRead(java.util.List.of(merchantId), null, id);
    }

    /**
     * M13：标记已读只写本人行，不再写共享 read_at——一个成员点开不再替全商户已读。
     * userId 为 null 的旧调用方保持存量共享写口径（兼容测试/内部调用）。
     */
    @Transactional
    public void markMerchantRead(java.util.Collection<String> merchantIds, Long userId, Long id) {
        runWithNotificationLogLock(id, () -> {
            doMarkMerchantRead(merchantIds, userId, id);
            return null;
        });
    }

    private void doMarkMerchantRead(java.util.Collection<String> merchantIds, Long userId, Long id) {
        NotificationLog logEntry = logRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if (logEntry.getMerchantId() == null || merchantIds == null
                || !merchantIds.contains(logEntry.getMerchantId())
                || !MERCHANT.equals(logEntry.getAudience())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该消息");
        }
        if (userId != null) {
            logRepository.insertMerchantRead(id, userId);
            return;
        }
        if (logEntry.getReadAt() == null) {
            logEntry.setReadAt(Instant.now());
            logRepository.save(logEntry);
        }
    }

    @Transactional(readOnly = true)
    public List<NotificationDto> adminRecent(int limit) {
        return enrichRecipients(logRepository.findRecent(limit));
    }

    @Transactional(readOnly = true)
    public PageResult<NotificationDto> adminPage(int page, int size) {
        return adminPage(page, size, null, null, null, null);
    }

    @Transactional(readOnly = true)
    public PageResult<NotificationDto> adminPage(int page, int size, String q, String audience,
                                                 String channel, String status) {
        if (audience != null && !audience.isBlank()
                && !CONSUMER.equalsIgnoreCase(audience.trim())
                && !MERCHANT.equalsIgnoreCase(audience.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "受众仅支持 CONSUMER / MERCHANT");
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Page<NotificationLog> result = logRepository.searchRecent(p, s, q, audience, channel, status);
        return new PageResult<>(enrichRecipients(result.getRecords()), p, s, result.getTotal());
    }

    /** 运营手动发站内信（不依赖模板）。 */
    @Transactional
    public NotificationDto sendManual(Long operatorId, AdminManualNotificationRequest body) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String audience = body.audience() == null ? "" : body.audience().trim().toUpperCase();
        if (!CONSUMER.equals(audience) && !MERCHANT.equals(audience)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "受众仅支持 CONSUMER / MERCHANT");
        }
        String title = body.title() == null ? "" : body.title().trim();
        String content = body.body() == null ? "" : body.body().trim();
        if (title.isEmpty() || content.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题与内容不能为空");
        }
        if (title.length() > 80 || content.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题不能超过 80 字、正文不能超过 500 字");
        }
        // 交叉字段清零：消费者行此前可同时带 merchantId（反之亦然），收件人回填与查重口径错乱
        Long userId = CONSUMER.equals(audience) ? body.userId() : null;
        String merchantId = MERCHANT.equals(audience) && body.merchantId() != null
                && !body.merchantId().isBlank() ? body.merchantId().trim() : null;
        if (CONSUMER.equals(audience) && (userId == null || userId <= 0
                || userId >= com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "发给消费者需填写有效用户ID");
        }
        if (MERCHANT.equals(audience) && (merchantId == null || merchantId.length() > 64)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "发给商户需填写有效商户ID");
        }
        if (body.bizType() != null && !body.bizType().isBlank()
                && !"OPS_MANUAL".equals(body.bizType().trim())) {
            // 手动信不得伪造 REFUND/ORDER 等系统业务类型冒充系统通知
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手动站内信 bizType 仅支持 OPS_MANUAL");
        }
        if (body.bizId() != null && body.bizId().trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bizId 不能超过 64 字");
        }
        if (CONSUMER.equals(audience)) {
            return runWithConsumerNotificationLock(userId, () -> doSendManual(operatorId, body, audience,
                    title, content, userId, merchantId));
        }
        return runWithMerchantNotificationLock(merchantId, () -> doSendManual(operatorId, body, audience,
                title, content, userId, merchantId));
    }

    /** 运营修正站内信标题/正文（不改受众与关联单）。 */
    @Transactional
    public NotificationDto updateManual(Long operatorId, Long id, AdminUpdateNotificationRequest body) {
        if (id == null || id <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "消息 ID 无效");
        }
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String title = body.title() == null ? "" : body.title().trim();
        String content = body.body() == null ? "" : body.body().trim();
        if (title.isEmpty() || content.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题与内容不能为空");
        }
        if (title.length() > 80 || content.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题不能超过 80 字、正文不能超过 500 字");
        }
        return runWithNotificationLogLock(id, () -> {
            NotificationLog logEntry = logRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            requireEditableManual(logEntry);
            String oldTitle = logEntry.getTitle();
            logEntry.setTitle(title);
            logEntry.setBody(content);
            if (logRepository.updateById(logEntry) == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL);
            }
            auditService.appendLog(operatorId, "NOTIFY_UPDATE", "NOTIFICATION_LOG",
                    String.valueOf(id), "oldTitle=" + oldTitle + ",title=" + title);
            log.info("manual notification updated by={} id={}", operatorId, id);
            return toDto(logEntry);
        });
    }

    /** 运营删除站内信记录。 */
    @Transactional
    public void deleteManual(Long operatorId, Long id) {
        if (id == null || id <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "消息 ID 无效");
        }
        runWithNotificationLogLock(id, () -> {
            NotificationLog logEntry = logRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            requireEditableManual(logEntry);
            if (logRepository.deleteById(logEntry.getId()) == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL);
            }
            auditService.appendLog(operatorId, "NOTIFY_DELETE", "NOTIFICATION_LOG",
                    String.valueOf(id), "audience=" + logEntry.getAudience()
                            + ",userId=" + logEntry.getUserId() + ",merchantId=" + logEntry.getMerchantId());
            log.info("manual notification deleted by={} id={}", operatorId, id);
            return null;
        });
    }

    /** 批量删除；逐条加锁，已删除的跳过。 */
    @Transactional
    public int deleteManualBatch(Long operatorId, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        if (ids.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量删除一次不能超过 100 条");
        }
        int deleted = 0;
        for (Long id : new LinkedHashSet<>(ids)) {
            if (id == null || id <= 0) {
                continue;
            }
            try {
                deleteManual(operatorId, id);
                deleted++;
            } catch (ResponseStatusException e) {
                // 不存在/系统消息/已读不可删：跳过并由 deleted 计数如实反映，不整批回滚
                if (e.getStatusCode() != HttpStatus.NOT_FOUND
                        && e.getStatusCode() != HttpStatus.CONFLICT) {
                    throw e;
                }
            }
        }
        return deleted;
    }

    /**
     * 运营重试投递失败消息（消息记录 FAILED 行此前无任何处置动作）。
     * 仅 FAILED 且非站内信渠道可重试；按 clientMsgId 找 outbox 行回置重投
     * （payload 只在 outbox，log 行重构不出模板参数）。无 outbox 行 fail-closed 409，
     * 引导关闭；outbox 已 SENT 说明实际已送达，只修正 log 状态不重复发。
     * 不加 @Transactional：外部投递在事务外，状态推进走单语句 CAS。
     */
    public NotificationDto retryFailed(Long operatorId, Long id) {
        if (id == null || id <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "消息 ID 无效");
        }
        return runWithNotificationLogLock(id, () -> {
            NotificationLog logEntry = logRepository.selectById(id);
            if (logEntry == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL);
            }
            if (!"FAILED".equals(logEntry.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仅投递失败的消息可重试，当前状态：" + logEntry.getStatus());
            }
            if (IN_APP.equals(logEntry.getChannel())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "站内信无外部投递可重试，请关闭该记录");
            }
            String key = logEntry.getClientMsgId();
            if (key == null || key.isBlank()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该失败记录无幂等键，无法定位投递队列，请关闭后按业务重新触发");
            }
            String outcome = outboxService.manualRetryByKey(key.trim());
            if ("CLOSED".equals(outcome)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该消息投递已被运营关闭停止，不可重试；请关闭该记录后按业务重新触发");
            }
            if ("BUSY".equals(outcome)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该消息正在投递处理中，请稍后刷新查看结果");
            }
            if ("NOT_FOUND".equals(outcome)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "投递队列中无此消息（直发路径无 payload 可重放），请关闭该记录后按业务重新触发");
            }
            if ("SENT".equals(outcome) || "DISPATCHED".equals(outcome)) {
                if (logRepository.updateStatusCas(id, "FAILED", "SENT") == 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "消息状态已变化，请刷新后重试");
                }
                logEntry.setStatus("SENT");
            }
            auditService.appendLog(operatorId, "NOTIFY_RETRY", "NOTIFICATION_LOG",
                    String.valueOf(id), "channel=" + logEntry.getChannel()
                            + ",template=" + logEntry.getTemplateCode() + ",outcome=" + outcome);
            log.info("notification retry by={} id={} outcome={}", operatorId, id, outcome);
            return toDto(logEntry);
        });
    }

    /**
     * 运营关闭投递失败消息（确认不再投递）：先停投 outbox（PENDING/FAILED/DEAD
     * →CLOSED，与投递同锁串行，高危4），再 FAILED→CLOSED CAS 关 log；只关 log
     * 会被 outbox 自动重试继续投递。outbox 已 SENT 说明实际已送达，拒绝关闭
     * 并引导重试修正 log 状态。关闭原因必填进审计（低危：此前可空，事后无从
     * 追溯为何停投）。已关闭重复调用 409 明示，不静默当成功。
     */
    public NotificationDto closeFailed(Long operatorId, Long id, String reason) {
        if (id == null || id <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "消息 ID 无效");
        }
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "关闭原因不能为空");
        }
        if (trimmedReason.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "关闭原因不能超过 512 字");
        }
        return runWithNotificationLogLock(id, () -> {
            NotificationLog logEntry = logRepository.selectById(id);
            if (logEntry == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL);
            }
            if (!"FAILED".equals(logEntry.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仅投递失败的消息可关闭，当前状态：" + logEntry.getStatus());
            }
            String outboxOutcome = "NOT_FOUND";
            if (!IN_APP.equals(logEntry.getChannel())
                    && logEntry.getClientMsgId() != null
                    && !logEntry.getClientMsgId().isBlank()) {
                outboxOutcome = outboxService.closeByKey(
                        logEntry.getClientMsgId().trim(), trimmedReason);
                if ("SENT".equals(outboxOutcome)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "该消息实际已送达（投递队列已 SENT），不能关闭；请执行重试修正记录状态");
                }
                if ("BUSY".equals(outboxOutcome)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "该消息正在投递处理中，请稍后刷新后再关闭");
                }
            }
            if (logRepository.updateStatusCas(id, "FAILED", "CLOSED") == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "消息状态已变化，请刷新后重试");
            }
            logEntry.setStatus("CLOSED");
            auditService.appendLog(operatorId, "NOTIFY_CLOSE", "NOTIFICATION_LOG",
                    String.valueOf(id), "channel=" + logEntry.getChannel()
                            + ",template=" + logEntry.getTemplateCode()
                            + ",outbox=" + outboxOutcome
                            + ",reason=" + trimmedReason);
            log.info("notification closed by={} id={}", operatorId, id);
            return toDto(logEntry);
        });
    }

    /**
     * 仅未读的手动站内信可修正/撤回。此前任意消息（退款等系统通知、外部渠道行、
     * 已读消息）都能改标题正文或硬删，收件人看到的内容与发送记录可被事后篡改。
     */
    private static void requireEditableManual(NotificationLog logEntry) {
        boolean manual = "OPS_MANUAL".equals(logEntry.getTemplateCode())
                && IN_APP.equals(logEntry.getChannel())
                && (CONSUMER.equals(logEntry.getAudience()) || MERCHANT.equals(logEntry.getAudience()));
        if (!manual) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅手动站内信可编辑/删除，系统消息不可改删");
        }
        if (logEntry.getReadAt() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "消息已被收件人读过，不可再编辑/删除");
        }
    }

    private NotificationDto doSendManual(Long operatorId, AdminManualNotificationRequest body, String audience,
                                         String title, String content, Long userId, String merchantId) {
        String bizType = body.bizType() == null || body.bizType().isBlank() ? "OPS_MANUAL" : body.bizType().trim();
        String bizId;
        if (body.bizId() == null || body.bizId().isBlank()) {
            long operatorKey = operatorId == null ? 0 : operatorId;
            bizId = "OPS-" + operatorKey;
        } else {
            bizId = body.bizId().trim();
        }
        // 消息重复修复（lane D）：手动发送此前无任何幂等——双击、前端超时重试、网关重投
        // 都会再落一条一模一样的站内信。sendManual 已持收件人级锁串行化，这里在锁内做
        // 120 秒窗口查重（同受众/收件人/标题/正文/biz）：命中直接回既有行，不重复落库、
        // 不重复审计；窗口外同文案再发视为运营有意重发，放行。
        var duplicateQuery = Wrappers.<NotificationLog>lambdaQuery()
                .eq(NotificationLog::getTemplateCode, "OPS_MANUAL")
                .eq(NotificationLog::getChannel, IN_APP)
                .eq(NotificationLog::getAudience, audience)
                .eq(NotificationLog::getTitle, title)
                .eq(NotificationLog::getBody, content)
                .eq(NotificationLog::getBizType, bizType)
                .eq(NotificationLog::getBizId, bizId)
                .ge(NotificationLog::getCreatedAt, clock.instant().minusSeconds(120))
                .orderByDesc(NotificationLog::getCreatedAt)
                .last("LIMIT 1");
        if (userId != null) {
            duplicateQuery.eq(NotificationLog::getUserId, userId);
        } else {
            duplicateQuery.isNull(NotificationLog::getUserId);
        }
        if (merchantId != null) {
            duplicateQuery.eq(NotificationLog::getMerchantId, merchantId);
        } else {
            duplicateQuery.isNull(NotificationLog::getMerchantId);
        }
        List<NotificationLog> duplicates = logRepository.selectList(duplicateQuery);
        if (duplicates != null && !duplicates.isEmpty()) {
            log.info("manual notification deduped within 120s window audience={} userId={} merchantId={} existingId={}",
                    audience, userId, merchantId, duplicates.get(0).getId());
            return toDto(duplicates.get(0));
        }
        NotificationLog logEntry = new NotificationLog();
        logEntry.setTemplateCode("OPS_MANUAL");
        logEntry.setChannel(IN_APP);
        logEntry.setAudience(audience);
        logEntry.setUserId(userId);
        logEntry.setMerchantId(merchantId);
        logEntry.setTitle(title);
        logEntry.setBody(content);
        logEntry.setBizType(bizType);
        logEntry.setBizId(bizId);
        logEntry.setStatus("SENT");
        logEntry.setCreatedAt(clock.instant());
        logRepository.save(logEntry);
        auditService.appendLog(operatorId, "NOTIFY_SEND", "NOTIFICATION_LOG",
                String.valueOf(logEntry.getId()),
                "audience=" + audience + ",userId=" + userId + ",merchantId=" + merchantId
                        + ",bizType=" + bizType + ",title=" + title);
        log.info("manual notification sent by={} audience={} userId={} merchantId={} id={}",
                operatorId, audience, userId, merchantId, logEntry.getId());
        return toDto(logEntry);
    }

    static String consumerNotificationLockKey(long userId) {
        return "notification:consumer:" + userId;
    }

    static String merchantNotificationLockKey(String merchantId) {
        return "notification:merchant:" + merchantId;
    }

    static String notificationLogLockKey(long logId) {
        return "notification:log:" + logId;
    }

    private <T> T runWithConsumerNotificationLock(long userId, Supplier<T> action) {
        return runWithLock(consumerNotificationLockKey(userId), action);
    }

    private <T> T runWithMerchantNotificationLock(String merchantId, Supplier<T> action) {
        return runWithLock(merchantNotificationLockKey(merchantId), action);
    }

    private <T> T runWithNotificationLogLock(long logId, Supplier<T> action) {
        return runWithLock(notificationLogLockKey(logId), action);
    }

    private <T> T runWithLock(String lockKey, Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "消息处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private NotificationDto toDto(NotificationLog n) {
        return new NotificationDto(
                n.getId(),
                n.getTitle(),
                n.getBody(),
                n.getTemplateCode(),
                n.getChannel(),
                n.getAudience(),
                n.getBizType(),
                n.getBizId(),
                n.getReadAt() != null,
                n.getReadAt(),
                n.getCreatedAt(),
                n.getUserId(),
                n.getMerchantId(),
                null,
                n.getStatus()
        );
    }

    /** 批次2 消息收件人已读：运营列表批量回填收件人姓名（消费者姓名/商户名），
     *  read/readAt 已在 DTO 内，运营可直接看谁已读谁未读。 */
    private List<NotificationDto> enrichRecipients(List<NotificationLog> rows) {
        if (rows == null || rows.isEmpty() || displayEnrichmentService == null) {
            return rows == null ? List.of() : rows.stream().map(this::toDto).toList();
        }
        var users = displayEnrichmentService.users(
                rows.stream().map(NotificationLog::getUserId).toList());
        var merchants = displayEnrichmentService.merchantNames(
                rows.stream().map(NotificationLog::getMerchantId).toList());
        return rows.stream().map(n -> {
            String name = null;
            if (n.getUserId() != null && users.get(n.getUserId()) != null) {
                name = users.get(n.getUserId()).userName();
            } else if (n.getMerchantId() != null) {
                name = merchants.get(n.getMerchantId());
            }
            NotificationDto base = toDto(n);
            return new NotificationDto(base.id(), base.title(), base.body(),
                    base.templateCode(), base.channel(), base.audience(), base.bizType(),
                    base.bizId(), base.read(), base.readAt(), base.createdAt(),
                    base.recipientUserId(), base.recipientMerchantId(), name, base.status());
        }).toList();
    }

    private static String render(String template, Map<String, String> params) {
        if (template == null) {
            return "";
        }
        String out = template;
        if (params != null) {
            for (Map.Entry<String, String> e : params.entrySet()) {
                out = out.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
            }
        }
        return out;
    }
}

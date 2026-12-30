package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ReplyFeedbackRequest;
import com.aicabinet.common.dto.SubmitFeedbackRequest;
import com.aicabinet.common.dto.UserFeedbackDto;
import com.aicabinet.trade.domain.UserFeedback;
import com.aicabinet.trade.domain.UserFeedbackMessage;
import com.aicabinet.trade.mapper.UserFeedbackMapper;
import com.aicabinet.trade.mapper.UserFeedbackMessageMapper;
import com.aicabinet.trade.support.CustomerServicePolicy;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class UserFeedbackService {
    private static final String PERM_OPS_FEEDBACK_REPLY = "ops:feedback:reply";
    private static final String PERM_OPS_FEEDBACK = "ops:feedback";


    private static final Set<String> FEEDBACK_TYPES = Set.of("COMPLAINT", "SUGGESTION", "BUG", "PRAISE");

    private final UserFeedbackMapper repository;
    private final PermissionService permissionService;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;

    /** V625 追加式回复消息（可选注入，不改既有构造器签名打挂测试桩；为 null 时仅更新 reply 列）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserFeedbackMessageMapper feedbackMessageRepository;

    /** V625 回复通知用户（可选注入同上）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notificationService;

    public UserFeedbackService(UserFeedbackMapper repository,
                               PermissionService permissionService,
                               DistributedLockService distributedLockService,
                               AdminAuditService auditService) {
        this.repository = repository;
        this.permissionService = permissionService;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
    }

    @Transactional
    public UserFeedbackDto submit(Long userId, SubmitFeedbackRequest body) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String type = body.feedbackType() == null ? "" : body.feedbackType().trim().toUpperCase(Locale.ROOT);
        if (!FEEDBACK_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "反馈类型无效");
        }
        String content = body.content() == null ? "" : body.content().trim();
        if (content.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "反馈内容不能为空");
        }
        String idempotencyKey = body.idempotencyKey() == null ? null : body.idempotencyKey().trim();
        if (idempotencyKey != null && idempotencyKey.isEmpty()) {
            idempotencyKey = null;
        }
        if (idempotencyKey != null) {
            UserFeedback existing = repository.findByUserIdAndIdempotencyKey(userId, idempotencyKey)
                    .orElse(null);
            if (existing != null) {
                return toDtoWithMessages(existing, true);
            }
        }
        UserFeedback row = new UserFeedback();
        row.setUserId(userId);
        row.setFeedbackType(type);
        row.setContent(content);
        row.setContactInfo(sanitizeContactInfo(body.contactInfo()));
        row.setDeviceId(blankToNull(body.deviceId()));
        row.setSessionId(blankToNull(body.sessionId()));
        row.setIdempotencyKey(idempotencyKey);
        row.setRating(body.rating());
        row.setStatus("PENDING");
        Instant now = Instant.now();
        row.setCreatedAt(now);
        // V625 SLA（投诉24h/故障48h/建议72h）+ 分类分流
        row.setSlaDueAt(now.plus(CustomerServicePolicy.feedbackSlaHours(type),
                java.time.temporal.ChronoUnit.HOURS));
        String triage = CustomerServicePolicy.feedbackTriageCategory(type, content);
        row.setTriageCategory(triage);
        row.setRouteTo(CustomerServicePolicy.feedbackRouteTo(triage));
        if (idempotencyKey == null) {
            return toDto(repository.save(row), true);
        }
        // 带键并发冲突走 ON CONFLICT DO NOTHING（见 mapper）：普通 insert 抛
        // DuplicateKey 后在同一 PostgreSQL 事务内回读必撞 25P02（事务已中止），
        // 幂等重放反而 500。冲突返回 null 后回读既有记录，事务未被毒化。
        Long insertedId = repository.insertIgnoreReturningId(row);
        if (insertedId != null) {
            row.setFeedbackId(insertedId);
            return toDto(row, true);
        }
        UserFeedback existing = repository.findByUserIdAndIdempotencyKey(userId, idempotencyKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "反馈提交冲突，请稍后重试"));
        return toDtoWithMessages(existing, true);
    }

    @Transactional(readOnly = true)
    public List<UserFeedbackDto> listMine(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        List<UserFeedback> rows = repository.findByUserIdOrderByCreatedAtDesc(userId);
        var messages = messagesByFeedbackId(rows);
        return rows.stream()
                .map(f -> toDto(f, true, messages.getOrDefault(f.getFeedbackId(), List.of())))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<UserFeedbackDto> list(Long operatorId, String status) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_FEEDBACK, PERM_OPS_FEEDBACK_REPLY);
        List<UserFeedback> rows = status == null || status.isBlank()
                ? repository.findAllOrderByCreatedAtDesc()
                : repository.findByStatusOrderByCreatedAtDesc(status.trim().toUpperCase());
        // 运营侧 contactInfo 只下发脱敏值、sessionId 不下发（见 toDto）
        var messages = messagesByFeedbackId(rows);
        return rows.stream()
                .map(f -> toDto(f, false, messages.getOrDefault(f.getFeedbackId(), List.of())))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<UserFeedbackDto> listPage(Long operatorId, String status, int page, int size) {
        return listPage(operatorId, status, null, null, null, null, false, page, size);
    }

    /**
     * 运营列表筛选：状态 / 关键词（内容或回复）/ 类型 / 创建日期区间 / 仅超期未处理。
     * 日期接受 yyyy-MM-dd（按 Asia/Shanghai 自然日，结束日含全天）或带偏移的
     * ISO 日期时间；类型不在已知集合内直接 400，不静默返回空列表误导运营。
     */
    @Transactional(readOnly = true)
    public PageResult<UserFeedbackDto> listPage(Long operatorId, String status, String keyword,
                                                String feedbackType, String createdFrom,
                                                String createdTo, boolean overdueOnly,
                                                int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_FEEDBACK, PERM_OPS_FEEDBACK_REPLY);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        String statusFilter = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        String typeFilter = feedbackType == null || feedbackType.isBlank()
                ? null : feedbackType.trim().toUpperCase(Locale.ROOT);
        if (typeFilter != null && !FEEDBACK_TYPES.contains(typeFilter)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "反馈类型无效");
        }
        if (statusFilter != null && !Set.of("PENDING", "HANDLED", "REPLIED", "CLOSED", "WITHDRAWN")
                .contains(statusFilter)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "反馈状态无效");
        }
        String keywordFilter = keyword == null || keyword.isBlank() ? null : keyword.trim();
        Instant from = parseDateBound(createdFrom, false);
        Instant toExclusive = parseDateBound(createdTo, true);
        if (from != null && toExclusive != null && !from.isBefore(toExclusive)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "日期区间无效");
        }
        Page<UserFeedback> result = repository.search(statusFilter, keywordFilter, typeFilter,
                from, toExclusive, overdueOnly, Instant.now(), p, s);
        var messages = messagesByFeedbackId(result.getRecords());
        List<UserFeedbackDto> items = result.getRecords().stream()
                .map(f -> toDto(f, false, messages.getOrDefault(f.getFeedbackId(), List.of())))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /** 日期界解析：yyyy-MM-dd 按 Asia/Shanghai 自然日（结束界取次日零点作排他上界）。 */
    static Instant parseDateBound(String value, boolean endOfDay) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        try {
            if (v.matches("\\d{4}-\\d{2}-\\d{2}")) {
                java.time.LocalDate date = java.time.LocalDate.parse(v);
                java.time.LocalDate bound = endOfDay ? date.plusDays(1) : date;
                return bound.atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant();
            }
            return java.time.OffsetDateTime.parse(v).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "日期格式无效");
        }
    }

    /**
     * 回复用户（对外回复，不是运营内部备注）：回复写入 reply 列并追加消息行，
     * 消费者「我的反馈」直接可见，且以回复全文发站内通知。系统无内部备注字段，
     * 运营页文案必须按此口径提示，内部处理意见不得写进回复。
     * 已处理（HANDLED）可再次调用追加新回复（旧回复不撤回）；已撤回拒绝。
     */
    @Transactional
    public UserFeedbackDto reply(Long operatorId, Long feedbackId, ReplyFeedbackRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_FEEDBACK_REPLY);
        if (feedbackId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "feedbackId required");
        }
        return runWithFeedbackLock(feedbackId, () -> doReply(operatorId, feedbackId, body));
    }

    private UserFeedbackDto doReply(Long operatorId, Long feedbackId, ReplyFeedbackRequest body) {
        String reply = body == null || body.reply() == null ? "" : body.reply().trim();
        if (reply.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "回复内容不能为空");
        }
        UserFeedback item = repository.findByIdForUpdate(feedbackId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "反馈不存在"));
        // 仅待处理可首次回复、已处理（含历史 REPLIED 别名）可追加；已撤回/已关闭/未知状态
        // 一律拒绝（此前只拒 WITHDRAWN，未知状态会被回复直接洗成 HANDLED）。
        if (!"PENDING".equals(item.getStatus()) && !"HANDLED".equals(item.getStatus())
                && !"REPLIED".equals(item.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "WITHDRAWN".equals(item.getStatus())
                            ? "该反馈已由用户撤回，不可回复"
                            : "该反馈当前状态不可回复（当前 " + item.getStatus() + "）");
        }
        // V625 追加式消息：每条回复落一行不覆盖历史；reply 列保留最新一条兼容既有展示。
        Long messageId = null;
        if (feedbackMessageRepository != null) {
            // 历史反馈只有 reply 列、无消息行：追加前先把旧回复回填成消息行，
            // 否则新消息串非空后消费者/运营页只看消息串，旧回复直接消失。
            if (item.getReply() != null && !item.getReply().isBlank()
                    && feedbackMessageRepository.findByFeedbackIdOrderByCreatedAtAsc(feedbackId).isEmpty()) {
                UserFeedbackMessage legacy = new UserFeedbackMessage();
                legacy.setFeedbackId(feedbackId);
                legacy.setAuthorType("PLATFORM");
                legacy.setAuthorId(item.getHandlerId());
                legacy.setBody(item.getReply());
                feedbackMessageRepository.save(legacy);
            }
            UserFeedbackMessage message = new UserFeedbackMessage();
            message.setFeedbackId(feedbackId);
            message.setAuthorType("PLATFORM");
            message.setAuthorId(operatorId);
            message.setBody(reply);
            feedbackMessageRepository.save(message);
            messageId = message.getMessageId();
        }
        String fromStatus = item.getStatus();
        item.setReply(reply);
        item.setHandlerId(operatorId);
        item.setStatus("HANDLED");
        item.setHandledAt(Instant.now());
        UserFeedback saved = repository.save(item);
        // 回复即状态变更（PENDING/REPLIED→HANDLED，HANDLED 追加）：此前回复成功、
        // 用户端可见却无审计，无法回答谁何时回复。审计与删除/撤回/评价同规范：
        // 只记类型、状态迁移、回复长度与消息号，不落回复全文（审计表全员可读）。
        auditService.appendLog(operatorId, "USER_FEEDBACK_REPLY", "USER_FEEDBACK",
                String.valueOf(feedbackId),
                "type=" + saved.getFeedbackType()
                        + ",from=" + fromStatus + ",to=HANDLED"
                        + ",replyLength=" + reply.length()
                        + ",messageId=" + messageId);
        UserFeedbackDto dto = toDtoWithMessages(saved, false);
        if (notificationService != null && saved.getUserId() != null) {
            // 通知必须在回复事务提交后发：notifyConsumerDirectInApp 是 REQUIRED
            // 加入本事务，此前在本事务内调用并吞异常，通知写失败会毒化 PostgreSQL
            // 事务（25P02），随后回读/提交整单回滚，「通知失败不阻断」并不成立。
            // afterCommit 时回复已落库，通知在自己的事务里失败只丢通知不丢回复；
            // 无事务同步（单测直调）时直接发并吞异常，口径不变。
            Long notifyUserId = saved.getUserId();
            String notifyKey = "feedback-reply:" + feedbackId + ":"
                    + (messageId == null ? saved.getHandledAt() : messageId);
            Runnable notify = () -> {
                try {
                    notificationService.notifyConsumerDirectInApp(notifyUserId,
                            "feedback_reply", "反馈回复", reply, "FEEDBACK",
                            String.valueOf(feedbackId), notifyKey);
                } catch (RuntimeException ignored) {
                    // 通知失败不阻断回复落库（消息已追加，站内可查）
                }
            };
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(
                        new TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                notify.run();
                            }
                        });
            } else {
                notify.run();
            }
        }
        return dto;
    }

    /**
     * 删除用户反馈。
     *
     * <p>MA-111：原来「有查看权（{@code ops:feedback}）就能删」，且 {@code deleteById} 是**物理删**、
     * 全类零留痕 ⇒ 用户原文被抹掉后无法回答谁删的。现在写侧只认回复码
     * {@code ops:feedback:reply}（与 {@code reply()} 同闸），并在删前把**非 PII 摘要**落审计
     * （不写 content/contactInfo 正文，只记类型、状态、正文长度——审计表是全员可读的）。
     */
    @Transactional
    public void delete(Long operatorId, Long feedbackId) {
        permissionService.requirePermission(operatorId, PERM_OPS_FEEDBACK_REPLY);
        if (feedbackId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "feedbackId required");
        }
        runWithFeedbackLock(feedbackId, () -> {
            UserFeedback feedback = repository.findByIdForUpdate(feedbackId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "反馈不存在"));
            // 物理删只许待处理（垃圾/误报）与已撤回：已处理已有用户可见回复与处理记录，
            // 删掉会抹原文+回复+审计链；未知状态同样拒绝，避免新状态被误删。
            // 已处理反馈的清理/个人信息删除诉求需另走保留策略拍板，不在此口子放行。
            if (!"PENDING".equals(feedback.getStatus()) && !"WITHDRAWN".equals(feedback.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该反馈已处理或状态未知，不可删除（当前 " + feedback.getStatus() + "）");
            }
            repository.deleteById(feedbackId);
            auditService.appendLog(operatorId, "USER_FEEDBACK_DELETE", "USER_FEEDBACK",
                    String.valueOf(feedbackId),
                    "type=" + feedback.getFeedbackType() + ",status=" + feedback.getStatus()
                            + ",replied=" + (feedback.getReply() != null && !feedback.getReply().isBlank())
                            + ",contentLength="
                            + (feedback.getContent() == null ? 0 : feedback.getContent().length()));
            return null;
        });
    }

    /**
     * 批次2 消费者撤回反馈：仅本人、仅 PENDING（未被处理）可撤回；
     * 已回复（HANDLED）不可撤回。撤回落 WITHDRAWN 终态 + 审计，不物理删原文。
     */
    @Transactional
    public UserFeedbackDto withdrawMine(Long userId, Long feedbackId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (feedbackId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "feedbackId required");
        }
        return runWithFeedbackLock(feedbackId, () -> {
            UserFeedback item = repository.findByIdForUpdate(feedbackId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "反馈不存在"));
            if (!userId.equals(item.getUserId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权撤回他人的反馈");
            }
            if ("WITHDRAWN".equals(item.getStatus())) {
                return toDtoWithMessages(item, true);
            }
            if (!"PENDING".equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "反馈已被处理，不可撤回（当前 " + item.getStatus() + "）");
            }
            item.setStatus("WITHDRAWN");
            UserFeedback saved = repository.save(item);
            auditService.appendLog(userId, "USER_FEEDBACK_WITHDRAW", "USER_FEEDBACK",
                    String.valueOf(feedbackId), "type=" + item.getFeedbackType());
            return toDtoWithMessages(saved, true);
        });
    }

    /**
     * 消费者处理满意度评价（V625 satisfaction_* 列此前只有实体字段、无端点，
     * 小程序评价入口恒 404）：仅本人、仅已回复（HANDLED/REPLIED）、只评一次；
     * 同分同评重放幂等返回，改分拒绝（与小程序「一次提交后只读」同口径）。
     */
    @Transactional
    public UserFeedbackDto rateMine(Long userId, Long feedbackId, Integer rating, String comment) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (feedbackId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "feedbackId required");
        }
        if (rating == null || rating < 1 || rating > 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "满意度评分须为 1-5");
        }
        String text = comment == null ? null : comment.trim();
        if (text != null && text.isEmpty()) {
            text = null;
        }
        if (text != null && text.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评价内容不能超过 500 字");
        }
        final String finalText = text;
        return runWithFeedbackLock(feedbackId, () -> {
            UserFeedback item = repository.findByIdForUpdate(feedbackId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "反馈不存在"));
            if (!userId.equals(item.getUserId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权评价他人的反馈");
            }
            if (!"HANDLED".equals(item.getStatus()) && !"REPLIED".equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "反馈尚未回复，暂不能评价");
            }
            if (item.getSatisfactionRating() != null) {
                if (item.getSatisfactionRating().equals(rating)
                        && java.util.Objects.equals(item.getSatisfactionComment(), finalText)) {
                    return toDtoWithMessages(item, true);
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该反馈已评价，不能修改");
            }
            item.setSatisfactionRating(rating);
            item.setSatisfactionComment(finalText);
            item.setSatisfactionRatedAt(Instant.now());
            UserFeedback saved = repository.save(item);
            auditService.appendLog(userId, "USER_FEEDBACK_RATING", "USER_FEEDBACK",
                    String.valueOf(feedbackId), "satisfactionRating=" + rating);
            return toDtoWithMessages(saved, true);
        });
    }

    /**
     * 消费者追问（2026-12-30 残留闭环）：运营回复后此前只能评价、不能继续问，
     * 问题没解决只能新开一条反馈丢上下文。仅本人、仅已回复（HANDLED/REPLIED）
     * 可追问：追加 USER 消息（与运营回复同一消息串），状态回 PENDING 重新进
     * 待处理队列并按类型重置 SLA，handledAt 清空（旧处理时间不冒充本轮进度）；
     * reply 列保留最新运营回复兼容展示。已撤回/已关闭/未知状态拒绝（fail-closed），
     * 待处理时补充请等回复后再追问，避免消息串与状态机分叉。满意度评价保留，
     * 追问后不可重复评价（rateMine 只评一次口径不变）。
     */
    @Transactional
    public UserFeedbackDto followUpMine(Long userId, Long feedbackId, String content) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (feedbackId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "feedbackId required");
        }
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "追问内容不能为空");
        }
        if (text.length() > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "追问内容不能超过 1000 字");
        }
        return runWithFeedbackLock(feedbackId, () -> {
            UserFeedback item = repository.findByIdForUpdate(feedbackId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "反馈不存在"));
            if (!userId.equals(item.getUserId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权追问他人的反馈");
            }
            if (!"HANDLED".equals(item.getStatus()) && !"REPLIED".equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "PENDING".equals(item.getStatus())
                                ? "反馈待处理中，客服回复后可继续追问"
                                : "该反馈当前状态不可追问（当前 " + item.getStatus() + "）");
            }
            if (feedbackMessageRepository == null) {
                // 消息仓未注入时追问无处落库，宁可明确失败也不假报已提交
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "追问服务暂不可用，请稍后重试");
            }
            // 历史反馈只有 reply 列、无消息行：追问前先回填旧回复（同 doReply 口径），
            // 否则消息串非空后旧回复在消费者/运营页消失。
            if (item.getReply() != null && !item.getReply().isBlank()
                    && feedbackMessageRepository.findByFeedbackIdOrderByCreatedAtAsc(feedbackId).isEmpty()) {
                UserFeedbackMessage legacy = new UserFeedbackMessage();
                legacy.setFeedbackId(feedbackId);
                legacy.setAuthorType("PLATFORM");
                legacy.setAuthorId(item.getHandlerId());
                legacy.setBody(item.getReply());
                feedbackMessageRepository.save(legacy);
            }
            UserFeedbackMessage message = new UserFeedbackMessage();
            message.setFeedbackId(feedbackId);
            message.setAuthorType("USER");
            message.setAuthorId(userId);
            message.setBody(text);
            feedbackMessageRepository.save(message);
            String fromStatus = item.getStatus();
            item.setStatus("PENDING");
            item.setSlaDueAt(Instant.now().plus(
                    CustomerServicePolicy.feedbackSlaHours(item.getFeedbackType()),
                    java.time.temporal.ChronoUnit.HOURS));
            item.setHandledAt(null);
            UserFeedback saved = repository.save(item);
            // updateById 忽略 null 列，handled_at 清列须 wrapper 显式 set(null)
            repository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<UserFeedback>lambdaUpdate()
                    .eq(UserFeedback::getFeedbackId, feedbackId)
                    .set(UserFeedback::getHandledAt, null));
            auditService.appendLog(userId, "USER_FEEDBACK_FOLLOW_UP", "USER_FEEDBACK",
                    String.valueOf(feedbackId),
                    "type=" + saved.getFeedbackType() + ",from=" + fromStatus
                            + ",to=PENDING,contentLength=" + text.length()
                            + ",messageId=" + message.getMessageId());
            return toDtoWithMessages(saved, true);
        });
    }

    static String feedbackLockKey(Long feedbackId) {
        return "feedback:" + feedbackId;
    }

    private <T> T runWithFeedbackLock(Long feedbackId, java.util.function.Supplier<T> action) {
        String key = feedbackLockKey(feedbackId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "用户反馈处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    /**
     * includeContact=true 为消费者本人视图（联系方式原文、会话 ID 本人可见）；
     * false 为运营视图：联系方式只下发脱敏值（此前恒 null，运营页恒显「未留」，
     * 分不清真未留还是被扣下；脱敏值同时避开历史 XSS 样例原文进浏览器），
     * sessionId 原始会话标识运营页无展示必要，不下发。
     */
    private UserFeedbackDto toDto(UserFeedback f, boolean includeContact) {
        return toDto(f, includeContact, List.of());
    }

    private UserFeedbackDto toDto(UserFeedback f, boolean includeContact,
                                  List<UserFeedbackDto.FeedbackMessageDto> messages) {
        boolean overdue = "PENDING".equals(f.getStatus()) && f.getSlaDueAt() != null
                && Instant.now().isAfter(f.getSlaDueAt());
        return new UserFeedbackDto(
                f.getFeedbackId(),
                f.getUserId(),
                f.getFeedbackType(),
                f.getContent(),
                includeContact ? sanitizeContactInfo(f.getContactInfo())
                        : maskContactInfo(f.getContactInfo()),
                f.getDeviceId(),
                includeContact ? f.getSessionId() : null,
                f.getRating(),
                f.getStatus(),
                f.getHandlerId(),
                f.getReply(),
                f.getHandledAt(),
                f.getCreatedAt(),
                f.getTriageCategory(),
                f.getSlaDueAt(),
                overdue,
                messages == null ? List.of() : messages,
                f.getSatisfactionRating(),
                f.getSatisfactionComment()
        );
    }

    /** 单条视图带消息串（回复/撤回/评价回包、幂等重放）。 */
    private UserFeedbackDto toDtoWithMessages(UserFeedback f, boolean includeContact) {
        return toDto(f, includeContact,
                messagesByFeedbackId(List.of(f)).getOrDefault(f.getFeedbackId(), List.of()));
    }

    /** 批量取追加式消息串并按反馈分组；消息仓未注入（手工构造单测）时回空串不炸。 */
    private java.util.Map<Long, List<UserFeedbackDto.FeedbackMessageDto>> messagesByFeedbackId(
            List<UserFeedback> rows) {
        if (feedbackMessageRepository == null || rows == null || rows.isEmpty()) {
            return java.util.Map.of();
        }
        List<Long> ids = rows.stream().map(UserFeedback::getFeedbackId)
                .filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return java.util.Map.of();
        }
        var grouped = new java.util.HashMap<Long, List<UserFeedbackDto.FeedbackMessageDto>>();
        for (UserFeedbackMessage m : feedbackMessageRepository.findByFeedbackIdsOrderByCreatedAtAsc(ids)) {
            grouped.computeIfAbsent(m.getFeedbackId(), k -> new java.util.ArrayList<>())
                    .add(new UserFeedbackDto.FeedbackMessageDto(
                            m.getMessageId(), m.getAuthorType(), m.getBody(), m.getCreatedAt()));
        }
        return grouped;
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 运营视图联系方式脱敏（与前端 maskFeedbackContact 同口径、幂等）：
     * 11 位手机号前 3 后 4；邮箱保留域名；其余账号只留首尾各 1 字、短值整抹。
     * 先过 sanitizeContactInfo，脚本样例直接 null 不下发。
     */
    static String maskContactInfo(String value) {
        String v = sanitizeContactInfo(value);
        if (v == null) {
            return null;
        }
        // 🔴 幂等只认本函数产出的确切掩码形态（138****8000 / z****@域名 / w****3 / ****）。
        // 原先「含 * 即原样返回」可被绕过：用户把联系方式填成 13800138000* 或
        // zhangsan*@example.com，运营视图就拿到完整手机号/邮箱。非确切掩码先剥 * 再脱敏。
        if (v.matches("1\\d{2}\\*{4}\\d{4}")
                || v.matches(".\\*{4}@[^@\\s]+")
                || v.matches(".\\*{4}.")
                || "****".equals(v)) {
            return v;
        }
        v = v.replace("*", "");
        if (v.isBlank()) {
            return "****";
        }
        String digits = v.replaceAll("[\\s-]", "").replaceFirst("^\\+?86(?=1\\d{10}$)", "");
        if (digits.matches("1\\d{10}")) {
            return digits.substring(0, 3) + "****" + digits.substring(7);
        }
        int at = v.indexOf('@');
        if (at > 0 && at < v.length() - 1 && !v.contains(" ")) {
            return v.substring(0, 1) + "****@" + v.substring(at + 1);
        }
        if (v.length() <= 4) {
            return "****";
        }
        return v.substring(0, 1) + "****" + v.substring(v.length() - 1);
    }

    /** 拒绝明显脚本/事件载荷，避免入库与回传（OBS-020）。 */
    private static String sanitizeContactInfo(String value) {
        String v = blankToNull(value);
        if (v == null) {
            return null;
        }
        String lower = v.toLowerCase(Locale.ROOT);
        if (lower.contains("<") || lower.contains(">")
                || lower.contains("javascript:")
                || lower.contains("onerror")
                || lower.contains("onload")
                || lower.contains("<script")) {
            return null;
        }
        return v;
    }
}

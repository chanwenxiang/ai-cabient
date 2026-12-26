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
        UserFeedback row = new UserFeedback();
        row.setUserId(userId);
        row.setFeedbackType(type);
        row.setContent(content);
        row.setContactInfo(sanitizeContactInfo(body.contactInfo()));
        row.setDeviceId(blankToNull(body.deviceId()));
        row.setSessionId(blankToNull(body.sessionId()));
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
        return toDto(repository.save(row), true);
    }

    @Transactional(readOnly = true)
    public List<UserFeedbackDto> listMine(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        return repository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(f -> toDto(f, true))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<UserFeedbackDto> list(Long operatorId, String status) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_FEEDBACK, PERM_OPS_FEEDBACK_REPLY);
        List<UserFeedback> rows = status == null || status.isBlank()
                ? repository.findAllOrderByCreatedAtDesc()
                : repository.findByStatusOrderByCreatedAtDesc(status.trim().toUpperCase());
        // 运营列表不回传 contactInfo，避免历史 XSS 样例进入浏览器
        return rows.stream().map(f -> toDto(f, false)).toList();
    }

    @Transactional(readOnly = true)
    public PageResult<UserFeedbackDto> listPage(Long operatorId, String status, int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_FEEDBACK, PERM_OPS_FEEDBACK_REPLY);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        String statusFilter = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        Page<UserFeedback> result = repository.search(statusFilter, p, s);
        List<UserFeedbackDto> items = result.getRecords().stream().map(f -> toDto(f, false)).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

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
        // 批次2：已撤回反馈不可再回复（此前 reply 无状态守卫，撤回后仍会被处理）
        if ("WITHDRAWN".equals(item.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该反馈已由用户撤回，不可回复");
        }
        // V625 追加式消息：每条回复落一行不覆盖历史；reply 列保留最新一条兼容既有展示。
        Long messageId = null;
        if (feedbackMessageRepository != null) {
            UserFeedbackMessage message = new UserFeedbackMessage();
            message.setFeedbackId(feedbackId);
            message.setAuthorType("PLATFORM");
            message.setAuthorId(operatorId);
            message.setBody(reply);
            feedbackMessageRepository.save(message);
            messageId = message.getMessageId();
        }
        item.setReply(reply);
        item.setHandlerId(operatorId);
        item.setStatus("HANDLED");
        item.setHandledAt(Instant.now());
        UserFeedback saved = repository.save(item);
        if (notificationService != null && saved.getUserId() != null) {
            try {
                notificationService.notifyConsumerDirectInApp(saved.getUserId(),
                        "feedback_reply", "反馈回复", reply, "FEEDBACK",
                        String.valueOf(feedbackId),
                        "feedback-reply:" + feedbackId + ":"
                                + (messageId == null ? saved.getHandledAt() : messageId));
            } catch (RuntimeException ignored) {
                // 通知失败不阻断回复落库（消息已追加，站内可查）
            }
        }
        return toDto(saved, false);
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
                return toDto(item, true);
            }
            if (!"PENDING".equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "反馈已被处理，不可撤回（当前 " + item.getStatus() + "）");
            }
            item.setStatus("WITHDRAWN");
            UserFeedback saved = repository.save(item);
            auditService.appendLog(userId, "USER_FEEDBACK_WITHDRAW", "USER_FEEDBACK",
                    String.valueOf(feedbackId), "type=" + item.getFeedbackType());
            return toDto(saved, true);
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

    private UserFeedbackDto toDto(UserFeedback f, boolean includeContact) {
        return new UserFeedbackDto(
                f.getFeedbackId(),
                f.getUserId(),
                f.getFeedbackType(),
                f.getContent(),
                includeContact ? sanitizeContactInfo(f.getContactInfo()) : null,
                f.getDeviceId(),
                f.getSessionId(),
                f.getRating(),
                f.getStatus(),
                f.getHandlerId(),
                f.getReply(),
                f.getHandledAt(),
                f.getCreatedAt()
        );
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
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

package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.SystemConfigChangeRequestMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 危险配置双人复核（V620 路B）：申请人提交后不生效，另一管理员批准才生效，申请人不能自批
 * （服务层校验 + Mapper CAS 条件 + DB CHECK 三重）。批准与生效同事务：生效失败则审结回滚，
 * 单子仍 PENDING 可重试，不会出现「已批准但没生效」。
 *
 * <p>V639 太严放宽（单超管场景双人复核成死锁）：申请人可撤回自己单；提交前可查
 * 「无可用复核人」预警；无可用复核人时超管本人可破窗——TOTP 二次确认 + 原因必填 +
 * 强审计 + 告警通知 + 1 小时延迟生效（窗口内可撤回），到期由
 * {@link ConfigBreakGlassScheduler} 扫描生效。破窗不是自批：有可用复核人时一律拒绝破窗，
 * 必须走双人复核。</p>
 */
@Service
public class SystemConfigChangeReviewService {

    private static final Logger log = LoggerFactory.getLogger(SystemConfigChangeReviewService.class);

    /** 破窗延迟生效时长：给事后通知与撤回留窗口。 */
    public static final Duration BREAK_GLASS_DELAY = Duration.ofHours(1);

    private final SystemConfigChangeRequestMapper repository;
    private final SystemConfigService systemConfigService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;

    /** 以下 setter 注入，存量构造器不变；未注入时对应能力 fail-closed。 */
    private OpsPermissionMapper permissionRepository;
    private OpsTwoFactorService twoFactorService;
    private OpsAlertDispatcher alertDispatcher;
    private SystemConfigChangeReviewService self;

    public SystemConfigChangeReviewService(SystemConfigChangeRequestMapper repository,
                                           SystemConfigService systemConfigService,
                                           PermissionService permissionService,
                                           AdminAuditService auditService) {
        this.repository = repository;
        this.systemConfigService = systemConfigService;
        this.permissionService = permissionService;
        this.auditService = auditService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPermissionRepository(OpsPermissionMapper permissionRepository) {
        this.permissionRepository = permissionRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTwoFactorService(OpsTwoFactorService twoFactorService) {
        this.twoFactorService = twoFactorService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAlertDispatcher(OpsAlertDispatcher alertDispatcher) {
        this.alertDispatcher = alertDispatcher;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSelf(@Lazy SystemConfigChangeReviewService self) {
        this.self = self;
    }

    /** 待复核列表（脱敏展示 old/new；超期 PENDING 不展示，破窗待生效单恒展示以便撤回）。 */
    @Transactional(readOnly = true)
    public List<ChangeRequestView> listPending(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:config:list");
        Instant now = Instant.now();
        return repository.findPending(200).stream()
                .filter(req -> "BREAK_GLASS_PENDING".equals(req.getStatus())
                        || !SystemConfigService.isChangeRequestExpired(req, now))
                .map(SystemConfigChangeReviewService::toView).toList();
    }

    /**
     * 提交时预警：当前账号提交危险配置后，是否存在「另一名」可用复核人。
     * 可用 = ACTIVE 账号持 ops:config:edit（含 ops:config:* / ops:* / ops:admin），且非本人。
     */
    @Transactional(readOnly = true)
    public ReviewerAvailability reviewerAvailability(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, "ops:config:list", "ops:config:edit");
        Set<Long> reviewers = availableReviewers(operatorId);
        boolean has = !reviewers.isEmpty();
        return new ReviewerAvailability(has, reviewers.size(), has ? null
                : "当前无可用复核人：危险配置提交后将无人可批准（申请人不能自批）。"
                        + "请先为另一管理员授予 ops:config:edit，或由超级管理员在待复核区走破窗"
                        + "（TOTP 二次确认 + 1 小时延迟生效，可撤回）。");
    }

    private Set<Long> availableReviewers(Long requesterId) {
        Set<Long> out = new LinkedHashSet<>();
        if (permissionRepository == null) {
            return out;
        }
        for (String code : List.of("ops:config:edit", "ops:config:*", "ops:*", "ops:admin")) {
            List<Long> ids = permissionRepository.findUserIdsByPermCode(code);
            if (ids != null) {
                out.addAll(ids);
            }
        }
        out.remove(requesterId);
        out.remove(null);
        return out;
    }

    @Transactional
    public ChangeRequestView approve(Long reviewerId, long requestId, String note) {
        permissionService.requirePermission(reviewerId, "ops:config:edit");
        SystemConfigChangeRequest req = requirePending(requestId);
        requireNotSelf(req, reviewerId);
        // 时效（落码自审 B 路 P1）：超期批准拒绝生效，申请人须按当前值重新提交；
        // 单子仍 PENDING，可由复核人驳回清理，或在同键新提交时被置 EXPIRED。
        if (SystemConfigService.isChangeRequestExpired(req, Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "复核单已超期（时效 " + SystemConfigService.CHANGE_REQUEST_TTL.toHours()
                            + " 小时），不得批准生效，请驳回后重新提交");
        }
        int updated = repository.casReview(requestId, "APPROVED", reviewerId, note, Instant.now());
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "复核单已被处理或申请人不能自批");
        }
        // 验旧值在同键锁内完成（applyApproved* 的 expectedOldValue）：当前值已被改动则
        // 抛 409 且本事务回滚，审结不落库、单子仍 PENDING，陈旧批准不覆盖新配置。
        if ("DELETE".equals(req.getAction())) {
            systemConfigService.applyApprovedDelete(
                    req.getConfigKey(), reviewerId, req.getOldValue());
        } else {
            systemConfigService.applyApprovedChange(
                    req.getConfigKey(), req.getNewValue(), req.getDescription(), reviewerId,
                    req.getOldValue());
        }
        auditService.appendLog(reviewerId, "CONFIG_CHANGE_APPROVED",
                SystemConfigService.CONFIG_AUDIT_TARGET_TYPE, req.getConfigKey(),
                "批准危险配置变更 requestId=" + requestId + " 申请人=" + req.getRequesterId());
        req.setStatus("APPROVED");
        req.setReviewerId(reviewerId);
        return toView(req);
    }

    @Transactional
    public ChangeRequestView reject(Long reviewerId, long requestId, String note) {
        permissionService.requirePermission(reviewerId, "ops:config:edit");
        SystemConfigChangeRequest req = requirePending(requestId);
        requireNotSelf(req, reviewerId);
        int updated = repository.casReview(requestId, "REJECTED", reviewerId, note, Instant.now());
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "复核单已被处理或申请人不能自批");
        }
        auditService.appendLog(reviewerId, "CONFIG_CHANGE_REJECTED",
                SystemConfigService.CONFIG_AUDIT_TARGET_TYPE, req.getConfigKey(),
                "驳回危险配置变更 requestId=" + requestId + " 申请人=" + req.getRequesterId());
        req.setStatus("REJECTED");
        req.setReviewerId(reviewerId);
        return toView(req);
    }

    /** 申请人撤回自己单（PENDING 或破窗延迟窗口内）；他人单不可撤，审结后不可撤。 */
    @Transactional
    public ChangeRequestView withdraw(Long operatorId, long requestId) {
        permissionService.requireAnyPermission(operatorId, "ops:config:edit", "ops:config:delete");
        SystemConfigChangeRequest req = repository.findById(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "复核单不存在"));
        if (!operatorId.equals(req.getRequesterId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能撤回自己提交的复核单");
        }
        boolean breakGlassPending = "BREAK_GLASS_PENDING".equals(req.getStatus());
        if (!breakGlassPending && !"PENDING".equals(req.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "复核单已处理：" + req.getStatus());
        }
        int updated = repository.casWithdraw(requestId, operatorId, Instant.now());
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "复核单已被处理，不能撤回");
        }
        auditService.appendLog(operatorId,
                breakGlassPending ? "CONFIG_BREAK_GLASS_REVOKED" : "CONFIG_CHANGE_WITHDRAWN",
                SystemConfigService.CONFIG_AUDIT_TARGET_TYPE, req.getConfigKey(),
                (breakGlassPending ? "撤回破窗待生效变更" : "撤回危险配置变更")
                        + " requestId=" + requestId);
        if (breakGlassPending) {
            notifyAlert("CONFIG_BREAK_GLASS_REVOKED", "危险配置破窗已撤回",
                    "配置 " + req.getConfigKey() + " 的破窗变更（requestId=" + requestId
                            + "）已由申请人 " + operatorId + " 在延迟窗口内撤回，不会生效。");
        }
        req.setStatus("WITHDRAWN");
        return toView(req);
    }

    /**
     * 超管单人破窗：仅申请人本人 + 超管（ops:admin）+ 无可用复核人 + TOTP + 原因，
     * 转入 1 小时延迟生效（可撤回），不立即改配置。
     */
    @Transactional
    public ChangeRequestView breakGlass(Long operatorId, long requestId, String totpCode, String reason) {
        permissionService.requirePermission(operatorId, "ops:config:edit");
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "破窗原因必填");
        }
        if (trimmedReason.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "破窗原因不能超过 512 字");
        }
        SystemConfigChangeRequest req = requirePending(requestId);
        if (!operatorId.equals(req.getRequesterId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "破窗仅限申请人本人操作；他人变更请走双人复核批准");
        }
        if (!permissionService.hasPermission(operatorId, "ops:admin")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "破窗仅限超级管理员");
        }
        if (SystemConfigService.isChangeRequestExpired(req, Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "复核单已超期，不得破窗生效，请撤回后重新提交");
        }
        if (permissionRepository == null || twoFactorService == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "破窗校验组件未就绪，拒绝破窗");
        }
        if (!availableReviewers(operatorId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前有可用复核人，破窗不开放：请由另一管理员走双人复核批准");
        }
        // TOTP 最后验：前置校验失败不消费动态码
        twoFactorService.verifyStepUpTotp(operatorId, totpCode);
        Instant effectiveAt = Instant.now().plus(BREAK_GLASS_DELAY);
        int updated = repository.casBreakGlass(requestId, operatorId, trimmedReason, effectiveAt);
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "复核单已被处理，不能破窗");
        }
        auditService.appendLog(operatorId, "CONFIG_BREAK_GLASS_REQUESTED",
                SystemConfigService.CONFIG_AUDIT_TARGET_TYPE, req.getConfigKey(),
                "超管破窗危险配置变更 requestId=" + requestId + " 延迟生效至=" + effectiveAt
                        + " 原因=" + trimmedReason);
        notifyAlert("CONFIG_BREAK_GLASS_REQUESTED", "危险配置破窗待生效（1 小时后）",
                "超级管理员 " + operatorId + " 对配置 " + req.getConfigKey()
                        + " 发起破窗变更（requestId=" + requestId + "），将于 " + effectiveAt
                        + " 生效，窗口内可撤回。原因：" + trimmedReason);
        req.setStatus("BREAK_GLASS_PENDING");
        req.setBreakGlass(true);
        req.setBreakGlassReason(trimmedReason);
        req.setEffectiveAt(effectiveAt);
        return toView(req);
    }

    /**
     * 破窗到期扫描：逐单独立事务生效，单单失败（旧值已变等）不阻断其余单，
     * 失败单保持 BREAK_GLASS_PENDING 下轮重试，超 72h 时效置 EXPIRED 并告警。
     * 返回本轮实际生效单数。
     */
    public int applyDueBreakGlass() {
        List<SystemConfigChangeRequest> due = repository.findDueBreakGlass(Instant.now(), 100);
        int applied = 0;
        for (SystemConfigChangeRequest req : due) {
            try {
                boolean done = self != null
                        ? self.applyOneBreakGlass(req.getRequestId())
                        : applyOneBreakGlass(req.getRequestId());
                if (done) {
                    applied++;
                }
            } catch (Exception e) {
                log.warn("破窗单生效失败 requestId={} key={} err={}",
                        req.getRequestId(), req.getConfigKey(), e.getMessage());
            }
        }
        return applied;
    }

    @Transactional
    public boolean applyOneBreakGlass(long requestId) {
        SystemConfigChangeRequest req = repository.findById(requestId).orElse(null);
        if (req == null || !"BREAK_GLASS_PENDING".equals(req.getStatus())) {
            return false;
        }
        Instant now = Instant.now();
        if (req.getEffectiveAt() == null || req.getEffectiveAt().isAfter(now)) {
            return false;
        }
        if (SystemConfigService.isChangeRequestExpired(req, now)) {
            if (repository.expireBreakGlassPending(requestId, now) == 0) {
                return false;
            }
            auditService.appendLog(req.getRequesterId(), "CONFIG_BREAK_GLASS_EXPIRED",
                    SystemConfigService.CONFIG_AUDIT_TARGET_TYPE, req.getConfigKey(),
                    "破窗单超期未生效已过期 requestId=" + requestId);
            notifyAlert("CONFIG_BREAK_GLASS_EXPIRED", "危险配置破窗单已过期未生效",
                    "配置 " + req.getConfigKey() + " 的破窗变更（requestId=" + requestId
                            + "）超期未生效，已过期，请重新提交。");
            return false;
        }
        int updated = repository.casApplyBreakGlass(requestId, now);
        if (updated == 0) {
            return false;
        }
        // 与双人批准同源生效路径（验旧值）：失败抛错回滚审结，单子仍待生效可重试
        if ("DELETE".equals(req.getAction())) {
            systemConfigService.applyApprovedDelete(
                    req.getConfigKey(), req.getRequesterId(), req.getOldValue());
        } else {
            systemConfigService.applyApprovedChange(
                    req.getConfigKey(), req.getNewValue(), req.getDescription(),
                    req.getRequesterId(), req.getOldValue());
        }
        auditService.appendLog(req.getRequesterId(), "CONFIG_BREAK_GLASS_APPLIED",
                SystemConfigService.CONFIG_AUDIT_TARGET_TYPE, req.getConfigKey(),
                "破窗危险配置变更已延迟生效 requestId=" + requestId
                        + " 原因=" + req.getBreakGlassReason());
        notifyAlert("CONFIG_BREAK_GLASS_APPLIED", "危险配置破窗已生效",
                "配置 " + req.getConfigKey() + " 的破窗变更（requestId=" + requestId
                        + "）已由超级管理员 " + req.getRequesterId() + " 单人破窗生效。原因："
                        + req.getBreakGlassReason());
        return true;
    }

    private void notifyAlert(String type, String title, String message) {
        if (alertDispatcher != null) {
            alertDispatcher.sendAfterCommit(type, title, message);
        }
    }

    private SystemConfigChangeRequest requirePending(long requestId) {
        SystemConfigChangeRequest req = repository.findById(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "复核单不存在"));
        if (!"PENDING".equals(req.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "复核单已处理：" + req.getStatus());
        }
        return req;
    }

    private static void requireNotSelf(SystemConfigChangeRequest req, Long reviewerId) {
        if (reviewerId != null && reviewerId.equals(req.getRequesterId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "申请人不能批准/驳回自己的配置变更");
        }
    }

    static ChangeRequestView toView(SystemConfigChangeRequest req) {
        return new ChangeRequestView(req.getRequestId(), req.getConfigKey(), req.getAction(),
                SystemConfigService.maskValue(req.getConfigKey(), req.getOldValue()),
                SystemConfigService.maskValue(req.getConfigKey(), req.getNewValue()),
                req.getReason(), req.getPreviewSnapshot(), req.getRequesterId(),
                req.getStatus(), req.getReviewerId(), req.getCreatedAt(), req.getReviewedAt(),
                Boolean.TRUE.equals(req.getBreakGlass()), req.getBreakGlassReason(),
                req.getEffectiveAt());
    }

    public record ChangeRequestView(Long requestId, String configKey, String action,
                                    String oldValue, String newValue, String reason,
                                    String previewSnapshot, Long requesterId, String status,
                                    Long reviewerId, Instant createdAt, Instant reviewedAt,
                                    boolean breakGlass, String breakGlassReason,
                                    Instant effectiveAt) {
    }

    public record ReviewerAvailability(boolean hasAvailableReviewer, int availableReviewerCount,
                                       String warning) {
    }
}

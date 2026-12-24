package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.SystemConfigChangeRequest;
import com.aicabinet.trade.mapper.SystemConfigChangeRequestMapper;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 危险配置双人复核（V620 路B）：申请人提交后不生效，另一管理员批准才生效，申请人不能自批
 * （服务层校验 + Mapper CAS 条件 + DB CHECK 三重）。批准与生效同事务：生效失败则审结回滚，
 * 单子仍 PENDING 可重试，不会出现「已批准但没生效」。
 */
@Service
public class SystemConfigChangeReviewService {

    private final SystemConfigChangeRequestMapper repository;
    private final SystemConfigService systemConfigService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;

    public SystemConfigChangeReviewService(SystemConfigChangeRequestMapper repository,
                                           SystemConfigService systemConfigService,
                                           PermissionService permissionService,
                                           AdminAuditService auditService) {
        this.repository = repository;
        this.systemConfigService = systemConfigService;
        this.permissionService = permissionService;
        this.auditService = auditService;
    }

    /** 待复核列表（脱敏展示 old/new；超期单不展示——批准必被拒，展示只会误导复核人）。 */
    @Transactional(readOnly = true)
    public List<ChangeRequestView> listPending(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:config:list");
        Instant now = Instant.now();
        return repository.findPending(200).stream()
                .filter(req -> !SystemConfigService.isChangeRequestExpired(req, now))
                .map(SystemConfigChangeReviewService::toView).toList();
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
                req.getStatus(), req.getReviewerId(), req.getCreatedAt(), req.getReviewedAt());
    }

    public record ChangeRequestView(Long requestId, String configKey, String action,
                                    String oldValue, String newValue, String reason,
                                    String previewSnapshot, Long requesterId, String status,
                                    Long reviewerId, Instant createdAt, Instant reviewedAt) {
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CsMoneyAction;
import com.aicabinet.trade.mapper.CsMoneyActionMapper;
import com.aicabinet.trade.support.CustomerServicePolicy;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 客服动钱额度守卫（第六轮售后客服）：免单/退款/改单/发券统一入口。
 *
 * <ul>
 *   <li>单笔 &gt; ¥100（{@code cs.money.single_limit_cents}，默认 10000 分）
 *       或单日累计 &gt; ¥1000（{@code cs.money.daily_limit_cents}，默认 100000 分，
 *       Asia/Shanghai 自然日）或责任方 = PLATFORM 且 &gt; ¥30
 *       （{@code cs.money.platform_exempt_max_cents}，默认 3000 分；≤¥30 免审但仍记台账）
 *       → 须走既有审批流
 *       （bizType {@code CS_MONEY_ACTION}，maker-checker，批准人 ≠ 申请人）：
 *       本方法落 PENDING_APPROVAL 台账行 + 发起审批后抛 409（消息带 actionId）；
 *       批准后申请人以相同参数重试，命中 APPROVED 行即消费放行。</li>
 *   <li>额度内放行并预留台账行（RESERVED），执行成功 {@link #markExecuted}，
 *       失败 {@link #release}。运营管理员（ops:admin）不受额度限但仍记台账。</li>
 *   <li>批量发券由调用方按总额一次性 reserve，内层单发跳过守卫防双计。</li>
 *   <li>系统动作（operatorId 为空/系统号）与 0 金额不进守卫、不记台账。</li>
 * </ul>
 *
 * <p>待审批行必须在抛 409 前独立提交（REQUIRES_NEW），否则调用方事务回滚会把
 * 「待审批」一起抹掉，变成无单可批。金额整数分。</p>
 */
@Service
public class CsMoneyGuardService {

    private static final Logger log = LoggerFactory.getLogger(CsMoneyGuardService.class);

    public static final String BIZ_TYPE = "CS_MONEY_ACTION";
    public static final String PERM_MONEY_APPROVE = "ops:dispute:money-approve";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final CsMoneyActionMapper actionRepository;
    private final PermissionService permissionService;
    private final SystemConfigService systemConfigService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;
    /** 经 Spring 代理调用本类 REQUIRES_NEW 方法，避免自调用失效。 */
    private final CsMoneyGuardService self;

    public CsMoneyGuardService(CsMoneyActionMapper actionRepository,
                               PermissionService permissionService,
                               SystemConfigService systemConfigService,
                               ApprovalWorkflowService approvalWorkflowService,
                               DistributedLockService distributedLockService,
                               AdminAuditService auditService,
                               @Lazy CsMoneyGuardService self) {
        this.actionRepository = actionRepository;
        this.permissionService = permissionService;
        this.systemConfigService = systemConfigService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
        this.self = self != null ? self : this;
    }

    public record MoneyIntent(Long operatorId, String actionType, String bizRef,
                              String ticketId, String orderId, long amountCents,
                              String responsibilityParty, String detail) {
    }

    /** 放行凭证：actionId 为空表示未记台账（系统/0 金额），mark/release 均为 no-op。 */
    public record Permit(Long actionId) {
        public static Permit none() {
            return new Permit(null);
        }
    }

    /** 须非 private：reserveInTx 为 public（事务代理覆写），返回类型不可为 private。 */
    public record ReserveOutcome(Permit permit, Long pendingActionId, String pendingReason) {
    }

    /**
     * 动钱前守卫。额度内返回 Permit；超额度落待审批并抛 409
     * （消息含 actionId，批准后以相同参数重试即可放行）。
     */
    public Permit reserve(MoneyIntent intent) {
        if (intent == null || intent.operatorId() == null || intent.operatorId() <= 0
                || intent.amountCents() <= 0) {
            return Permit.none();
        }
        String lockKey = "cs:money:" + intent.operatorId();
        if (!distributedLockService.tryLock(lockKey, 30, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "动钱额度校验繁忙，请稍后重试");
        }
        try {
            ReserveOutcome outcome = self.reserveInTx(intent);
            if (outcome.pendingActionId() != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该动钱操作需审批（" + outcome.pendingReason() + "），已提交审批单 actionId="
                                + outcome.pendingActionId() + "，批准后请以相同参数重试");
            }
            return outcome.permit();
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ReserveOutcome reserveInTx(MoneyIntent intent) {
        // CONCURRENCY: 唯一调用方 reserve() 已在 cs:money:{operatorId} 分布式锁（tryLock 30s/5s）内
        // 调本方法（self 事务代理）；锁内读日累计并插台账串行化，防并发超额度。
        long amount = Math.max(0L, intent.amountCents());
        // 已批准/待审批的同一意图优先：批准后重试消费，待审批重复提交不建新单。
        var open = actionRepository.findOpenByIntent(
                intent.operatorId(), intent.actionType(), intent.bizRef(), amount);
        if (open.isPresent()) {
            CsMoneyAction row = open.get();
            if ("APPROVED".equals(row.getStatus())) {
                row.setStatus("RESERVED");
                actionRepository.save(row);
                log.info("cs money approved action consumed actionId={} operator={} amount={}",
                        row.getActionId(), intent.operatorId(), amount);
                return new ReserveOutcome(new Permit(row.getActionId()), null, null);
            }
            return new ReserveOutcome(null, row.getActionId(), "等待审批");
        }

        boolean admin = isOpsAdmin(intent.operatorId());
        int singleLimit = Math.max(0, systemConfigService.getInt(
                SystemConfigService.CS_MONEY_SINGLE_LIMIT_CENTS,
                CustomerServicePolicy.DEFAULT_SINGLE_LIMIT_CENTS));
        int dailyLimit = Math.max(0, systemConfigService.getInt(
                SystemConfigService.CS_MONEY_DAILY_LIMIT_CENTS,
                CustomerServicePolicy.DEFAULT_DAILY_LIMIT_CENTS));
        long dailyUsed = 0;
        if (!admin) {
            LocalDate today = LocalDate.now(ZONE);
            dailyUsed = actionRepository.sumDailyCents(intent.operatorId(),
                    today.atStartOfDay(ZONE).toInstant(),
                    today.plusDays(1).atStartOfDay(ZONE).toInstant());
        }
        int platformExemptMax = platformExemptMaxCents();
        boolean needApproval = !admin && CustomerServicePolicy.requiresApproval(
                amount, dailyUsed, intent.responsibilityParty(), singleLimit, dailyLimit,
                platformExemptMax);

        CsMoneyAction row = new CsMoneyAction();
        row.setActionType(intent.actionType());
        row.setBizRef(intent.bizRef());
        row.setTicketId(intent.ticketId());
        row.setOrderId(intent.orderId());
        row.setOperatorId(intent.operatorId());
        row.setAmountCents(amount);
        row.setResponsibilityParty(intent.responsibilityParty());
        row.setDetail(intent.detail());
        row.setStatus(needApproval ? "PENDING_APPROVAL" : "RESERVED");
        actionRepository.save(row);

        if (!needApproval) {
            return new ReserveOutcome(new Permit(row.getActionId()), null, null);
        }
        String reason = approvalReason(amount, dailyUsed, intent.responsibilityParty(),
                singleLimit, dailyLimit, platformExemptMax);
        // 既有审批流：定义/节点由 V625 种子；无审批人时 fail-closed 抛错并回滚本行，
        // 绝不降级为自审或静默放行。
        approvalWorkflowService.startRequired(BIZ_TYPE, String.valueOf(row.getActionId()),
                intent.operatorId(),
                "客服动钱审批 " + intent.actionType() + " ¥" + (amount / 100) + "."
                        + String.format("%02d", amount % 100) + "（" + reason + "）");
        auditService.appendLog(intent.operatorId(), "CS_MONEY_APPROVAL_SUBMIT", "CS_MONEY_ACTION",
                String.valueOf(row.getActionId()),
                "type=" + intent.actionType() + "; amountCents=" + amount
                        + "; responsibility=" + intent.responsibilityParty() + "; " + reason);
        return new ReserveOutcome(null, row.getActionId(), reason);
    }

    /** 平台担责小额免审上限（分）：配置缺失/非法回落默认 ¥30，不放大免审面。 */
    private int platformExemptMaxCents() {
        int value = systemConfigService.getInt(
                CustomerServicePolicy.KEY_PLATFORM_EXEMPT_MAX_CENTS,
                CustomerServicePolicy.DEFAULT_PLATFORM_EXEMPT_MAX_CENTS);
        return value > 0 ? value : CustomerServicePolicy.DEFAULT_PLATFORM_EXEMPT_MAX_CENTS;
    }

    private static String approvalReason(long amount, long dailyUsed, String responsibilityParty,
                                         int singleLimit, int dailyLimit, int platformExemptMax) {
        if (responsibilityParty != null && "PLATFORM".equalsIgnoreCase(responsibilityParty.trim())
                && amount > Math.max(0, platformExemptMax)) {
            return "责任方为平台且超小额免审上限";
        }
        if (amount > singleLimit) {
            return "单笔超额度";
        }
        if (dailyUsed + amount > dailyLimit) {
            return "单日累计超额度";
        }
        return "超额度";
    }

    private boolean isOpsAdmin(Long operatorId) {
        try {
            return permissionService.listPermCodes(operatorId).contains("ops:admin");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 执行成功落台账 EXECUTED；actualAmountCents &gt; 0 时以实际金额修正预留额。
     *
     * <p>高危2 修复：实际金额覆盖预留额前必须按实际金额重校验，防「预留小额、
     * 实际动大额」绕过审批——单笔上限、日累计（日累计已含本行预留额，按
     * 实际金额增量折算：其他行累计 + 实际金额）、责任方 PLATFORM 超小额免审上限复核，
     * 口径与 {@link #reserveInTx} 一致（ops:admin 豁免但仍记台账）。已批准行
     * （approverId 非空，APPROVED 被消费转 RESERVED）仅覆盖预留额以内的实际
     * 金额，超出预留额且超额度部分未批准不得执行；待审批/已驳回/已释放行
     * 不得直接执行。超限先独立事务审计留痕（调用方事务随后回滚也不丢）再抛
     * 409，且不改台账行（状态仍 RESERVED、金额仍为预留额），绝不静默覆盖。
     * actualAmountCents &lt;= 0 表示沿用预留额（如运营退款估算即实际口径），
     * 不触发重校验。金额整数分。</p>
     */
    @Transactional
    public void markExecuted(Permit permit, long actualAmountCents) {
        // CONCURRENCY: Permit 为内存对象仅同请求事务内传递（不落库不跨请求）；台账 RESERVED→EXECUTED
        // 单向推进、EXECUTED 幂等短路；实际额覆盖前 requireActualWithinGuard 同事务重校验。
        if (permit == null || permit.actionId() == null) {
            return;
        }
        actionRepository.findById(permit.actionId()).ifPresent(row -> {
            if ("EXECUTED".equals(row.getStatus())) {
                return;
            }
            if (!"RESERVED".equals(row.getStatus())) {
                rejectExecuted(row, actualAmountCents,
                        "台账状态为 " + row.getStatus() + "，未批准/未预留不得执行");
            }
            if (actualAmountCents > 0) {
                requireActualWithinGuard(row, actualAmountCents);
                row.setAmountCents(actualAmountCents);
            }
            row.setStatus("EXECUTED");
            row.setExecutedAt(Instant.now());
            actionRepository.save(row);
        });
    }

    /** 实际金额覆盖前重校验：已批准覆盖范围内或 ops:admin 豁免时放行，超限拒绝。 */
    private void requireActualWithinGuard(CsMoneyAction row, long actualAmountCents) {
        long reservedCents = Math.max(0L, row.getAmountCents());
        boolean approved = row.getApproverId() != null;
        if (approved && actualAmountCents <= reservedCents) {
            return;
        }
        if (isOpsAdmin(row.getOperatorId())) {
            return;
        }
        int singleLimit = Math.max(0, systemConfigService.getInt(
                SystemConfigService.CS_MONEY_SINGLE_LIMIT_CENTS,
                CustomerServicePolicy.DEFAULT_SINGLE_LIMIT_CENTS));
        int dailyLimit = Math.max(0, systemConfigService.getInt(
                SystemConfigService.CS_MONEY_DAILY_LIMIT_CENTS,
                CustomerServicePolicy.DEFAULT_DAILY_LIMIT_CENTS));
        // 日累计窗口锚定预留日（与 reserve 记账日一致）；sumDailyCents 已含本行
        // 预留额，折算为其他行累计后加实际金额，即按增量校验。
        LocalDate reserveDay = row.getCreatedAt() == null
                ? LocalDate.now(ZONE)
                : LocalDate.ofInstant(row.getCreatedAt(), ZONE);
        long dailyUsed = actionRepository.sumDailyCents(row.getOperatorId(),
                reserveDay.atStartOfDay(ZONE).toInstant(),
                reserveDay.plusDays(1).atStartOfDay(ZONE).toInstant());
        long otherDailyUsed = Math.max(0L, dailyUsed - reservedCents);
        int platformExemptMax = platformExemptMaxCents();
        if (CustomerServicePolicy.requiresApproval(actualAmountCents, otherDailyUsed,
                row.getResponsibilityParty(), singleLimit, dailyLimit, platformExemptMax)) {
            String reason = approvalReason(actualAmountCents, otherDailyUsed,
                    row.getResponsibilityParty(), singleLimit, dailyLimit, platformExemptMax);
            rejectExecuted(row, actualAmountCents,
                    "实际金额超额度且未批准（" + reason + "），预留额=" + reservedCents
                            + " 分，实际额=" + actualAmountCents + " 分");
        }
    }

    /** 拒绝执行：独立事务审计留痕后抛 409，不改台账行。 */
    private void rejectExecuted(CsMoneyAction row, long actualAmountCents, String reason) {
        log.warn("cs money markExecuted rejected actionId={} operator={} reserved={} actual={} {}",
                row.getActionId(), row.getOperatorId(), row.getAmountCents(),
                actualAmountCents, reason);
        auditService.appendLogIndependent(row.getOperatorId(), "CS_MONEY_EXECUTE_REJECTED",
                "CS_MONEY_ACTION", String.valueOf(row.getActionId()),
                "type=" + row.getActionType() + "; status=" + row.getStatus()
                        + "; reservedCents=" + row.getAmountCents()
                        + "; actualCents=" + actualAmountCents
                        + "; responsibility=" + row.getResponsibilityParty()
                        + "; " + reason);
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "客服动钱实际金额未通过额度/审批校验，已拒绝执行 actionId="
                        + row.getActionId() + "：" + reason
                        + "；请按实际金额重新提交审批后重试");
    }

    /** 执行失败释放预留（不占用日累计）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(Permit permit) {
        if (permit == null || permit.actionId() == null) {
            return;
        }
        try {
            actionRepository.findById(permit.actionId()).ifPresent(row -> {
                if ("RESERVED".equals(row.getStatus())) {
                    row.setStatus("RELEASED");
                    actionRepository.save(row);
                }
            });
        } catch (RuntimeException e) {
            log.warn("cs money release failed actionId={} err={}", permit.actionId(), e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<CsMoneyAction> listPendingApprovals(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_MONEY_APPROVE);
        return actionRepository.findPendingApprovals(100);
    }

    /**
     * 批准端点逻辑：批准人须持 ops:dispute:money-approve 且 ≠ 申请人；
     * 走既有审批流 completeApproved（节点待办人校验在流内），实例全批完才置 APPROVED。
     */
    @Transactional
    public CsMoneyAction approve(Long approverId, Long actionId, String remark) {
        // CONCURRENCY: 先经 approvalWorkflowService.completeApproved —— 内部 findByIdForUpdate
        // 对审批实例行锁串行化（同实例并发审批排队）；随后按 instanceStatus 复核再落台账。
        permissionService.requirePermission(approverId, PERM_MONEY_APPROVE);
        CsMoneyAction row = requirePending(actionId);
        requireNotSelf(approverId, row);
        approvalWorkflowService.completeApproved(approverId, BIZ_TYPE,
                String.valueOf(actionId), remark);
        // completeApproved 对无 PENDING 实例静默返回：实例缺失/已驳回/已取消时
        // 不得假装批准成功返回 200，抛 409 让审批人知晓台账仍待处理（2026-12-25 审查）。
        String instanceStatus = approvalWorkflowService
                .instanceStatus(BIZ_TYPE, String.valueOf(actionId)).orElse(null);
        if (!"APPROVED".equals(instanceStatus) && !"PENDING".equals(instanceStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例状态为 " + instanceStatus + "，动钱单未批准：actionId=" + actionId);
        }
        if ("APPROVED".equals(instanceStatus)) {
            row.setStatus("APPROVED");
            row.setApproverId(approverId);
            row.setApprovalRemark(trimToNull(remark));
            row.setDecidedAt(Instant.now());
            actionRepository.save(row);
            auditService.appendLog(approverId, "CS_MONEY_APPROVAL_APPROVE", "CS_MONEY_ACTION",
                    String.valueOf(actionId), "operator=" + row.getOperatorId()
                            + "; amountCents=" + row.getAmountCents());
        }
        return row;
    }

    @Transactional
    public CsMoneyAction reject(Long approverId, Long actionId, String remark) {
        // CONCURRENCY: 同 approve —— completeRejected 内部 findByIdForUpdate 行锁串行化，
        // 再按 instanceStatus 复核落台账；并发第二个驳回/批准按状态校验返回 409。
        permissionService.requirePermission(approverId, PERM_MONEY_APPROVE);
        if (remark == null || remark.trim().length() < 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "驳回审批须填写至少 4 字理由");
        }
        CsMoneyAction row = requirePending(actionId);
        requireNotSelf(approverId, row);
        approvalWorkflowService.completeRejected(approverId, BIZ_TYPE,
                String.valueOf(actionId), remark.trim());
        // 同 approve：实例未真 REJECTED 时不落台账终态，防台账与实例分叉。
        String instanceStatus = approvalWorkflowService
                .instanceStatus(BIZ_TYPE, String.valueOf(actionId)).orElse(null);
        if (!"REJECTED".equals(instanceStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例状态为 " + instanceStatus + "，动钱单未驳回：actionId=" + actionId);
        }
        row.setStatus("REJECTED");
        row.setApproverId(approverId);
        row.setApprovalRemark(remark.trim());
        row.setDecidedAt(Instant.now());
        actionRepository.save(row);
        auditService.appendLog(approverId, "CS_MONEY_APPROVAL_REJECT", "CS_MONEY_ACTION",
                String.valueOf(actionId), "operator=" + row.getOperatorId()
                        + "; amountCents=" + row.getAmountCents() + "; reason=" + remark.trim());
        return row;
    }

    private CsMoneyAction requirePending(Long actionId) {
        CsMoneyAction row = actionRepository.findById(actionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "审批单不存在"));
        if (!"PENDING_APPROVAL".equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批单状态为 " + row.getStatus() + "，不可重复审批");
        }
        return row;
    }

    private static void requireNotSelf(Long approverId, CsMoneyAction row) {
        if (approverId != null && approverId.equals(row.getOperatorId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "申请人不能审批自己的动钱单");
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}

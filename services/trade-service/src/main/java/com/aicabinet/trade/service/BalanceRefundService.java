package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.common.dto.BalanceRefundRequestDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.BalanceRefundAllocation;
import com.aicabinet.trade.domain.BalanceRefundRequest;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.BalanceRefundAllocationMapper;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.util.BizIds;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class BalanceRefundService {

    private static final Logger log = LoggerFactory.getLogger(BalanceRefundService.class);
    private static final String STATUS_PENDING = "PENDING_REVIEW";
    private static final String STATUS_PROCESSING = "PROCESSING";
    private static final String STATUS_REJECTED = "REJECTED";
    private static final String STATUS_REFUNDED = "REFUNDED";
    // AU-137（V393）：切片行级渠道状态——续退判定从「request 表状态推断」改为「切片行权威」
    private static final String SLICE_PROCESSING = "PROCESSING";
    private static final String SLICE_SUCCEEDED = "SUCCEEDED";
    private static final String SLICE_FAILED = "FAILED";
    private static final String STATUS_FAILED = "FAILED";
    /** H63: 渠道切片部分成功时保留进度（已成功切片不回滚），复审可续退剩余部分。 */
    private static final String STATUS_PARTIAL = "PARTIAL";
    /**
     * O6 自动审批的操作人：V221 预置的「系统」账号（user_id=0）。
     * 该账号同时满足 {@code balance_refund_request.reviewer_id} 与
     * {@code admin_audit_log.operator_id} 两处外键（V220/V221）。
     */
    static final long AUTO_REVIEWER_ID = 0L;
    private static final String AUTO_APPROVE_REMARK =
            "系统自动审批（金额在 refund.auto_approve.max_cents 阈值内）";

    private final BalanceRefundRequestMapper requestMapper;
    private final BalanceRefundAllocationMapper allocationMapper;
    private final UserAccountMapper accountMapper;
    private final RechargeOrderMapper rechargeOrderMapper;
    private final PaymentService paymentService;
    private final BalanceLedgerService balanceLedgerService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final ApprovalWorkflowService approvalWorkflowService;
    private final SystemConfigService systemConfigService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效（C05 分阶段事务）。 */
    private final BalanceRefundService self;
    /** 退款成功服务号通知；字段注入避免既有大量构造夹具同步改动。 */
    @Autowired
    private NotificationService notificationService;
    /** 后台列表展示用户/审批人姓名；字段注入避免既有大量构造夹具同步改动。 */
    @Autowired
    private UserInfoMapper userInfoMapper;
    /** V607 储值等级防刷：退款成功后冻结会员权益；字段注入同上，避免改构造器签名。 */
    @Autowired(required = false)
    private MemberService memberService;

    private static final String BIZ_BALANCE_REFUND = "BALANCE_REFUND";

    public BalanceRefundService(BalanceRefundRequestMapper requestMapper,
                                BalanceRefundAllocationMapper allocationMapper,
                                UserAccountMapper accountMapper,
                                RechargeOrderMapper rechargeOrderMapper,
                                PaymentService paymentService,
                                BalanceLedgerService balanceLedgerService,
                                PermissionService permissionService,
                                AdminAuditService auditService,
                                DistributedLockService distributedLockService,
                                ApprovalWorkflowService approvalWorkflowService,
                                SystemConfigService systemConfigService,
                                @Lazy BalanceRefundService self) {
        this.requestMapper = requestMapper;
        this.allocationMapper = allocationMapper;
        this.accountMapper = accountMapper;
        this.rechargeOrderMapper = rechargeOrderMapper;
        this.paymentService = paymentService;
        this.balanceLedgerService = balanceLedgerService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.systemConfigService = systemConfigService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public List<BalanceRefundRequestDto> listMine(Long userId) {
        // 与消费者端 REFUND_LIST_CAP=50 对齐：此前只回 20 条，前端「仅显示最近 50 条」
        // 截断提示永不触发，用户以为看到全部申请。
        return requestMapper.findByUserIdOrderByCreatedAtDesc(userId, 50).stream()
                .map(this::toDto)
                .toList();
    }

    /**
     * 提交余额退款申请。
     * <p>O6：当 {@code refund.auto_approve.max_cents > 0} 且申请金额不超过该阈值时，申请提交后立即由
     * {@link #AUTO_REVIEWER_ID 系统账号}审批并执行原路退款。阈值内申请<b>不创建审批实例</b>——自动审批的
     * 语义就是「按策略免审」，创建实例只会在人工审批台留下无人认领的待办。默认阈值为 0 ⇒ 不自动审批，
     * 行为与接入前逐字节一致（fail-closed）。
     */
    public BalanceRefundRequestDto apply(Long userId, int amountCents, String reason) {
        return apply(userId, amountCents, reason, null);
    }

    /**
     * 提交余额退款申请（V343 幂等版）。
     * <p>同 {@code (userId, idemKey)} 重放：直接返回原单，不再冻结/不再触发审批或渠道。
     * 自动审批（O6）只对<b>新建</b>的申请执行——重放路径在 doApply 内即短路，守卫释放后的
     * 双击/网络重试不会再多退一笔。
     *
     * <p>O6：当 {@code refund.auto_approve.max_cents > 0} 且申请金额不超过该阈值时，申请提交后立即由
     * {@link #AUTO_REVIEWER_ID 系统账号}审批并执行原路退款。阈值内申请<b>不创建审批实例</b>——自动审批的
     * 语义就是「按策略免审」，创建实例只会在人工审批台留下无人认领的待办。默认阈值为 0 ⇒ 不自动审批，
     * 行为与接入前逐字节一致（fail-closed）。
     */
    public BalanceRefundRequestDto apply(Long userId, int amountCents, String reason, String idemKey) {
        boolean auto = withinAutoApproveThreshold(amountCents);
        String key = normalizeIdemKey(idemKey);
        ApplyOutcome outcome = runWithBalanceRefundLock(userId,
                () -> self.doApply(userId, amountCents, reason, auto, key));
        if (outcome.replayed()) {
            // 幂等重放：返回既有单的真实状态，不再走自动审批（资金只动一次）
            return outcome.dto();
        }
        if (!auto) {
            return outcome.dto();
        }
        // 自动审批与申请必须分处两个事务：渠道 HTTP 只能在事务外（C05 三段式）
        return runWithBalanceRefundLock(userId, () -> self.doAutoApprove(outcome.dto()));
    }

    /** 幂等键归一：空白 → null（老客户端不带键 = 行为与接入前一致）；超长 fail-closed。 */
    private static String normalizeIdemKey(String idemKey) {
        if (idemKey == null || idemKey.isBlank()) {
            return null;
        }
        String key = idemKey.trim();
        if (key.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "idemKey 过长（≤64 字符）");
        }
        return key;
    }

    /** O6：申请金额是否落在自动审批阈值内（阈值 ≤ 0 = 关闭，全部转人工）。 */
    private boolean withinAutoApproveThreshold(int amountCents) {
        int threshold = systemConfigService.getInt(
                SystemConfigService.REFUND_AUTO_APPROVE_MAX_CENTS, 0);
        return threshold > 0 && amountCents <= threshold;
    }

    /** doApply 结果：replayed=true 表示幂等重放命中既有单，调用方不得再触发自动审批/审批实例。 */
    public record ApplyOutcome(BalanceRefundRequestDto dto, boolean replayed) {}

    @Transactional
    public ApplyOutcome doApply(Long userId, int amountCents, String reason, boolean auto, String idemKey) {
        // CONCURRENCY: 调用方持 balance-refund 用户锁，账户行 FOR UPDATE，重放与冻结同临界区。
        // 幂等重放必须在 PENDING 守卫**之前**：原单已 REFUNDED/REJECTED 时守卫已放行，
        // 不先查键就会给同一意图再建一单
        if (idemKey != null) {
            BalanceRefundRequest existing = requestMapper.findByUserIdAndIdemKey(userId, idemKey);
            if (existing != null) {
                // 异参重放校验：同键不同金额/原因不是重试而是新意图，静默返回原单会让
                // 调用方以为新金额已受理。金额/归一化原因不一致一律 409。
                if (existing.getAmountCents() != amountCents
                        || !java.util.Objects.equals(trim(existing.getReason()), trim(reason))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "该幂等键已用于金额/原因不同的余额退款申请，请更换请求标识");
                }
                log.info("balance refund replay user={} idemKey={} request={}",
                        userId, idemKey, existing.getRequestNo());
                auditService.appendLog(userId, "BALANCE_REFUND_REPLAY", BIZ_BALANCE_REFUND,
                        String.valueOf(existing.getRequestId()),
                        "幂等重放命中原单 requestNo=" + existing.getRequestNo()
                                + "; amountCents=" + amountCents + "; status=" + existing.getStatus());
                return new ApplyOutcome(toDto(existing), true);
            }
        }
        int minCents = systemConfigService.getBalanceRefundMinCents();
        if (amountCents < minCents) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "退款金额至少 ¥" + String.format("%.2f", minCents / 100.0));
        }
        int maxCents = systemConfigService.getPositiveLimit(SystemConfigService.BALANCE_REFUND_MAX_CENTS, 500_000);
        if (amountCents > maxCents) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单次申请不超过 ¥" + String.format("%.2f", maxCents / 100.0));
        }
        // PROCESSING/PARTIAL 同样占用原路退容量：其切片尚未全部落 refunded_cents，
        // 只拦 PENDING 时第二单可按同一批充值单容量再冻结一笔，审批时才发现可退不足、
        // 冻结被无谓占用到人工驳回；续退补扣也会与第二单冻结互抢可用余额。
        if (requestMapper.countByUserIdAndStatus(userId, STATUS_PENDING) > 0
                || requestMapper.countByUserIdAndStatus(userId, STATUS_PROCESSING) > 0
                || requestMapper.countByUserIdAndStatus(userId, STATUS_PARTIAL) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已有待审核或处理中的退款申请，请等待处理完成");
        }
        UserAccount account = accountMapper.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ACCOUNT_NOT_FOUND));
        int available = Math.max(0, account.getBalanceCents() - Math.max(0, account.getFrozenCents()));
        if (amountCents > available) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "可用余额不足（可用 ¥" + String.format("%.2f", available / 100.0) + "）");
        }
        int refundableChannel = sumRefundableChannelCents(userId);
        if (amountCents > refundableChannel) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "可原路退回的充值不足（最多 ¥" + String.format("%.2f", refundableChannel / 100.0)
                            + "）。运营赠送或已消费对应充值的部分无法原路退回原支付渠道，请联系客服。");
        }

        // 第10轮批次3 P3：冻结键只用不可变业务元素（用户+申请单号），不再含时间戳——
        // 时间戳键每次不同，流水幂等/对账无法按单勾稽。单号先生成再冻结。
        String requestNo = BizIds.nextNumeric();
        account.setFrozenCents(Math.max(0, account.getFrozenCents()) + amountCents);
        accountMapper.save(account);
        balanceLedgerService.recordFreezeOnly(userId, new BalanceLedgerService.BalanceFreezeCommand(
                amountCents, "BALANCE_REFUND_FREEZE", null,
                "BALANCE_REFUND_FREEZE:" + userId + ":" + requestNo,
                "余额退款申请冻结", account.getBalanceCents(), account.getBalanceCents(), null));

        Instant now = Instant.now();
        BalanceRefundRequest req = new BalanceRefundRequest();
        req.setRequestNo(requestNo);
        req.setUserId(userId);
        req.setAmountCents(amountCents);
        req.setStatus(STATUS_PENDING);
        req.setReason(trim(reason));
        req.setIdemKey(idemKey);
        req.setCreatedAt(now);
        req.setUpdatedAt(now);
        requestMapper.insert(req);
        auditService.appendLog(userId, "BALANCE_REFUND_APPLY", BIZ_BALANCE_REFUND,
                String.valueOf(req.getRequestId()),
                "提交余额退款申请 requestNo=" + requestNo + "; amountCents=" + amountCents
                        + "; autoApprove=" + auto);
        if (auto) {
            // O6：阈值内申请免审 ⇒ 不创建审批实例（否则人工审批台会留下无人认领的待办）
            log.info("balance refund applied (auto-approve eligible) user={} amount={} request={}",
                    userId, amountCents, req.getRequestNo());
        } else {
            // 第10轮批次3：带金额发起审批——V636 首节点 min_amount_cents=50001，
            // ≤¥500 直达财务复核单节点、>¥500 双节点（引擎另按当日累计防拆单算
            // effective_amount）。此前不传金额恒按最严双节点，放宽拍板从未生效。
            // startRequired：定义缺失/停用/无节点时整笔回滚（含冻结），不留无人能审、
            // 无超时扫描的冻结悬挂单（start() 静默不建实例）。
            approvalWorkflowService.startRequired(
                    BIZ_BALANCE_REFUND,
                    String.valueOf(req.getRequestId()),
                    userId,
                    "余额退款 " + req.getRequestNo() + " ¥"
                            + String.format(Locale.ROOT, "%.2f", amountCents / 100.0),
                    (long) amountCents);
            log.info("balance refund applied user={} amount={} request={}", userId, amountCents, req.getRequestNo());
        }
        return new ApplyOutcome(toDto(req), false);
    }

    /**
     * O6 自动审批执行体（锁内、事务外）：重查行 → 记录系统审批人 → 复用既有三段式执行退款。
     * <p>若申请已被其它路径处理（非 PENDING），按当前状态原样返回，不重复触达资金。
     * <p>渠道失败时资金已按既有契约冲回（FAILED）或保留进度（PARTIAL）；此处<b>不向上抛</b>——
     * 申请已经落库，把真实状态回给消费者比一个 500 更诚实（人工 {@code review()} 面向有界面可看的运营，
     * 抛错才合适，两者场景不同）。
     */
    public BalanceRefundRequestDto doAutoApprove(BalanceRefundRequestDto applied) {
        BalanceRefundRequest req = requestMapper.selectById(applied.requestId());
        if (req == null) {
            return applied;
        }
        if (!STATUS_PENDING.equals(req.getStatus())) {
            return toDto(req);
        }
        try {
            return toDto(executeApprovedRefund(self.markAutoReviewed(req.getRequestId())));
        } catch (RuntimeException e) {
            log.error("balance refund auto-approve failed request={}", req.getRequestNo(), e);
            BalanceRefundRequest latest = requestMapper.selectById(req.getRequestId());
            return latest == null ? toDto(req) : toDto(latest);
        }
    }

    /** O6 自动审批落账（短事务）：行锁重查 + PENDING 守卫 + 记录系统审批人/备注 + 审计。 */
    @Transactional
    public BalanceRefundRequest markAutoReviewed(long requestId) {
        BalanceRefundRequest req = requirePendingForUpdate(requestId);
        req.setReviewerId(AUTO_REVIEWER_ID);
        req.setReviewRemark(AUTO_APPROVE_REMARK);
        req.setReviewedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        requestMapper.updateById(req);
        auditService.appendLog(AUTO_REVIEWER_ID, "BALANCE_REFUND_AUTO_APPROVE", BIZ_BALANCE_REFUND,
                String.valueOf(req.getRequestId()), "系统自动审批 " + req.getRequestNo());
        return req;
    }

    @Transactional(readOnly = true)
    public PageResult<BalanceRefundRequestDto> listAdmin(Long operatorId, String status, Long userId,
                                                         int page, int size) {
        return listAdmin(operatorId, status, userId, null, page, size);
    }

    /** keyword：申请号/业务单号/用户ID 包含匹配（服务端过滤，跨页一致）；通配符转义。 */
    @Transactional(readOnly = true)
    public PageResult<BalanceRefundRequestDto> listAdmin(Long operatorId, String status, Long userId,
                                                         String keyword, int page, int size) {
        permissionService.requireAnyPermission(operatorId,
                "ops:balance-refund:list", "ops:balance-refund:review", "ops:finance:view");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        LambdaQueryWrapper<BalanceRefundRequest> q = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            q.eq(BalanceRefundRequest::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }
        if (userId != null && userId > 0) {
            q.eq(BalanceRefundRequest::getUserId, userId);
        }
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("CAST(request_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("request_no ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("CAST(user_id AS TEXT) LIKE {0} ESCAPE '\\'", like));
        }
        q.orderByDesc(BalanceRefundRequest::getCreatedAt);
        Page<BalanceRefundRequest> result = requestMapper.selectPage(new Page<>(p + 1L, s), q);
        Map<Long, UserInfo> users = loadUsers(result.getRecords());
        return new PageResult<>(result.getRecords().stream().map(req -> toDto(req, users)).toList(),
                p, s, result.getTotal());
    }

    /**
     * 审核。无外层长事务：拒绝/审批门/资金各为独立短事务，渠道 HTTP 在事务外（C05）。
     * 锁外仅做存在性预查；进入锁后一律以 selectByIdForUpdate 重查行再做状态守卫（C20）。
     */
    public BalanceRefundRequestDto review(Long operatorId, long requestId, boolean approve, String remark) {
        permissionService.requirePermission(operatorId, "ops:balance-refund:review");
        BalanceRefundRequest snapshot = requestMapper.selectById(requestId);
        if (snapshot == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在");
        }
        return runWithBalanceRefundLock(snapshot.getUserId(),
                () -> doReview(operatorId, snapshot, approve, remark));
    }

    private BalanceRefundRequestDto doReview(Long operatorId, BalanceRefundRequest snapshot,
                                             boolean approve, String remark) {
        if (!approve) {
            if (STATUS_PARTIAL.equals(snapshot.getStatus())) {
                // H63: 已有渠道成功切片，驳回会与渠道资金不一致，必须走续退
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "部分成功的退款申请不可驳回，请复审续退剩余切片");
            }
            return self.rejectRefund(operatorId, snapshot.getRequestId(), remark);
        }
        if (STATUS_PARTIAL.equals(snapshot.getStatus())) {
            // H63: 复审续退 —— 审批流此前已通过，直接续跑未成功切片（按本地记录跳过已成功切片）
            return toDto(self.resumePartialRefund(operatorId, snapshot.getRequestId()));
        }
        ApprovalGate gate = self.completeApprovalGate(operatorId, snapshot.getRequestId(), remark);
        if (!gate.fullyApproved()) {
            return toDto(gate.req());
        }
        return toDto(executeApprovedRefund(gate.req()));
    }

    /** 审批门（短事务）：行锁重查 + PENDING 守卫 + 工作流审批完成。 */
    public record ApprovalGate(BalanceRefundRequest req, boolean fullyApproved) {}

    @Transactional
    public ApprovalGate completeApprovalGate(Long operatorId, long requestId, String remark) {
        BalanceRefundRequest req = requirePendingForUpdate(requestId);
        // 无实例 ≠ 已通过：审批定义缺失/禁用时 start() 静默不建实例，若此处也静默，
        // 运营点「通过」会 200 成功但单据永远停在 PENDING_REVIEW（G9-4 §7-B 实测）。
        if (approvalWorkflowService.instanceStatus(
                BIZ_BALANCE_REFUND, String.valueOf(requestId)).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流未发起（审批定义为空或已禁用），无法通过；如需退回冻结资金请走驳回");
        }
        req.setReviewerId(operatorId);
        req.setReviewRemark(trim(remark));
        req.setReviewedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        approvalWorkflowService.completeApproved(
                operatorId, BIZ_BALANCE_REFUND, String.valueOf(req.getRequestId()), trim(remark));
        boolean fullyApproved = approvalWorkflowService.isInstanceApproved(
                BIZ_BALANCE_REFUND, String.valueOf(req.getRequestId()));
        // 审批人/备注/时间必须落库：此前仅 !fullyApproved 时 updateById，终审通过后
        // debitAndMarkProcessing 行锁重查拿到 reviewer=null，列表操作人显「—」、
        // markRefundSuccess 审计也回落系统账号 0，终审人留痕丢失。
        requestMapper.updateById(req);
        if (!fullyApproved) {
            auditService.appendLog(operatorId, "BALANCE_REFUND_APPROVE", BIZ_BALANCE_REFUND,
                    String.valueOf(req.getRequestId()), "初审通过 " + req.getRequestNo());
        }
        return new ApprovalGate(req, fullyApproved);
    }

    /** 驳回（短事务）：行锁重查 + PENDING 守卫 + 释放冻结 + 置 REJECTED。 */
    @Transactional
    public BalanceRefundRequestDto rejectRefund(Long operatorId, long requestId, String remark) {
        BalanceRefundRequest req = requirePendingForUpdate(requestId);
        req.setReviewerId(operatorId);
        req.setReviewRemark(trim(remark));
        req.setReviewedAt(Instant.now());
        req.setUpdatedAt(Instant.now());
        approvalWorkflowService.completeRejected(
                operatorId, BIZ_BALANCE_REFUND, String.valueOf(req.getRequestId()), trim(remark));
        releaseFreeze(req.getUserId(), req.getAmountCents(), req.getRequestNo());
        req.setStatus(STATUS_REJECTED);
        requestMapper.updateById(req);
        auditService.appendLog(operatorId, "BALANCE_REFUND_REJECT", BIZ_BALANCE_REFUND,
                String.valueOf(req.getRequestId()), "驳回 " + req.getRequestNo());
        notifyRejectedAfterCommit(req);
        return toDto(req);
    }

    /**
     * 批次2 消费者撤回退余额申请：仅本人、仅 PENDING_REVIEW 可撤回；
     * 与驳回同构释放冻结并取消待审批实例，落 WITHDRAWN 终态。
     * 已进入渠道处理（PROCESSING/PARTIAL/REFUNDED）不可撤回，防渠道与本地分叉。
     */
    public BalanceRefundRequestDto withdrawMine(Long userId, long requestId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        BalanceRefundRequest snapshot = requestMapper.selectById(requestId);
        if (snapshot == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在");
        }
        if (!userId.equals(snapshot.getUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权撤回他人的退款申请");
        }
        return runWithBalanceRefundLock(userId, () -> self.doWithdrawMine(userId, requestId));
    }

    /** 撤回事务体（持用户锁进入，行锁重查状态）。 */
    @Transactional
    public BalanceRefundRequestDto doWithdrawMine(Long userId, long requestId) {
        BalanceRefundRequest req = requestMapper.selectByIdForUpdate(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        if (!userId.equals(req.getUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权撤回他人的退款申请");
        }
        if ("WITHDRAWN".equals(req.getStatus())) {
            return toDto(req);
        }
        if (!STATUS_PENDING.equals(req.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前状态不可撤回（" + req.getStatus() + "），已进入退款处理请等待结果");
        }
        // 接缝审查（第10轮）：cancelPending 返回 false=审批已 APPROVED，撤回必须拒绝，
        // 否则解冻+WITHDRAWN 与已批准打款分叉（审批侧已声明调用方须拒绝）。
        if (!approvalWorkflowService.cancelPending(userId, BIZ_BALANCE_REFUND,
                String.valueOf(req.getRequestId()), "用户撤回退余额申请")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "退款申请已审批通过，正在处理中，不可撤回");
        }
        releaseFreeze(req.getUserId(), req.getAmountCents(), req.getRequestNo());
        req.setStatus("WITHDRAWN");
        req.setReviewRemark("用户撤回");
        req.setUpdatedAt(Instant.now());
        requestMapper.updateById(req);
        auditService.appendLog(userId, "BALANCE_REFUND_WITHDRAW", BIZ_BALANCE_REFUND,
                String.valueOf(req.getRequestId()), "撤回 " + req.getRequestNo()
                        + " amountCents=" + req.getAmountCents());
        return toDto(req);
    }

    private BalanceRefundRequest requirePendingForUpdate(long requestId) {
        BalanceRefundRequest req = requestMapper.selectByIdForUpdate(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        if (!STATUS_PENDING.equals(req.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可审核");
        }
        return req;
    }

    /**
     * 已批准的原路退款（C05 三段式，任何时刻不出现「渠道成功但本地无账」）：
     * <ol>
     *   <li>事务①：规划切片（稳定 outRefundNo）→ 扣减用户余额 → 落切片与 PROCESSING 状态并提交；</li>
     *   <li>事务外：按切片调渠道退款（稳定单号幂等，重试安全）；</li>
     *   <li>事务②：全部成功 → REFUNDED；任一失败 → 未成功切片扣减冲回并置 FAILED。</li>
     * </ol>
     */
    private BalanceRefundRequest executeApprovedRefund(BalanceRefundRequest req) {
        List<BalanceRefundAllocation> allocations = self.debitAndMarkProcessing(req.getRequestId());
        return runChannelSlices(req, allocations, List.of());
    }

    /**
     * H63: PARTIAL 复审续退 —— 只规划未成功切片（跳过本地已成功记录的充值单），
     * 余额仅补扣未成功部分，随后复用三段式（PROCESSING → 渠道 → REFUNDED/PARTIAL）。
     */
    public BalanceRefundRequest resumePartialRefund(Long operatorId, long requestId) {
        // 2026-12-03：只取此前真正 SUCCEEDED 的切片快照；历史 FAILED 切片已冲回余额，
        // 若未过滤直接传入 doneBefore，续退再失败时会把首轮 FAILED 金额算进 succeededCents
        // （导致本次补扣额 reverseCents 算成 0 吞用户余额，且把历史 FAILED 切片改标成 SUCCEEDED）。
        List<BalanceRefundAllocation> doneBefore = allocationMapper.findByRequestId(requestId).stream()
                .filter(a -> SLICE_SUCCEEDED.equals(a.getStatus()))
                .toList();
        List<BalanceRefundAllocation> resumed = self.debitRemainingAndMarkProcessing(requestId);
        BalanceRefundRequest req = requestMapper.selectById(requestId);
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在");
        }
        if (resumed.isEmpty()) {
            // 2026-12-03：用「无在途切片且 SUCCEEDED 金额合计 >= 申请额」判结案，
            // 不能用 allMatch(SUCCEEDED)——否则含历史 FAILED 切片的续退成功后会永久卡死在 PARTIAL。
            List<BalanceRefundAllocation> current = allocationMapper.findByRequestId(requestId);
            boolean anyProcessing = current.stream().anyMatch(a -> SLICE_PROCESSING.equals(a.getStatus()));
            if (!anyProcessing && isAmountFullySucceeded(req, current)) {
                return self.markRefundSuccess(requestId);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "存在未成功切片但无可续退规划，请人工核对余额退款 " + req.getRequestNo());
        }
        return runChannelSlices(req, resumed, doneBefore);
    }

    /**
     * 渠道切片执行循环（逐片 HTTP，事务外；稳定退款号保证重试幂等）。
     * @param doneBefore 此前批次已成功切片（H63 续退时参与失败冲回计算）
     */
    private BalanceRefundRequest runChannelSlices(BalanceRefundRequest req,
                                                  List<BalanceRefundAllocation> allocations,
                                                  List<BalanceRefundAllocation> doneBefore) {
        List<BalanceRefundAllocation> succeeded = new ArrayList<>();
        List<BalanceRefundAllocation> processing = new ArrayList<>();
        List<BalanceRefundAllocation> unattempted = new ArrayList<>();
        RuntimeException failure = null;
        for (int i = 0; i < allocations.size(); i++) {
            BalanceRefundAllocation alloc = allocations.get(i);
            try {
                PaymentService.ChannelRefundResult result = paymentService.refundRechargeChannelPartial(
                        alloc.getRechargeOrderId(), alloc.getAmountCents(),
                        "余额退款申请 " + req.getRequestNo(), alloc.getOutRefundNo());
                if (result != null && "SUCCESS".equalsIgnoreCase(result.status())) {
                    succeeded.add(alloc);
                } else if (result == null || "PROCESSING".equalsIgnoreCase(result.status())) {
                    // 渠道结果 null = 结果未知，绝不当成功结案（会把未退的钱标 REFUNDED）；
                    // 按在途保持扣款，交查单/对账收口（confirmChannelSliceSuccess/failChannelSlice）。
                    if (result == null) {
                        log.warn("balance refund channel result null, keep slice processing "
                                + "request={} rechargeOrder={} outRefundNo={}",
                                req.getRequestNo(), alloc.getRechargeOrderId(), alloc.getOutRefundNo());
                    }
                    processing.add(alloc);
                } else {
                    failure = new IllegalStateException("渠道退款未确认 status=" + result.status());
                    break;
                }
            } catch (RuntimeException e) {
                // AU-140（2026-10-18 批次 3）：渠道异常 ≠ 渠道未受理——超时/抖动下钱可能已按
                // 稳定 outRefundNo 受理。旧实现一律按失败冲回 + 续退换单重退 ⇒ 双退窗口，
                // 且 WeChatRefundReconciler 不覆盖余额切片号（无对账兜底）。查单三态确认：
                // ACCEPTED ⇒ 按成功推进并补渠道 finalize；PROCESSING ⇒ 保持在途不冲回；
                // NOT_FOUND ⇒ 原失败冲回；UNKNOWN ⇒ 保持扣款，交对账确认，绝不猜失败。
                PaymentService.SliceRefundProbe probe = paymentService.probeChannelRefundAccepted(
                        alloc.getRechargeOrderId(), alloc.getOutRefundNo());
                if (probe == PaymentService.SliceRefundProbe.ACCEPTED) {
                    paymentService.finalizeChannelPartialRefundQuietly(
                            alloc.getRechargeOrderId(), alloc.getAmountCents(), alloc.getOutRefundNo());
                    log.warn("balance refund channel errored but probe=ACCEPTED, count as succeeded "
                            + "request={} rechargeOrder={} outRefundNo={}",
                            req.getRequestNo(), alloc.getRechargeOrderId(), alloc.getOutRefundNo(), e);
                    succeeded.add(alloc);
                    continue;
                }
                if (probe == PaymentService.SliceRefundProbe.PROCESSING) {
                    processing.add(alloc);
                    continue;
                }
                if (probe == PaymentService.SliceRefundProbe.UNKNOWN) {
                    processing.add(alloc);
                    // 2026-12-03：UNKNOWN 提前中断后，排在后面的切片从未发往渠道也无 PaymentOperation，
                    // 必须单独收口标 FAILED 并冲回其扣款，不能留在 PROCESSING 永久悬空。
                    for (int j = i + 1; j < allocations.size(); j++) {
                        unattempted.add(allocations.get(j));
                    }
                    break;
                }
                failure = e;
                log.error("balance refund channel failed request={} rechargeOrder={} outRefundNo={} probe={}",
                        req.getRequestNo(), alloc.getRechargeOrderId(), alloc.getOutRefundNo(), probe, e);
                break;
            }
        }
        if (failure == null) {
            if (!processing.isEmpty()) {
                return unattempted.isEmpty()
                        ? self.markChannelSliceProgress(req.getRequestId(), succeeded)
                        : self.markChannelSliceProgress(req.getRequestId(), succeeded, unattempted);
            }
            return self.markRefundSuccess(req.getRequestId());
        }
        List<BalanceRefundAllocation> allSucceeded = new ArrayList<>(doneBefore);
        allSucceeded.addAll(succeeded);
        self.markRefundFailedAndReverse(req.getRequestId(), allSucceeded, processing, failure);
        // 失败/在途状态已落库（PROCESSING/PARTIAL/FAILED + 仅冲回确定失败额），这里沿用既有契约向上抛错
        throw new IllegalStateException("balance refund approve failed request=" + req.getRequestNo(), failure);
    }

    /** 渠道处理中与成功切片并存：只标成功切片，申请保持 PROCESSING，绝不冲回在途资金。 */
    @Transactional
    public BalanceRefundRequest markChannelSliceProgress(long requestId,
                                                        List<BalanceRefundAllocation> succeeded) {
        return markChannelSliceProgress(requestId, succeeded, List.of());
    }

    /** 渠道处理中与成功切片并存；若有因 UNKNOWN 提前中断而从未发往渠道的尾部切片，只冲回尾部未发切片。 */
    @Transactional
    public BalanceRefundRequest markChannelSliceProgress(long requestId,
                                                        List<BalanceRefundAllocation> succeeded,
                                                        List<BalanceRefundAllocation> unattempted) {
        // CONCURRENCY: 退款申请行 FOR UPDATE 串行化回调/查单，切片状态用 updateStatusIfCurrent 条件更新。
        BalanceRefundRequest req = requestMapper.selectByIdForUpdate(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        for (BalanceRefundAllocation slice : succeeded) {
            allocationMapper.updateStatusIfCurrent(slice.getAllocationId(), SLICE_PROCESSING, SLICE_SUCCEEDED);
        }
        if (unattempted != null && !unattempted.isEmpty()) {
            int reverseUnattempted = 0;
            int reversedCount = 0;
            String firstRef = null;
            for (BalanceRefundAllocation slice : unattempted) {
                if (allocationMapper.updateStatusIfCurrent(
                        slice.getAllocationId(), SLICE_PROCESSING, SLICE_FAILED) > 0) {
                    reverseUnattempted += Math.max(0, slice.getAmountCents());
                    reversedCount++;
                    if (firstRef == null) {
                        firstRef = slice.getOutRefundNo() != null
                                ? slice.getOutRefundNo() : String.valueOf(slice.getAllocationId());
                    }
                }
            }
            if (reverseUnattempted > 0) {
                balanceLedgerService.change(req.getUserId(), reverseUnattempted, "BALANCE_REFUND_REVERSAL",
                        String.valueOf(req.getRequestId()),
                        "BALANCE_REFUND_REVERSAL:" + req.getRequestNo() + ":U:" + firstRef + ":" + reversedCount,
                        "余额退款未发起切片冲回 " + req.getRequestNo());
            }
        }
        List<BalanceRefundAllocation> current = allocationMapper.findByRequestId(requestId);
        boolean anyProcessing = current.stream().anyMatch(a -> SLICE_PROCESSING.equals(a.getStatus()));
        if (!anyProcessing && isAmountFullySucceeded(req, current)) {
            return self.markRefundSuccess(requestId);
        }
        boolean anySucceeded = current.stream().anyMatch(a -> SLICE_SUCCEEDED.equals(a.getStatus()));
        req.setStatus(anyProcessing ? STATUS_PROCESSING : (anySucceeded ? STATUS_PARTIAL : STATUS_FAILED));
        req.setUpdatedAt(Instant.now());
        requestMapper.updateById(req);
        if (anySucceeded) {
            // V607：部分切片已真退回，权益先按实际净充值冻结，不等整单结案
            scheduleBenefitFreeze(req);
        }
        return req;
    }

    private static boolean isAmountFullySucceeded(BalanceRefundRequest req, List<BalanceRefundAllocation> slices) {
        if (req == null || req.getAmountCents() <= 0 || slices == null || slices.isEmpty()) {
            return false;
        }
        int succeededCents = slices.stream()
                .filter(a -> SLICE_SUCCEEDED.equals(a.getStatus()))
                .mapToInt(BalanceRefundAllocation::getAmountCents)
                .sum();
        return succeededCents >= req.getAmountCents();
    }

    public boolean hasChannelSlice(String outRefundNo) {
        return allocationMapper.findByOutRefundNo(outRefundNo).isPresent();
    }

    /** 充值退款查单 SUCCESS 后确认对应余额切片；全部切片成功才结案。 */
    @Transactional
    public BalanceRefundRequest confirmChannelSliceSuccess(String outRefundNo) {
        BalanceRefundAllocation slice = allocationMapper.findByOutRefundNoForUpdate(outRefundNo)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款切片不存在"));
        if (SLICE_SUCCEEDED.equals(slice.getStatus())) {
            return Optional.ofNullable(requestMapper.selectById(slice.getRequestId()))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        }
        if (!SLICE_PROCESSING.equals(slice.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "退款切片当前状态不可确认成功");
        }
        allocationMapper.updateStatusIfCurrent(slice.getAllocationId(), SLICE_PROCESSING, SLICE_SUCCEEDED);
        return markChannelSliceProgress(slice.getRequestId(), List.of());
    }

    /** 充值退款查单 ABNORMAL 后只冲回这一片在途扣减，不影响其它处理中/成功切片。 */
    @Transactional
    public BalanceRefundRequest failChannelSlice(String outRefundNo, String cause) {
        BalanceRefundAllocation slice = allocationMapper.findByOutRefundNoForUpdate(outRefundNo)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款切片不存在"));
        if (!SLICE_PROCESSING.equals(slice.getStatus())) {
            return Optional.ofNullable(requestMapper.selectById(slice.getRequestId()))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        }
        BalanceRefundRequest req = requestMapper.selectByIdForUpdate(slice.getRequestId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        balanceLedgerService.change(req.getUserId(), slice.getAmountCents(), "BALANCE_REFUND_REVERSAL",
                String.valueOf(req.getRequestId()),
                "BALANCE_REFUND_REVERSAL:" + req.getRequestNo() + ":" + outRefundNo,
                "余额退款渠道异常冲回 " + req.getRequestNo());
        allocationMapper.updateStatusIfCurrent(slice.getAllocationId(), SLICE_PROCESSING, SLICE_FAILED);
        List<BalanceRefundAllocation> current = allocationMapper.findByRequestId(req.getRequestId());
        boolean anyProcessing = current.stream().anyMatch(a -> SLICE_PROCESSING.equals(a.getStatus()));
        boolean anySucceeded = current.stream().anyMatch(a -> SLICE_SUCCEEDED.equals(a.getStatus()));
        String nextStatus = anyProcessing ? STATUS_PROCESSING : (anySucceeded ? STATUS_PARTIAL : STATUS_FAILED);
        String failReason = truncateFailReason(
                cause == null || cause.isBlank() ? "渠道退款异常" : cause);
        Instant updatedAt = Instant.now();
        if (requestMapper.failIfProcessing(req.getRequestId(), nextStatus, failReason, updatedAt) == 0) {
            throw new IllegalStateException("退款申请已离开 PROCESSING，拒绝覆盖渠道切片结果 request="
                    + req.getRequestId());
        }
        req.setStatus(nextStatus);
        req.setFailReason(failReason);
        req.setUpdatedAt(updatedAt);
        return req;
    }

    /**
     * H63 续退事务①：重查 PARTIAL 行 → 仅规划未成功切片 → 补扣未成功部分 → 落切片并置 PROCESSING。
     */
    @Transactional
    public List<BalanceRefundAllocation> debitRemainingAndMarkProcessing(long requestId) {
        // CONCURRENCY: 退款申请行 FOR UPDATE 串行化续退轮次，切片序号与补扣键在同一事务生成。
        BalanceRefundRequest req = requestMapper.selectByIdForUpdate(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        if (!STATUS_PARTIAL.equals(req.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可续退");
        }
        List<BalanceRefundAllocation> done = allocationMapper.findByRequestId(requestId);
        // AU-137：只跳过「确认成功」切片的单——旧实现跳过全部已用单且把失败切片计入
        // succeededCents ⇒ 部分成功时 remain=0 + resumed.isEmpty() ⇒ 谎报 REFUNDED；
        // 失败切片（已冲回余额）现在会重新补扣并优先在原充值单上重退（AU-140 查单确认兜底）
        List<BalanceRefundAllocation> succeededSlices = done.stream()
                .filter(a -> SLICE_SUCCEEDED.equals(a.getStatus()))
                .toList();
        Set<String> skipOrderIds = succeededSlices.stream()
                .map(BalanceRefundAllocation::getRechargeOrderId)
                .collect(Collectors.toSet());
        int succeededCents = succeededSlices.stream().mapToInt(BalanceRefundAllocation::getAmountCents).sum();
        int remainCents = Math.max(0, req.getAmountCents() - succeededCents);
        List<BalanceRefundAllocation> allocations =
                planChannelRefunds(req, remainCents, skipOrderIds, done.size());
        if (allocations.isEmpty()) {
            return allocations;
        }
        int resumeRound = done.size();
        debitRemainingBalance(req, remainCents, resumeRound);
        for (BalanceRefundAllocation alloc : allocations) {
            alloc.setStatus(SLICE_PROCESSING);
            allocationMapper.insert(alloc);
        }
        req.setStatus(STATUS_PROCESSING);
        req.setUpdatedAt(Instant.now());
        requestMapper.updateById(req);
        log.info("balance refund resumed request={} remain={} slices={}",
                req.getRequestNo(), remainCents, allocations.size());
        return allocations;
    }

    /**
     * H63 续退补扣：失败冲回时资金已回到余额（未回冻结），故这里直接扣余额。
     * <p>AU-193（2026-10-18 真库实证）：旧实现先手动 {@code setBalanceCents(before-cents)}+save
     * 扣一次、再调 {@link BalanceLedgerService#change} 又以「已被手动扣过」的余额为基数改一次
     * ⇒ 单轮双扣（应 10000→9600 实 9200），且 change 写流水以扣后余额为 balance_after ⇒
     * 流水自洽、资金巡检（余额 vs 最近流水）查不出。修复=删手动扣减，只走 change 的
     * 锁+幂等+余额校验一体语义（余额不足由 change 内 412 兜住）。
     * 注意：首退路径 {@code debitAccountForApprovedRefund} 的「手动扣 + recordFreezeOnly
     * （只记流水不改余额）」是正确写法，勿按本条顺手改。 */
    private void debitRemainingBalance(BalanceRefundRequest req, int cents, int resumeRound) {
        if (cents <= 0) {
            return;
        }
        balanceLedgerService.change(req.getUserId(), -cents, BIZ_BALANCE_REFUND,
                String.valueOf(req.getRequestId()),
                "BALANCE_REFUND_RESUME:" + req.getRequestNo() + ":" + resumeRound,
                "余额退款续退补扣 " + req.getRequestNo());
    }

    /** 事务①：扣减余额 + 落切片与 PROCESSING。 */
    @Transactional
    public List<BalanceRefundAllocation> debitAndMarkProcessing(long requestId) {
        BalanceRefundRequest req = requirePendingForUpdate(requestId);
        List<BalanceRefundAllocation> allocations = allocateChannelRefunds(req);
        if (allocations.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "没有可原路退回的充值单");
        }
        debitAccountForApprovedRefund(req);
        for (BalanceRefundAllocation alloc : allocations) {
            alloc.setStatus(SLICE_PROCESSING);
            allocationMapper.insert(alloc);
        }
        req.setStatus(STATUS_PROCESSING);
        req.setUpdatedAt(Instant.now());
        requestMapper.updateById(req);
        return allocations;
    }

    /** 事务②成功路径：置 REFUNDED 并审计。 */
    @Transactional
    public BalanceRefundRequest markRefundSuccess(long requestId) {
        // CONCURRENCY: 退款申请行 FOR UPDATE，锁内重读终态并串行化切片状态与审计。
        BalanceRefundRequest req = requestMapper.selectByIdForUpdate(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        if (STATUS_REFUNDED.equals(req.getStatus())) {
            notifyRefundFinalized(req);
            scheduleBenefitFreeze(req);
            return req;
        }
        // 状态守卫：只有已扣款在途（PROCESSING）/部分成功（PARTIAL）可结案成功；
        // PENDING/REJECTED/FAILED/WITHDRAWN 直达此处会把未退/已驳回单复活成 REFUNDED。
        if (!STATUS_PROCESSING.equals(req.getStatus())
                && !STATUS_PARTIAL.equals(req.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "退款申请当前状态不可标记成功（" + req.getStatus() + "）");
        }
        // 金额守卫：成功+在途切片合计须覆盖申请额（runChannelSlices 成功切片尚未落
        // SUCCEEDED、以 PROCESSING 计；续退/查单结案时以 SUCCEEDED 计），不足即数据不一致。
        List<BalanceRefundAllocation> slices = allocationMapper.findByRequestId(requestId);
        long coveredCents = slices == null ? 0L : slices.stream()
                .filter(a -> SLICE_SUCCEEDED.equals(a.getStatus())
                        || SLICE_PROCESSING.equals(a.getStatus()))
                .mapToLong(a -> Math.max(0, a.getAmountCents()))
                .sum();
        if (coveredCents < req.getAmountCents()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "退款切片金额不足以结案（切片合计 " + coveredCents
                            + " 分 < 申请 " + req.getAmountCents() + " 分），请人工核对");
        }
        req.setStatus(STATUS_REFUNDED);
        req.setRefundedAt(Instant.now());
        req.setFailReason(null);
        req.setUpdatedAt(Instant.now());
        requestMapper.updateById(req);
        // AU-137 + 2026-12-03：仅把在途 PROCESSING 切片推进为 SUCCEEDED，保留历史 FAILED 切片留痕
        allocationMapper.updateStatusByRequestIdIfCurrent(requestId, SLICE_PROCESSING, SLICE_SUCCEEDED);
        // M01：updateById 忽略 null 列，fail_reason 清列须 wrapper 显式 set(null)
        requestMapper.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<BalanceRefundRequest>lambdaUpdate()
                .eq(BalanceRefundRequest::getRequestId, req.getRequestId())
                .set(BalanceRefundRequest::getFailReason, null));
        auditService.appendLog(req.getReviewerId() == null ? 0L : req.getReviewerId(),
                "BALANCE_REFUND_APPROVE", BIZ_BALANCE_REFUND, String.valueOf(req.getRequestId()),
                "通过并原路退款 " + req.getRequestNo()
                        + " ¥" + String.format("%.2f", req.getAmountCents() / 100.0));
        log.info("balance refund succeeded request={} amount={}", req.getRequestNo(), req.getAmountCents());
        notifyRefundFinalized(req);
        scheduleBenefitFreeze(req);
        return req;
    }

    /**
     * V607：退款（全部或部分切片）成功后冻结会员权益至下周期复核。
     * 必须等本事务提交后再调：冻结按 recharge_order.refunded_cents 聚合净充值，
     * 且冻结失败绝不能把退款事务标 rollback-only（同 notifyRefundFinalized 的 afterCommit 口径）。
     * 无事务时直接执行；异常只记日志，冻结本身幂等，下一次退款/复核扫描可补。
     */
    private void scheduleBenefitFreeze(BalanceRefundRequest req) {
        if (memberService == null || req.getUserId() == null) {
            return;
        }
        Long userId = req.getUserId();
        Runnable action = () -> {
            try {
                memberService.freezeBenefitsAfterBalanceRefund(userId);
            } catch (Exception e) {
                log.warn("benefit freeze after balance refund failed userId={} request={}",
                        userId, req.getRequestNo(), e);
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    action.run();
                                }
                            });
        } else {
            action.run();
        }
    }

    /**
     * 退余额驳回站内信（2026-12-30 残留闭环）：此前只有退款成功通知，驳回后
     * 冻结已释放但消费者无感知。bizType=BALANCE_REFUND、bizId=requestNo
     * （与成功通知同口径，消息中心落充值页定位该笔申请）；金额整数分格式化
     * 不走浮点。通知在驳回事务提交后发，失败不阻断驳回（充值页可见审核说明）。
     */
    private void notifyRejectedAfterCommit(BalanceRefundRequest req) {
        if (notificationService == null || req.getUserId() == null) {
            return;
        }
        Long notifyUserId = req.getUserId();
        String requestNo = req.getRequestNo();
        int amountCents = req.getAmountCents();
        String remark = req.getReviewRemark();
        String amount = "¥" + (amountCents / 100) + "."
                + String.format("%02d", Math.abs(amountCents % 100));
        String body = "您的退余额申请 " + requestNo + "（" + amount + "）已被驳回，冻结金额已释放"
                + (remark == null || remark.isBlank() ? "。" : "：" + remark.trim() + "。");
        Runnable notify = () -> {
            try {
                notificationService.notifyConsumerDirectInApp(notifyUserId,
                        "balance_refund_rejected", "退余额申请已驳回", body,
                        "BALANCE_REFUND", requestNo,
                        "balance-refund-rejected:" + requestNo);
            } catch (RuntimeException e) {
                log.warn("balance refund reject notify failed request={} err={}",
                        requestNo, e.getMessage());
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    notify.run();
                                }
                            });
        } else {
            notify.run();
        }
    }

    private void notifyRefundFinalized(BalanceRefundRequest req) {
        if (notificationService == null || req.getUserId() == null || req.getAmountCents() <= 0) {
            return;
        }
        notificationService.notifyRefundAfterCommit(req.getUserId(), req.getRequestNo(),
                req.getAmountCents(), false, "BALANCE_REFUND:" + req.getRequestNo());
    }

    /**
     * 事务②失败路径：未成功切片的扣减用 {@link BalanceLedgerService#change} 冲回，置 FAILED。
     * 已成功切片的钱已原路退给用户，不冲回（避免双退）。
     */
    @Transactional
    public BalanceRefundRequest markRefundFailedAndReverse(long requestId,
                                                           List<BalanceRefundAllocation> succeeded,
                                                           List<BalanceRefundAllocation> processing,
                                                           RuntimeException cause) {
        // CONCURRENCY: 申请行 FOR UPDATE 后读取切片轮次，保证失败冲回键按轮次唯一。
        BalanceRefundRequest req = requestMapper.selectByIdForUpdate(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "退款申请不存在"));
        int succeededCents = succeeded.stream().mapToInt(BalanceRefundAllocation::getAmountCents).sum();
        int processingCents = processing.stream().mapToInt(BalanceRefundAllocation::getAmountCents).sum();
        int reverseCents = Math.max(0, req.getAmountCents() - succeededCents - processingCents);
        if (reverseCents > 0) {
            int failureRound = allocationMapper.findByRequestId(requestId).size();
            String roundSuffix = failureRound == 0 ? "" : ":" + failureRound;
            balanceLedgerService.change(req.getUserId(), reverseCents, "BALANCE_REFUND_REVERSAL",
                    String.valueOf(req.getRequestId()),
                    "BALANCE_REFUND_REVERSAL:" + req.getRequestNo() + roundSuffix,
                    "余额退款渠道失败冲回 " + req.getRequestNo());
        }
        // H63: 有已成功切片时置 PARTIAL 保留进度（复审可续退剩余部分，且不可驳回）；
        // 全部失败仍置 FAILED。仍在途切片既不能冲回余额，也不能标 FAILED。
        // AU-137：切片行级状态落权威——成功切片 SUCCEEDED，在途切片保持 PROCESSING，
        // 其余（失败片+未遍历片）FAILED；后续回调仍可确认在途片成功。
        java.util.Set<Long> succeededSliceIds = succeeded.stream()
                .map(BalanceRefundAllocation::getAllocationId)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<Long> processingSliceIds = processing.stream()
                .map(BalanceRefundAllocation::getAllocationId)
                .collect(java.util.stream.Collectors.toSet());
        for (BalanceRefundAllocation slice : allocationMapper.findByRequestId(requestId)) {
            String target;
            if (succeededSliceIds.contains(slice.getAllocationId())) {
                target = SLICE_SUCCEEDED;
            } else if (processingSliceIds.contains(slice.getAllocationId())) {
                target = SLICE_PROCESSING;
            } else {
                target = SLICE_FAILED;
            }
            if (!target.equals(slice.getStatus())) {
                allocationMapper.updateStatus(slice.getAllocationId(), target);
            }
        }
        req.setStatus(!processing.isEmpty() ? STATUS_PROCESSING
                : (succeededCents > 0 ? STATUS_PARTIAL : STATUS_FAILED));
        req.setFailReason(truncateFailReason(
                cause.getMessage() == null ? "渠道退款失败" : cause.getMessage()));
        req.setUpdatedAt(Instant.now());
        requestMapper.updateById(req);
        log.error("balance refund failed request={} reversed={} succeeded={} processing={}",
                req.getRequestNo(), reverseCents, succeededCents, processingCents, cause);
        if (succeededCents > 0) {
            scheduleBenefitFreeze(req);
        }
        return req;
    }

    /** 纯规划：不调渠道、不落库；outRefundNo 稳定（重试不换号，渠道幂等）。 */
    private List<BalanceRefundAllocation> allocateChannelRefunds(BalanceRefundRequest req) {
        return planChannelRefunds(req, req.getAmountCents(), Set.of(), 0);
    }

    /**
     * H63 续退切片规划：remainCents 只含未成功部分；skipOrderIds 为已完成切片的充值单
     * （切片序号接续 startIndex，outRefundNo 重试间稳定）。未完成的切片只可能出现在
     * 原计划末尾，故跳过已完成单不会遗漏可退额度。
     */
    private List<BalanceRefundAllocation> planChannelRefunds(BalanceRefundRequest req,
                                                             int remainCents,
                                                             Set<String> skipOrderIds,
                                                             int startIndex) {
        int remain = remainCents;
        List<RechargeOrder> orders = rechargeOrderMapper.findRefundablePaidByUser(req.getUserId());
        List<BalanceRefundAllocation> allocations = new ArrayList<>();
        int sliceIndex = startIndex;
        for (RechargeOrder order : orders) {
            if (remain <= 0) {
                break;
            }
            if (skipOrderIds != null && skipOrderIds.contains(order.getOrderId())) {
                continue;
            }
            int refundable = order.getAmountCents() - Math.max(0, order.getRefundedCents());
            if (refundable > 0) {
                String channel = normalizeRefundChannel(order.getChannel());
                if (channel != null) {
                    int slice = Math.min(remain, refundable);
                    sliceIndex++;
                    // 渠道幂等号（微信 out_refund_no）：稳定 BR{requestId}-S{n}，非用户可见业务单号
                    String outRefundNo = "BR" + req.getRequestId() + "-S" + sliceIndex;
                    BalanceRefundAllocation alloc = new BalanceRefundAllocation();
                    alloc.setRequestId(req.getRequestId());
                    alloc.setRechargeOrderId(order.getOrderId());
                    alloc.setAmountCents(slice);
                    alloc.setChannel(channel);
                    alloc.setOutRefundNo(outRefundNo);
                    alloc.setCreatedAt(Instant.now());
                    allocations.add(alloc);
                    remain -= slice;
                }
            }
        }
        if (remain > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "可原路退回的充值不足，还差 ¥" + String.format("%.2f", remain / 100.0));
        }
        return allocations;
    }

    private static String normalizeRefundChannel(String channel) {
        String normalized = channel == null ? "" : channel.trim().toUpperCase(Locale.ROOT);
        if (PayChannels.WECHAT.equals(normalized) || PayChannels.ALIPAY.equals(normalized)
                || "MOCK".equals(normalized)) {
            return normalized.isBlank() ? PayChannels.WECHAT : normalized;
        }
        return null;
    }

    private void debitAccountForApprovedRefund(BalanceRefundRequest req) {
        UserAccount account = accountMapper.findByIdForUpdate(req.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ACCOUNT_NOT_FOUND));
        int frozen = Math.max(0, account.getFrozenCents());
        int capture = Math.min(frozen, req.getAmountCents());
        int before = account.getBalanceCents();
        account.setBalanceCents(before - req.getAmountCents());
        account.setFrozenCents(frozen - capture);
        if (account.getBalanceCents() < 0 || account.getFrozenCents() < 0) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, ApiMessages.INSUFFICIENT_BALANCE);
        }
        accountMapper.save(account);
        balanceLedgerService.recordFreezeOnly(req.getUserId(), new BalanceLedgerService.BalanceFreezeCommand(
                req.getAmountCents(), BIZ_BALANCE_REFUND, String.valueOf(req.getRequestId()),
                "BALANCE_REFUND:" + req.getRequestNo(),
                "余额退款原路退回", before, account.getBalanceCents(), null));
    }

    private void releaseFreeze(Long userId, int amountCents, String bizKey) {
        UserAccount account = accountMapper.findByIdForUpdate(userId).orElse(null);
        if (account == null || amountCents <= 0) return;
        int frozen = Math.max(0, account.getFrozenCents());
        int release = Math.min(frozen, amountCents);
        account.setFrozenCents(frozen - release);
        accountMapper.save(account);
        if (release > 0) {
            balanceLedgerService.recordFreezeOnly(userId, new BalanceLedgerService.BalanceFreezeCommand(
                    release, "BALANCE_REFUND_RELEASE", null, "BALANCE_REFUND_RELEASE:" + bizKey,
                    "余额退款申请释放冻结", account.getBalanceCents(), account.getBalanceCents(), null));
        }
    }

    private int sumRefundableChannelCents(Long userId) {
        int sum = 0;
        for (RechargeOrder order : rechargeOrderMapper.findRefundablePaidByUser(userId)) {
            String channel = order.getChannel() == null ? "" : order.getChannel().trim().toUpperCase(Locale.ROOT);
            if (!PayChannels.WECHAT.equals(channel) && !PayChannels.ALIPAY.equals(channel)
                    && !"MOCK".equals(channel)) {
                continue;
            }
            sum += Math.max(0, order.getAmountCents() - Math.max(0, order.getRefundedCents()));
        }
        return sum;
    }

    private BalanceRefundRequestDto toDto(BalanceRefundRequest req) {
        return toDto(req, Map.of());
    }

    private BalanceRefundRequestDto toDto(BalanceRefundRequest req, Map<Long, UserInfo> users) {
        UserInfo user = users.get(req.getUserId());
        UserInfo reviewer = req.getReviewerId() == null ? null : users.get(req.getReviewerId());
        return new BalanceRefundRequestDto(
                req.getRequestId() == null ? 0L : req.getRequestId(),
                req.getRequestNo(),
                req.getUserId(),
                req.getAmountCents(),
                req.getStatus(),
                req.getReason(),
                req.getReviewRemark(),
                req.getReviewerId(),
                req.getReviewedAt(),
                req.getFailReason(),
                req.getCreatedAt(),
                req.getUpdatedAt(),
                req.getRefundedAt(),
                userDisplayName(user, req.getUserId()),
                reviewerDisplayName(reviewer, req.getReviewerId())
        );
    }

    private Map<Long, UserInfo> loadUsers(List<BalanceRefundRequest> requests) {
        if (userInfoMapper == null || requests == null || requests.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Set<Long> ids = requests.stream()
                .flatMap(req -> java.util.stream.Stream.of(req.getUserId(), req.getReviewerId()))
                .filter(id -> id != null && id > 0)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return userInfoMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(UserInfo::getUserId, user -> user, (a, b) -> a, java.util.HashMap::new));
    }

    private static String userDisplayName(UserInfo user, Long userId) {
        if (user != null) {
            if (user.getName() != null && !user.getName().isBlank()
                    && !"微信用户".equals(user.getName().trim()) && !"支付宝用户".equals(user.getName().trim())) {
                return user.getName().trim();
            }
            if (user.getNickname() != null && !user.getNickname().isBlank()) {
                return user.getNickname().trim();
            }
            if (user.getName() != null && !user.getName().isBlank()) {
                return user.getName().trim();
            }
        }
        return userId == null ? "未知用户" : "用户" + userId;
    }

    private static String reviewerDisplayName(UserInfo reviewer, Long reviewerId) {
        if (reviewerId != null && reviewerId == 0L) {
            return "系统自动";
        }
        if (reviewer != null) {
            if (reviewer.getName() != null && !reviewer.getName().isBlank()) {
                return reviewer.getName().trim();
            }
            if (reviewer.getNickname() != null && !reviewer.getNickname().isBlank()) {
                return reviewer.getNickname().trim();
            }
        }
        return reviewerId == null ? null : "操作人" + reviewerId;
    }

    /** fail_reason VARCHAR(512)：渠道异常消息超长时截断，避免失败收口事务因列宽回滚、切片悬空 PROCESSING。 */
    private static String truncateFailReason(String value) {
        return value == null || value.length() <= 512 ? value : value.substring(0, 512);
    }

    private static String trim(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    static String balanceRefundLockKey(Long userId) {
        return "balance:refund:" + userId;
    }

    private <T> T runWithBalanceRefundLock(Long userId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(balanceRefundLockKey(userId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "余额退款处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(balanceRefundLockKey(userId));
        }
    }
}

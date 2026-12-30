package com.aicabinet.trade.service;

import com.aicabinet.common.dto.LineWalletOverviewDto;
import com.aicabinet.common.dto.LineWithdrawRequestDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.config.LineWithdrawProperties;
import com.aicabinet.trade.domain.LineDevice;
import com.aicabinet.trade.domain.LineManager;
import com.aicabinet.trade.domain.LineWalletAccount;
import com.aicabinet.trade.domain.LineWithdrawRequest;
import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.mapper.LineDeviceMapper;
import com.aicabinet.trade.mapper.LineManagerMapper;
import com.aicabinet.trade.mapper.LineWithdrawRequestMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.payout.PayoutChannel;
import com.aicabinet.trade.payout.PayoutChannelLimits;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import com.aicabinet.trade.payout.PayoutConfirmTicketStore;
import com.aicabinet.trade.payout.PayoutConstants;
import com.aicabinet.trade.payout.WeChatTransferClient;
import com.aicabinet.trade.util.BizIds;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

@Service
public class LineWithdrawService {
    private static final Logger log = LoggerFactory.getLogger(LineWithdrawService.class);

    private static final String PERM_OPS_LINE_WITHDRAW_REVIEW = "ops:line-withdraw:review";
    private static final String LINE_WITHDRAW_REVIEW = "LINE_WITHDRAW_REVIEW";
    private static final String WITHDRAW = "WITHDRAW";
    private static final String STATUS_APPROVED = "APPROVED";


    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final WithdrawEligibilityService withdrawEligibilityService;
    private final LineWithdrawRequestMapper withdrawMapper;
    private final LineManagerMapper managerMapper;
    private final LineDeviceMapper deviceMapper;
    private final LineManagerService lineManagerService;
    private final LineWalletService lineWalletService;
    private final LineWithdrawPayoutService payoutService;
    private final LineWithdrawProperties properties;
    /** V307：限额/费率解析（运营台配置优先于 yml，运行期生效）。 */
    private final WithdrawPolicyResolver policy;
    /** V308：收款账户管理（申请时锁定收款方）。 */
    private final PayoutAccountService payoutAccountService;
    /** V308：按申请时快照取回真实账户（出款要解密密文，快照里只有掩码）。 */
    private final PayoutAccountMapper payoutAccountMapper;
    /** V308：渠道硬限额（单笔 / 单收款人单日 / 单通道当日总额）。 */
    private final PayoutChannelRegistry payoutChannelRegistry;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;

    /** 2026-12-02（二审 P2）：真实渠道提现卡 PAYING 进异常卡点（可选注入，避免动构造器与全部测试）。 */
    private OpsExceptionService opsExceptionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }
    private final DistributedLockService distributedLockService;
    private final ApprovalWorkflowService approvalWorkflowService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final LineWithdrawService self;

    /**
     * 2026-12-09 复审 #15：线长打款的流出也要登记平台资金池（与商户侧 CB-033 同构）。
     *
     * <p>可选注入而不是构造器参数：本类构造器被多处测试直接 {@code new}，加参数会波及全部测试桩。
     */
    /** 确认收款票据存储（可选注入，避免动构造器与全部测试桩；缺失时确认入口 fail-closed）。 */
    private PayoutConfirmTicketStore confirmTicketStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setConfirmTicketStore(PayoutConfirmTicketStore confirmTicketStore) {
        this.confirmTicketStore = confirmTicketStore;
    }

    private PlatformFundService platformFundService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPlatformFundService(PlatformFundService platformFundService) {
        this.platformFundService = platformFundService;
    }

    private static final String BIZ_LINE_WITHDRAW = "LINE_WITHDRAW";
    public LineWithdrawService(LineWithdrawRequestMapper withdrawMapper,
                               LineManagerMapper managerMapper,
                               LineDeviceMapper deviceMapper,
                               LineManagerService lineManagerService,
                               LineWalletService lineWalletService,
                               LineWithdrawPayoutService payoutService,
                               LineWithdrawProperties properties,
                               PermissionService permissionService,
                               AdminAuditService auditService,
                               DistributedLockService distributedLockService,
                               ApprovalWorkflowService approvalWorkflowService,
                               WithdrawPolicyResolver policy,
                               PayoutAccountService payoutAccountService,
                               PayoutAccountMapper payoutAccountMapper,
                               PayoutChannelRegistry payoutChannelRegistry,
                               WithdrawEligibilityService withdrawEligibilityService,
                               @Lazy LineWithdrawService self) {
        this.withdrawEligibilityService = withdrawEligibilityService;
        this.withdrawMapper = withdrawMapper;
        this.managerMapper = managerMapper;
        this.deviceMapper = deviceMapper;
        this.lineManagerService = lineManagerService;
        this.lineWalletService = lineWalletService;
        this.payoutService = payoutService;
        this.properties = properties;
        this.policy = policy;
        this.payoutAccountService = payoutAccountService;
        this.payoutAccountMapper = payoutAccountMapper;
        this.payoutChannelRegistry = payoutChannelRegistry;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public PageResult<LineWithdrawRequestDto> list(Long operatorId, String status, Long managerId, int page, int size) {
        return list(operatorId, status, managerId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<LineWithdrawRequestDto> list(Long operatorId, String status, Long managerId,
                                                   String keyword, int page, int size) {
        permissionService.requireAnyPermission(operatorId,
                "ops:line-manager:list", PERM_OPS_LINE_WITHDRAW_REVIEW, "ops:finance:view");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        LambdaQueryWrapper<LineWithdrawRequest> q = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            String normalized = status.trim().toUpperCase(Locale.ROOT);
            if (!Set.of("PENDING_REVIEW", STATUS_APPROVED, "PAYING", "PAID", "FAILED",
                    "REJECTED", "CANCELLED").contains(normalized)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 不在提现状态词表内");
            }
            q.eq(LineWithdrawRequest::getStatus, normalized);
        }
        if (managerId != null) {
            q.eq(LineWithdrawRequest::getManagerId, managerId);
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            java.util.List<Long> nameMatchedManagerIds = managerMapper.selectList(
                            Wrappers.<LineManager>lambdaQuery()
                                    .select(LineManager::getManagerId)
                                    .and(w -> w.like(LineManager::getManagerName, kw)
                                            .or().like(LineManager::getPhone, kw)))
                    .stream().map(LineManager::getManagerId).toList();
            q.and(w -> {
                w.like(LineWithdrawRequest::getRequestNo, kw);
                if (!nameMatchedManagerIds.isEmpty()) {
                    w.or().in(LineWithdrawRequest::getManagerId, nameMatchedManagerIds);
                }
                if (idKw != null) {
                    w.or().eq(LineWithdrawRequest::getRequestId, idKw)
                            .or().eq(LineWithdrawRequest::getManagerId, idKw);
                }
            });
        }
        q.orderByDesc(LineWithdrawRequest::getCreatedAt);
        Page<LineWithdrawRequest> result = withdrawMapper.selectPage(new Page<>(p + 1L, s), q);
        List<LineWithdrawRequestDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public java.util.Map<String, Object> payoutMode(Long operatorId) {
        permissionService.requireAnyPermission(operatorId,
                "ops:line-manager:list", PERM_OPS_LINE_WITHDRAW_REVIEW, "ops:finance:view");
        return payoutService.modeInfo();
    }

    public LineWithdrawRequestDto apply(Long operatorId, long managerId, long amountCents, String requestNo) {
        // 服务层权限码与控制器同口径（ops:line-manager:edit）：代提现可直接打款，
        // 不能只靠控制器注解——其它入口直调服务层即绕过。
        permissionService.requirePermission(operatorId, "ops:line-manager:edit");
        LineManager manager = lineManagerService.requireManager(managerId);
        // 代提现与自助提现同闸：停用线长不得由运营代发起（merchantApply 已有此闸，apply 此前漏）
        if (!LineManagerService.STATUS_ACTIVE.equalsIgnoreCase(manager.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "线长账号不可用，不能代提现");
        }
        // 🔴 V321 线长实名门禁。必须在 createWithdraw 之前 ——
        //    createWithdraw 会开钱包锁并可能直接打款。
        //    校验依据是 manager.user_id（线长绑定的用户），不是 managerId 本身。
        withdrawEligibilityService.requireLineWithdrawEligible(manager.getUserId());
        // MA-073：申请留痕需要真实操作者（原为 null）
        return createWithdraw(manager, amountCents, requestNo, operatorId);
    }

    public LineWithdrawRequestDto merchantApply(Long userId, long amountCents, String requestNo) {
        return merchantApply(userId, amountCents, requestNo, null);
    }

    public LineWithdrawRequestDto merchantApply(Long userId, long amountCents, String requestNo,
                                                Long payoutAccountId) {
        LineManager manager = lineManagerService.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未绑定线长身份"));
        if (!LineManagerService.STATUS_ACTIVE.equalsIgnoreCase(manager.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "线长账号不可用");
        }
        // 🔴 V321：走 userId 找 线长时 userId 必然非空，但保留门禁以防将来
        //    出现「线长记录存在、user_id 为空」的数据（当前 apply 路径已能拦）。
        withdrawEligibilityService.requireLineWithdrawEligible(userId);
        return createWithdraw(manager, amountCents, requestNo, userId, payoutAccountId);
    }

    public LineWithdrawRequestDto review(Long operatorId, long requestId, boolean approve, String remark) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_WITHDRAW_REVIEW);
        LineWithdrawRequest request = requireRequest(requestId);
        return runWithLineWalletLock(request.getManagerId(), () -> {
            PayoutGate gate = self.completeReview(operatorId, requestId, approve, remark);
            if (gate.shouldPayout()) {
                return self.executePayout(gate.requestId());
            }
            return gate.dto();
        });
    }

    @Transactional
    public PayoutGate completeReview(Long operatorId, long requestId, boolean approve, String remark) {
        LineWithdrawRequest request = requireRequest(requestId);
        if (!"PENDING_REVIEW".equals(request.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可审核");
        }
        if (approve && approvalWorkflowService.instanceStatus(
                BIZ_LINE_WITHDRAW, String.valueOf(requestId)).isEmpty()) {
            // 同 G9-4 §7-B：无实例时 completeApproved 是静默 no-op ⇒ 会 200 却永远停在 PENDING_REVIEW
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流未发起（审批定义为空或已禁用），无法通过；如需退回冻结资金请走驳回");
        }
        Instant now = Instant.now();
        request.setReviewerId(operatorId);
        request.setReviewRemark(trim(remark));
        request.setReviewedAt(now);
        request.setUpdatedAt(now);
        if (!approve) {
            approvalWorkflowService.completeRejected(
                    operatorId, BIZ_LINE_WITHDRAW, String.valueOf(request.getRequestId()), trim(remark));
            request.setStatus("REJECTED");
            withdrawMapper.updateById(request);
            lineWalletService.releaseFrozen(request.getManagerId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现驳回释放");
            auditService.appendLog(operatorId, LINE_WITHDRAW_REVIEW, BIZ_LINE_WITHDRAW,
                    String.valueOf(request.getRequestId()), "驳回；金额(分)=" + request.getAmountCents()
                            + "；备注=" + trim(remark));
            return PayoutGate.done(toDto(request));
        }
        approvalWorkflowService.completeApproved(
                operatorId, BIZ_LINE_WITHDRAW, String.valueOf(request.getRequestId()), trim(remark));
        if (!approvalWorkflowService.isInstanceApproved(
                BIZ_LINE_WITHDRAW, String.valueOf(request.getRequestId()))) {
            String instanceStatus = approvalWorkflowService.instanceStatus(
                    BIZ_LINE_WITHDRAW, String.valueOf(request.getRequestId())).orElse(null);
            if (!"PENDING".equals(instanceStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例未批准（当前状态 " + instanceStatus + "），提现单不可批准");
            }
            withdrawMapper.updateById(request);
            auditService.appendLog(operatorId, LINE_WITHDRAW_REVIEW, BIZ_LINE_WITHDRAW,
                    String.valueOf(request.getRequestId()), "初审通过；金额(分)=" + request.getAmountCents());
            return PayoutGate.done(toDto(request));
        }
        request.setStatus(STATUS_APPROVED);
        withdrawMapper.updateById(request);
        auditService.appendLog(operatorId, LINE_WITHDRAW_REVIEW, BIZ_LINE_WITHDRAW,
                String.valueOf(request.getRequestId()), "通过；金额(分)=" + request.getAmountCents()
                        + "；备注=" + trim(remark));
        return PayoutGate.needPayout(toDto(request));
    }

    public LineWithdrawRequestDto payout(Long operatorId, long requestId) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_WITHDRAW_REVIEW);
        LineWithdrawRequest pre = requireRequest(requestId);
        return runWithLineWalletLock(pre.getManagerId(), () -> {
            // AU-007 同形修正（2026-10-21 与商户链一起收口）：闸门以<b>锁内重查</b>为准。
            // 原先判的是加锁前读的快照 —— 等锁期间并发方可能已把单据推到 PAID/FAILED，
            // 用旧快照放行会多一次渠道调用与记账。
            LineWithdrawRequest current = requireRequest(requestId);
            if (!Set.of(STATUS_APPROVED, "FAILED").contains(current.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可打款");
            }
            // 2026-12-02（二审 P2，与商户链同构）：渠道明确拒绝过的单同号重试必徒劳
            //（微信：终态失败须换单号），引导取消后重新申请。
            if ("FAILED".equals(current.getStatus()) && Boolean.TRUE.equals(current.getChannelRejected())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "渠道已明确拒绝该笔打款（" + (current.getPayoutMessage() == null ? "原因见备注"
                                : current.getPayoutMessage()) + "），同号重试无效，请取消后重新申请");
            }
            auditService.appendLog(operatorId, "LINE_WITHDRAW_PAYOUT", BIZ_LINE_WITHDRAW,
                    String.valueOf(requestId), "打款金额(分)=" + pre.getAmountCents());
            return self.executePayout(requestId);
        });
    }

    /**
     * 打款失败后取消：解冻资金并标记 CANCELLED。
     *
     * <p>AU-007（审计 B-1 F-02，与商户链同构修正）：先锁后事务 + 锁内重查行状态。
     * 原先用加锁前快照判 FAILED，与 payout 并发时可对已 PAID 单重复 releaseFrozen。</p>
     */
    public LineWithdrawRequestDto cancelFailed(Long operatorId, long requestId, String remark) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_WITHDRAW_REVIEW);
        LineWithdrawRequest pre = requireRequest(requestId);
        return runWithLineWalletLock(pre.getManagerId(),
                () -> self.cancelFailedLocked(requestId, operatorId, remark));
    }

    /** {@link #cancelFailed} 的事务体：只在持有钱包锁后进入，行状态以锁内重查为准。 */
    @Transactional
    public LineWithdrawRequestDto cancelFailedLocked(long requestId, Long operatorId, String remark) {
        // CONCURRENCY: 唯一入口 cancelFailed 持 runWithLineWalletLock(managerId) 后经 self 进本事务体，
        // 锁内重查 FAILED 才置 CANCELLED 并 releaseFrozen；与打款/撤回同钱包锁串行，不重复解冻。
        LineWithdrawRequest request = requireRequest(requestId);
        if (!"FAILED".equals(request.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅打款失败的提现单可取消解冻");
        }
        Instant now = Instant.now();
        String note = trim(remark);
        request.setStatus("CANCELLED");
        request.setReviewRemark(note == null || note.isBlank() ? "打款失败取消解冻" : note);
        request.setUpdatedAt(now);
        withdrawMapper.updateById(request);
        lineWalletService.releaseFrozen(request.getManagerId(), request.getAmountCents(),
                WITHDRAW, String.valueOf(request.getRequestId()), "提现失败取消解冻");
        auditService.appendLog(operatorId, "LINE_WITHDRAW_CANCEL", BIZ_LINE_WITHDRAW,
                String.valueOf(requestId), "取消解冻；金额(分)=" + request.getAmountCents());
        return toDto(request);
    }

    /**
     * 线长自助撤回提现（与商户 withdrawMine 同构）：仅本人线长单、仅 PENDING_REVIEW；
     * 取消待审批实例并释放冻结落 CANCELLED。已批准/打款中不可撤回，防与渠道分叉。
     */
    public LineWithdrawRequestDto withdrawMine(Long userId, long requestId) {
        LineManager manager = lineManagerService.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未绑定线长身份"));
        LineWithdrawRequest pre = requireRequest(requestId);
        if (!manager.getManagerId().equals(pre.getManagerId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该提现单");
        }
        return runWithLineWalletLock(pre.getManagerId(),
                () -> self.withdrawMineLocked(userId, manager.getManagerId(), requestId));
    }

    @Transactional
    public LineWithdrawRequestDto withdrawMineLocked(Long userId, Long managerId, long requestId) {
        LineWithdrawRequest request = requireRequest(requestId);
        if (!managerId.equals(request.getManagerId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该提现单");
        }
        if ("CANCELLED".equals(request.getStatus())) {
            return toDto(request);
        }
        if (!"PENDING_REVIEW".equals(request.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前状态不可撤回（" + request.getStatus() + "），已进入打款流程请联系客服");
        }
        Instant now = Instant.now();
        if (!approvalWorkflowService.cancelPending(userId, BIZ_LINE_WITHDRAW,
                String.valueOf(requestId), "线长撤回提现申请")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "提现已审批通过，不可撤回（防解冻与打款分叉），请联系客服");
        }
        // 条件 CAS 落库（防锁外审批/打款路径抢先改状态后整行覆盖）：仅 PENDING_REVIEW 可撤回，
        // 0 行整事务回滚（含上面 cancelPending），绝不解冻。
        int updated = withdrawMapper.update(null, Wrappers.<LineWithdrawRequest>lambdaUpdate()
                .eq(LineWithdrawRequest::getRequestId, requestId)
                .eq(LineWithdrawRequest::getStatus, "PENDING_REVIEW")
                .set(LineWithdrawRequest::getStatus, "CANCELLED")
                .set(LineWithdrawRequest::getReviewRemark, "线长撤回")
                .set(LineWithdrawRequest::getReviewedAt, now)
                .set(LineWithdrawRequest::getUpdatedAt, now));
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "提现状态已变化，不可撤回，请刷新后重试");
        }
        request.setStatus("CANCELLED");
        request.setReviewRemark("线长撤回");
        request.setReviewedAt(now);
        request.setUpdatedAt(now);
        lineWalletService.releaseFrozen(request.getManagerId(), request.getAmountCents(),
                WITHDRAW, String.valueOf(request.getRequestId()), "提现撤回释放");
        auditService.appendLog(userId, "LINE_WITHDRAW_WITHDRAW", BIZ_LINE_WITHDRAW,
                String.valueOf(requestId), "线长撤回；金额(分)=" + request.getAmountCents());
        return toDto(request);
    }

    public record PayoutConfirmTicket(Long requestId, String packageInfo, Instant expireAt,
                                      Long amountCents, String payChannel) {}

    /** 线长取确认收款票据（同商户 confirmTicket：先查单自愈，再验 PAYING 与票据未过期）。 */
    public PayoutConfirmTicket confirmTicket(Long userId, long requestId) {
        LineManager manager = lineManagerService.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未绑定线长身份"));
        LineWithdrawRequest request = requireRequest(requestId);
        if (!manager.getManagerId().equals(request.getManagerId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该提现单");
        }
        if (confirmTicketStore == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "确认收款票据服务未装配，请联系客服");
        }
        String billNo = LineWithdrawPayoutService.billNoOf(request);
        payoutQueryClosure(request, billNo);
        LineWithdrawRequest fresh = requireRequest(requestId);
        if (!"PAYING".equals(fresh.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该提现单当前状态为 " + fresh.getStatus() + "，无需再确认收款");
        }
        PayoutConfirmTicketStore.Ticket ticket = confirmTicketStore.find(billNo)
                .filter(t -> t.requestId() == requestId
                        && t.expireAt() != null && t.expireAt().isAfter(Instant.now()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "确认入口已过期或已使用，请稍后刷新提现记录"));
        return new PayoutConfirmTicket(fresh.getRequestId(), ticket.packageInfo(), ticket.expireAt(),
                fresh.getAmountCents(), fresh.getPayChannel());
    }

    /**
     * 微信转账结果回调收口（线长单，out_bill_no=LW 前缀幂等键）：终态前核金额=净额、
     * openid=快照账户解密账号，缺失/不一致保持 PAYING 待查单（同商户 handleTransferNotify）。
     */
    public Optional<Long> handleTransferNotify(String outBillNo, String state, String transferBillNo,
                                               Long transferAmountCents, String openid) {
        if (outBillNo == null || outBillNo.isBlank()) {
            return Optional.empty();
        }
        Optional<LineWithdrawRequest> hit = withdrawMapper.findByIdemKey(outBillNo);
        if (hit.isEmpty()) {
            return Optional.empty();
        }
        long requestId = hit.get().getRequestId();
        if (WeChatTransferClient.isSuccessState(state)
                || WeChatTransferClient.isTerminalFailState(state)) {
            long fee = hit.get().getFeeCents() == null ? 0L : hit.get().getFeeCents();
            long amount = hit.get().getAmountCents() == null ? 0L : hit.get().getAmountCents();
            long netCents = Math.max(0L, amount - fee);
            String expectedOpenid = null;
            try {
                PayoutAccount snapshot = resolveSnapshotAccount(hit.get());
                expectedOpenid = payoutAccountService.resolveForPayout(snapshot).accountNoPlain;
            } catch (RuntimeException e) {
                log.warn("line wechat transfer notify payee resolve failed requestId={} err={}",
                        requestId, e.toString());
            }
            if (transferAmountCents == null || transferAmountCents != netCents
                    || openid == null || openid.isBlank()
                    || expectedOpenid == null || !expectedOpenid.equals(openid.trim())) {
                auditService.appendLog(null, "WECHAT_PAYOUT_NOTIFY_MISMATCH", BIZ_LINE_WITHDRAW,
                        String.valueOf(requestId),
                        "回调金额/收款人核验不通过，保持 PAYING 待查单人工核对 state=" + state);
                return Optional.of(requestId);
            }
        }
        if (WeChatTransferClient.isSuccessState(state)) {
            self.finalizeFromChannel(requestId, true, hit.get().getPayChannel(), transferBillNo,
                    "微信转账到账（用户已确认收款）");
        } else if (WeChatTransferClient.isTerminalFailState(state)) {
            self.finalizeFromChannel(requestId, false, hit.get().getPayChannel(), transferBillNo,
                    "微信转账终态=" + state + "（回调）", true);
        } else {
            log.info("line wechat transfer notify 非终态忽略: requestId={}, state={}", requestId, state);
        }
        return Optional.of(requestId);
    }

    @Transactional(readOnly = true)
    public LineWalletOverviewDto merchantOverview(Long userId) {
        return lineManagerService.findByUserId(userId)
                .map(manager -> {
                    LineWalletAccount account = lineWalletService.findAccount(manager.getManagerId());
                    long balance = value(account == null ? null : account.getBalanceCents());
                    long frozen = value(account == null ? null : account.getFrozenCents());
                    List<com.aicabinet.common.dto.PayoutAccountOptionDto> payoutAccounts =
                            payoutAccountService == null ? List.of()
                                    : payoutAccountService.listByOwner(
                                            PayoutConstants.PAYEE_OWNER_LINE_MANAGER,
                                            String.valueOf(manager.getManagerId())).stream()
                                    .filter(a -> "ACTIVE".equalsIgnoreCase(a.getStatus()))
                                    .map(a -> new com.aicabinet.common.dto.PayoutAccountOptionDto(
                                            a.getAccountId(), a.getChannel(), a.getAccountNoMask(),
                                            Boolean.TRUE.equals(a.getIsDefault())))
                                    .toList();
                    return new LineWalletOverviewDto(
                            true,
                            manager.getManagerId(),
                            manager.getManagerName(),
                            manager.getPhone(),
                            balance,
                            frozen,
                            balance - frozen,
                            lineManagerService.ledgersForManager(manager.getManagerId(), 10),
                            withdrawMapper.findByManagerIdOrderByCreatedAtDesc(manager.getManagerId(), 10).stream()
                                    .map(this::toDto)
                                    .toList(),
                            payoutAccounts
                    );
                })
                .orElseGet(() -> new LineWalletOverviewDto(
                        false, null, null, null, null, null, null, List.of(), List.of()));
    }

    private LineWithdrawRequestDto createWithdraw(LineManager manager, long amountCents, String requestNo,
                                                  Long submitterUserId) {
        return createWithdraw(manager, amountCents, requestNo, submitterUserId, null);
    }

    private LineWithdrawRequestDto createWithdraw(LineManager manager, long amountCents, String requestNo,
                                                  Long submitterUserId, Long payoutAccountId) {
        return runWithLineWalletLock(manager.getManagerId(), () -> {
            PayoutGate gate = self.persistWithdrawApplication(
                    manager, amountCents, requestNo, submitterUserId, payoutAccountId);
            if (gate.shouldPayout()) {
                return self.executePayout(gate.requestId());
            }
            return gate.dto();
        });
    }

    @Transactional
    public PayoutGate persistWithdrawApplication(LineManager manager, long amountCents, String requestNo,
                                                 Long submitterUserId) {
        return persistWithdrawApplication(manager, amountCents, requestNo, submitterUserId, null);
    }

    @Transactional
    public PayoutGate persistWithdrawApplication(LineManager manager, long amountCents, String requestNo,
                                                 Long submitterUserId, Long payoutAccountId) {
        // CONCURRENCY: requestNo 幂等回放 + 提现表 request_no 唯一索引兜底；余额冻结经
        // lineWalletService.freezeForWithdraw → WalletEngine.runWithWalletLock 钱包锁 + 事务内
        // 重读可用余额（不足原子回滚）；validateAmount 仅前置预检。
        // R2-B2（与商户链同构）：回放查询必须先于 validateAmount —— 超时重试时余额已被自己冻结，
        // 先校验金额只会把「其实已提现成功」报成「可用余额不足」。
        String no = normalizeRequestNo(requestNo);
        var existing = withdrawMapper.findByRequestNo(no);
        if (existing.isPresent()) {
            LineWithdrawRequest hit = existing.get();
            // AU-006（审计 B-1 F-01，与商户链同构修正）：命中必须校验「归属+金额」。
            // 他人 requestNo 命中时既不能回其 DTO（跨主体泄露），也不能静默吞本请求。
            if (!java.util.Objects.equals(manager.getManagerId(), hit.getManagerId())
                    || value(hit.getAmountCents()) != amountCents
                    || (payoutAccountId != null
                    && !payoutAccountId.equals(hit.getPayoutAccountId()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "提现单号已被其它请求占用，请更换 requestNo 后重新提交");
            }
            // R4-D4（与商户链同构）：终态单回放闸 —— 语义见 MerchantWithdrawService 同款注释。
            if ("REJECTED".equals(hit.getStatus()) || "CANCELLED".equals(hit.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该 requestNo 对应的提现单已"
                                + ("REJECTED".equals(hit.getStatus()) ? "驳回" : "取消")
                                + "（单 " + hit.getRequestId() + "），请更换 requestNo 重新提交");
            }
            return PayoutGate.done(toDto(hit));
        }
        // V308：申请时锁定收款账户（不指定则用默认）—— 快照后历史不可变。
        // 🔴 必须在 validateAmount 之前：渠道限额校验依赖账户的 channel 与 accountId
        //    （单收款人单日 / 单通道当日总额两个维度都要用到）。
        PayoutAccount payeeAccount = payoutAccountService.resolveForApply(
                PayoutConstants.PAYEE_OWNER_LINE_MANAGER, String.valueOf(manager.getManagerId()), payoutAccountId);
        validateAmount(manager.getManagerId(), amountCents, payeeAccount);
        Instant now = Instant.now();
        LineWithdrawRequest request = new LineWithdrawRequest();
        request.setRequestNo(no);
        request.setManagerId(manager.getManagerId());
        request.setAmountCents(amountCents);
        request.setFeeCents(WithdrawFeeCalculator.computeFeeCents(
                amountCents, policy.lineFeeCents(), policy.lineFeeBps(), policy.lineFeeCapCents()));
        // V308：渠道取自「所选收款账户」，不再由 mock 开关的字面量决定 —— 线长可按账户走不同通道
        request.setPayChannel(payeeAccount.getChannel());
        applyPayeeSnapshot(request, payeeAccount);
        request.setCreatedAt(now);
        request.setUpdatedAt(now);
        if (amountCents >= policy.lineReviewThresholdCents()) {
            request.setStatus("PENDING_REVIEW");
            withdrawMapper.insert(request);
            // MA-073：提现申请全族唯一无留痕的动作（审核/打款/取消都有）
            auditService.appendLog(submitterUserId, "LINE_WITHDRAW_APPLY", BIZ_LINE_WITHDRAW,
                    String.valueOf(request.getRequestId()),
                    "amountCents=" + amountCents + ",requestNo=" + request.getRequestNo()
                            + ",status=" + request.getStatus());
            applyIdemKey(request);
            lineWalletService.freezeForWithdraw(manager.getManagerId(), amountCents,
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现申请冻结");
            // V636 金额分级：带本单金额（分）+申请人 userId 发起（口径同商户提现）。
            // startRequired：定义缺失/停用/无节点时整笔回滚（含冻结），不留悬挂冻结单。
            approvalWorkflowService.startRequired(
                    BIZ_LINE_WITHDRAW,
                    String.valueOf(request.getRequestId()),
                    submitterUserId,
                    "线长提现 " + request.getRequestNo() + " ¥"
                            + String.format(Locale.ROOT, "%.2f", amountCents / 100.0),
                    amountCents);
            return PayoutGate.done(toDto(request));
        }
        request.setStatus(STATUS_APPROVED);
        request.setReviewRemark("低于审核阈值自动通过");
        request.setReviewedAt(now);
        withdrawMapper.insert(request);
        auditService.appendLog(submitterUserId, "LINE_WITHDRAW_APPLY", BIZ_LINE_WITHDRAW,
                String.valueOf(request.getRequestId()),
                "amountCents=" + amountCents + ",requestNo=" + request.getRequestNo()
                        + ",status=" + request.getStatus() + "（低于阈值自动通过）");
        applyIdemKey(request);
        lineWalletService.freezeForWithdraw(manager.getManagerId(), amountCents,
                WITHDRAW, String.valueOf(request.getRequestId()), "提现申请冻结");
        return PayoutGate.needPayout(toDto(request));
    }

    /**
     * 写打款幂等键。<b>必须在 insert 之后</b> —— 键里含 requestId（自增主键）。
     *
     * <p>形态：{@code LW:<requestId>}。只由不变业务要素构成，同一单据的不同重试
     * 保持同一个键（重试不换键 ⇒ 渠道侧幂等），而不同单据天然不同。
     */
    private void applyIdemKey(LineWithdrawRequest request) {
        request.setIdemKey(PayoutAccountService.newIdemKey(
                LineWithdrawPayoutService.IDEM_PREFIX, request.getRequestId()));
        withdrawMapper.updateById(request);
    }

    /**
     * 把收款账户信息<b>快照</b>进提现单。只写掩码，<b>永不写明文</b>：
     * 快照列可能被列表接口直接返回。
     */
    private void applyPayeeSnapshot(LineWithdrawRequest request, PayoutAccount account) {
        request.setPayoutAccountId(account.getAccountId());
        request.setPayeeAccountType(account.getAccountType());
        request.setPayeeAccountName(account.getAccountName());
        request.setPayeeAccountNoMask(account.getAccountNoMask());
    }

    public LineWithdrawRequestDto executePayout(long requestId) {
        // 备付 gate（与商户提现同池）：此前线长打款不走 gatePayout，备付不足/账户停用
        // 照样出款，渠道 NOT_ENOUGH 才暴露。状态闸在前，拦截时保留原状态可充值后重试。
        LineWithdrawRequest pending = requireRequest(requestId);
        if (!Set.of(STATUS_APPROVED, "FAILED").contains(pending.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可打款");
        }
        if ("FAILED".equals(pending.getStatus())
                && Boolean.TRUE.equals(pending.getChannelRejected())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "渠道已明确拒绝该笔打款，同号重试无效，请取消后重新申请");
        }
        // 确定未出款前置校验在 markPaying 前完成（同商户链高危2/3）：快照账户
        // 删除/归属渠道户名不一致/停用/线长缺失失败走打款前终态 CAS，不卡 PAYING。
        LineManager manager;
        PayoutAccount account;
        try {
            manager = lineManagerService.requireManager(pending.getManagerId());
            account = resolveSnapshotAccount(pending);
            if (account != null && !account.isActive()) {
                throw new IllegalStateException("收款账户已停用，已解冻，请重新申请提现");
            }
        } catch (RuntimeException e) {
            log.error("line withdraw pre-payout check failed requestId={}", requestId, e);
            return self.failBeforePayoutTx(requestId, pending.getStatus(),
                    "收款账户信息不可用（" + e.getMessage() + "），已解冻，请重新申请提现");
        }
        try {
            validatePayoutLimits(pending, account);
        } catch (ResponseStatusException e) {
            auditService.appendLog(null, "LINE_WITHDRAW_PAYOUT_BLOCKED", BIZ_LINE_WITHDRAW,
                    String.valueOf(requestId), "打款前限额复查拦截（保留原状态，未调渠道）；原因=" + e.getReason());
            return toDto(requireRequest(requestId));
        }
        if (platformFundService == null) {
            // 备付守卫未装配时 fail-closed：可选注入缺失此前直接跳过 gate 无限额出款。
            // 保留原状态，装配修复后可重试；绝不因守卫缺失放行资金。
            auditService.appendLog(null, "LINE_WITHDRAW_PAYOUT_BLOCKED", BIZ_LINE_WITHDRAW,
                    String.valueOf(requestId),
                    "平台资金池备付守卫未装配，拒绝打款（保留原状态）");
            return toDto(requireRequest(requestId));
        }
        // 与商户链同一把渠道 gate 锁：gate+markPaying 原子化，PAYING 计入在途作预留。
        String gateLockKey = "platform-fund:gate:"
                + String.valueOf(pending.getPayChannel()).trim().toUpperCase(Locale.ROOT);
        if (!distributedLockService.tryLock(gateLockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "打款处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> gateHeartbeat =
                distributedLockService.startHeartbeat(gateLockKey, 60);
        LineWithdrawRequest paying;
        try {
            long fee = pending.getFeeCents() == null ? 0L : pending.getFeeCents();
            long amount = pending.getAmountCents() == null ? 0L : pending.getAmountCents();
            long netCents = Math.max(0L, amount - fee);
            Optional<String> blocked = platformFundService.gateLinePayout(
                    pending.getPayChannel(), netCents, requestId);
            if (blocked.isPresent()) {
                auditService.appendLog(null, "LINE_WITHDRAW_PAYOUT_BLOCKED", BIZ_LINE_WITHDRAW,
                        String.valueOf(requestId),
                        "备付不足跳过打款（保留原状态，充值登记后重试）；金额(分)=" + netCents
                                + "；原因=" + blocked.get());
                return toDto(requireRequest(requestId));
            }
            paying = self.markPaying(requestId);
        } finally {
            distributedLockService.stopHeartbeat(gateHeartbeat);
            distributedLockService.unlock(gateLockKey);
        }
        LineWithdrawPayoutService.PayoutResult result;
        try {
            result = payoutService.payout(paying, manager, account);
        } catch (PayoutChannel.PayeeIncompatibleException | ResponseStatusException e) {
            self.finalizeFromChannel(requestId, false, paying.getPayChannel(), null,
                    "收款账户信息不可用（" + e.getMessage() + "），已解冻，请重新申请提现", true);
            return toDto(requireRequest(requestId));
        }
        return self.finalizePayout(requestId, result);
    }

    /** 打款前确定失败终态化：CAS 抢到才按原状态释冻（APPROVED 已冻结、FAILED 已释放）。 */
    @Transactional
    public LineWithdrawRequestDto failBeforePayoutTx(long requestId, String previousStatus,
                                                     String message) {
        if (withdrawMapper.failBeforePayout(requestId, Instant.now(), message) == 0) {
            return toDto(requireRequest(requestId));
        }
        LineWithdrawRequest request = requireRequest(requestId);
        if (STATUS_APPROVED.equals(previousStatus)) {
            lineWalletService.releaseFrozen(request.getManagerId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(requestId), "提现打款前校验失败释放");
        }
        auditService.appendLog(null, "LINE_WITHDRAW_PAYOUT_PRECHECK_FAILED", BIZ_LINE_WITHDRAW,
                String.valueOf(requestId), message);
        return toDto(request);
    }

    /** 打款前限额复查（同商户链：跨日/他人先占/限额调低时申请时结论失效）。 */
    private void validatePayoutLimits(LineWithdrawRequest request, PayoutAccount account) {
        if (account == null || account.getChannel() == null
                || "MOCK".equalsIgnoreCase(request.getPayChannel())) {
            return;
        }
        Instant start = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant();
        long amountCents = value(request.getAmountCents());
        long selfCounted = request.getCreatedAt() != null && !request.getCreatedAt().isBefore(start)
                && Set.of("PENDING_REVIEW", STATUS_APPROVED, "PAYING", "PAID")
                .contains(request.getStatus()) ? amountCents : 0L;
        PayoutChannel channel = payoutChannelRegistry.find(account.getChannel()).orElse(null);
        if (channel == null) {
            // 渠道未注册 fail-closed：跳过限额复查等于无限额放行到打款步。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "打款通道未注册，拒绝打款（保留原状态）：" + account.getChannel());
        }
        PayoutChannelLimits opsLimits = new PayoutChannelLimits(
                policy.lineMaxAmountCents(), 0L, policy.lineDailyLimitCents());
        PayoutChannelLimits limits = channel.channelLimits().effective(opsLimits);
        if (limits.hasSingleLimit() && amountCents > limits.singleCents()) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    channel.channel() + " 单笔提现上限 " + yuan(limits.singleCents()) + " 元（打款前复查）");
        }
        if (limits.hasPerPayeeDailyLimit()) {
            long payeeUsed = payoutAccountService
                    .sumPaidAmountByPayeeIdentitySince(account, start) - selfCounted;
            if (payeeUsed + amountCents > limits.perPayeeDailyCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        "该收款人今日已提现 " + yuan(Math.max(0, payeeUsed)) + " 元，"
                                + channel.channel() + " 单收款人单日上限 "
                                + yuan(limits.perPayeeDailyCents()) + " 元（打款前复查）");
            }
        }
        if (limits.hasDailyTotalLimit()) {
            long channelUsed = payoutAccountService
                    .sumPaidAmountByChannelSince(account.getChannel(), start) - selfCounted;
            if (channelUsed + amountCents > limits.dailyTotalCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        channel.channel() + " 今日额度已用尽（打款前复查），请明日再试");
            }
        }
        long dailyLimit = policy.lineDailyLimitCents();
        if (dailyLimit > 0) {
            long used = withdrawMapper.sumAmountByManagerSince(request.getManagerId(), start)
                    - selfCounted;
            if (used + amountCents > dailyLimit) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        "超过单日提现限额（打款前复查）");
            }
        }
    }

    /**
     * V308：取本次提现单的收款账户快照源。
     *
     * <p>优先级：① 单据上的 {@code payout_account_id}（申请时用的那个，最准确）
     * → ② 主体默认账户（V308 前的存量单无 id 时的兜底）。
     *
     * <p>⚠️ <b>不按快照内容出款</b>：快照的 {@code payee_*} 列只用于展示与对账，
     * 真实出款必须解密账户密文（快照里没有明文）。
     */
    private PayoutAccount resolveSnapshotAccount(LineWithdrawRequest request) {
        String ownerId = String.valueOf(request.getManagerId());
        if (request.getPayoutAccountId() != null) {
            PayoutAccount snapshot = payoutAccountMapper.findByAccountId(request.getPayoutAccountId())
                    .orElseThrow(() -> new IllegalStateException(
                            "申请时收款账户已被删除，已解冻，请重新绑定收款账户后重新申请提现"));
            if (!PayoutConstants.PAYEE_OWNER_LINE_MANAGER.equals(snapshot.getOwnerType())
                    || !ownerId.equals(snapshot.getOwnerId())) {
                throw new IllegalStateException("收款账户归属与线长不一致，已解冻，请重新申请提现");
            }
            if (request.getPayChannel() != null && !request.getPayChannel().isBlank()
                    && !"MOCK".equalsIgnoreCase(request.getPayChannel())
                    && !request.getPayChannel().equalsIgnoreCase(snapshot.getChannel())) {
                throw new IllegalStateException("收款账户渠道与提现单不一致，已解冻，请重新申请提现");
            }
            if (request.getPayeeAccountName() != null && !request.getPayeeAccountName().isBlank()
                    && !request.getPayeeAccountName().trim().equals(
                    snapshot.getAccountName() == null ? "" : snapshot.getAccountName().trim())) {
                throw new IllegalStateException("收款账户户名与申请快照不一致，已解冻，请重新申请提现");
            }
            return snapshot;
        }
        PayoutAccount fallback = payoutAccountService.resolveForApply(
                PayoutConstants.PAYEE_OWNER_LINE_MANAGER, ownerId, null);
        if (request.getPayChannel() != null && !request.getPayChannel().isBlank()
                && !"MOCK".equalsIgnoreCase(request.getPayChannel())
                && !request.getPayChannel().equalsIgnoreCase(fallback.getChannel())) {
            throw new IllegalStateException("默认收款账户渠道与提现单不一致，已解冻，请重新申请提现");
        }
        return fallback;
    }

    @Transactional
    public LineWithdrawRequest markPaying(long requestId) {
        LineWithdrawRequest request = requireRequest(requestId);
        String previousStatus = request.getStatus();
        // 🔴 不再允许 PAYING → PAYING（2026-10-21 与商户链同形镜像）：那等于「本地拦不住
        //    重复出款，只剩渠道幂等键」。提现锁租约 60s 且无看门狗，渠道 I/O 挂过 60s 后
        //    第二个请求能拿到锁并重入这里。
        //    陈旧 PAYING 没有合法调用方（三个 executePayout 入口进来的状态只可能是
        //    APPROVED 或 FAILED：审核 :202 / 自动通过 :340 写 APPROVED，payout 门是 APPROVED/FAILED），
        //    它的正确处置是 failStalePayingWithdraws：先查渠道终态，MOCK 才置 FAILED 后走 payout 重试，
        //    真实渠道查不到终态则保持 PAYING 转人工核对。
        if (!Set.of(STATUS_APPROVED, "FAILED").contains(previousStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可打款");
        }
        Instant now = Instant.now();
        // 条件 UPDATE 抢出款权：单据没有 @Version，读-改-写之间有窗口；
        // 抢不到（0 行）说明并发方已把状态推走，此时向渠道转账就是重复出款。
        if (withdrawMapper.claimForPayout(requestId, previousStatus, now) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该提现单已有出款在进行中，请稍后刷新查看结果");
        }
        request.setStatus("PAYING");
        request.setUpdatedAt(now);
        if ("FAILED".equals(previousStatus)) {
            // FAILED 落账时已释放冻结；重试打款前需重新冻结，保证 PAID consumeFrozen 口径
            lineWalletService.freezeForWithdraw(request.getManagerId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(request.getRequestId()), "重试打款重新冻结");
        }
        return request;
    }

    @Transactional
    public LineWithdrawRequestDto finalizePayout(long requestId, LineWithdrawPayoutService.PayoutResult result) {
        if (result.awaitingUserConfirm()) {
            // 确认收款：渠道已锁资金。不落终态、不解冻；条件更新抢到才存票据，
            // 票据 key=渠道单号(idem_key) 与 confirmTicket 读取侧同键。
            LineWithdrawRequest request = requireRequest(requestId);
            Instant now = Instant.now();
            if (withdrawMapper.markAwaitingUserConfirm(requestId, now, result.payChannel(),
                    result.payoutRef(), trim(result.message())) == 0) {
                return toDto(requireRequest(requestId));
            }
            if (confirmTicketStore == null) {
                // 票据无处存 = 线长拿不到确认入口；保持 PAYING 转人工/查单，绝不解冻。
                log.error("line withdraw awaiting confirm but ticket store missing requestId={}", requestId);
                if (opsExceptionService != null) {
                    // 类型码 ≤32（ops_exception.exception_type varchar(32)）：原 36 字符超长会让 report INSERT 抛错。
                    opsExceptionService.report("LINE_WITHDRAW_TICKET_MISSING", "CRITICAL",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                            "LW:" + requestId, "线长提现待确认但票据存储未装配",
                            "requestId=" + requestId + "：保持 PAYING 待查单/人工核对，禁止解冻");
                }
                return toDto(requireRequest(requestId));
            }
            confirmTicketStore.save(LineWithdrawPayoutService.billNoOf(request),
                    new PayoutConfirmTicketStore.Ticket(
                            requestId, result.payChannel(), result.confirmPackage(),
                            now.plusSeconds(24 * 3600)));
            return toDto(requireRequest(requestId));
        }
        // 2026-12-12：资金池登记已下沉到 finalizeFromChannel（终态汇聚点）。
        // 放在这里会漏掉「超时查单收口」那条入口（单据 PAID、钱包已扣、资金池不记 ⇒ 备付虚高）。
        self.finalizeFromChannel(requestId, result.success(), result.payChannel(),
                result.payoutRef(), result.message(), result.channelRejected());
        return toDto(requireRequest(requestId));
    }

    /** 立即打款与超时查单共用的终态汇聚点。 */
    @Transactional
    public boolean finalizeFromChannel(long requestId, boolean success, String payChannel,
                                       String channelOrderNo, String message) {
        return self.finalizeFromChannel(requestId, success, payChannel, channelOrderNo, message, false);
    }

    /**
     * @param channelRejected 渠道<b>明确拒绝</b>（可确定未出款）：落 FAILED 时写入标记列，
     *                        重试入口据此拦截同号重试（2026-12-02 二审 P2，V543）。
     */
    @Transactional
    public boolean finalizeFromChannel(long requestId, boolean success, String payChannel,
                                       String channelOrderNo, String message, boolean channelRejected) {
        LineWithdrawRequest request = requireRequest(requestId);
        if (!"PAYING".equals(request.getStatus())) {
            return false;
        }
        Instant now = Instant.now();
        String status = success ? "PAID" : "FAILED";
        String ref = channelOrderNo != null && !channelOrderNo.isBlank()
                ? channelOrderNo : request.getPayoutRef();
        String note = trim(message);
        // CONCURRENCY: 条件 UPDATE 是回调/查单/立即打款并发时唯一终态闸，0 行即放弃资金动作。
        if (withdrawMapper.finalizeIfPaying(requestId, status, now, payChannel, ref, note) == 0) {
            return false;
        }
        // 2026-12-02（V543）：明确拒绝独立落标记（不动 finalizeIfPaying 签名）
        if (!success && channelRejected) {
            withdrawMapper.markChannelRejected(requestId);
        }
        long feeCents = request.getFeeCents() == null ? 0L : request.getFeeCents();
        if (success) {
            lineWalletService.consumeFrozenSplit(
                    request.getManagerId(),
                    WithdrawFeeCalculator.netPayoutCents(request.getAmountCents(), feeCents),
                    feeCents,
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现打款成功");
        } else {
            lineWalletService.releaseFrozen(request.getManagerId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现打款失败释放");
        }
        if (confirmTicketStore != null) {
            confirmTicketStore.clear(LineWithdrawPayoutService.billNoOf(request));
        }
        auditService.appendLog(0L,
                success ? "LINE_WITHDRAW_PAYOUT_CONFIRMED" : "LINE_WITHDRAW_PAYOUT_CHANNEL_FAILED",
                BIZ_LINE_WITHDRAW, String.valueOf(requestId),
                "渠道终态=" + status + "；渠道单号=" + ref + "；" + note);
        if (success && platformFundService != null) {
            // 2026-12-09 复审 #15：打款成功后登记平台资金池流出（与商户侧 CB-033 同构）。
            // 🔴 必须落在**终态汇聚点**：立即打款 / 渠道回调 / 超时查单三条入口都经这里，
            // 早前放在 finalizePayout 漏掉了「查单收口」（单据 PAID、钱包已扣、资金池不记 ⇒ 备付虚高，
            // 且 balance vs Σflow 恒等式查不出来）。
            // 台账坏了绝不能否认已发生的打款事实：记流水走静默版本，按 refType+refId 幂等。
            long amount = request.getAmountCents() == null ? 0L : request.getAmountCents();
            // 与商户侧同口径挂 afterCommit：资金池流水独立提交，终态事务回滚时
            // 不得出现 PAID 没落库而台账已扣钱；无事务同步时直接登记。
            long netCents = Math.max(0L, amount - feeCents);
            if (org.springframework.transaction.support.TransactionSynchronizationManager
                    .isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager
                        .registerSynchronization(
                                new org.springframework.transaction.support.TransactionSynchronization() {
                                    @Override
                                    public void afterCommit() {
                                        platformFundService.recordLinePayoutQuietly(
                                                payChannel, netCents, requestId);
                                    }
                                });
            } else {
                platformFundService.recordLinePayoutQuietly(payChannel, netCents, requestId);
            }
        }
        return true;
    }

    /** 渠道查单只裁决终态；查不到、处理中或异常都保持 PAYING。 */
    private boolean payoutQueryClosure(LineWithdrawRequest request, String idemKey) {
        if (idemKey == null || idemKey.isBlank()) {
            return false;
        }
        try {
            Optional<PayoutChannel.BillState> state = payoutChannelRegistry.find(request.getPayChannel())
                    .flatMap(channel -> channel.queryBill(idemKey));
            if (state.isEmpty()) {
                return false;
            }
            PayoutChannel.BillState bill = state.get();
            if ((bill.success() || bill.failed()) && !verifyQueryBill(request, bill)) {
                return false;
            }
            if (bill.success()) {
                return self.finalizeFromChannel(request.getRequestId(), true, request.getPayChannel(),
                        bill.channelOrderNo(), "查单确认已到账");
            }
            if (bill.failed()) {
                // 2026-12-02（三审 P2）：查单确认渠道终态失败 = 明确拒绝 ⇒ 置 channelRejected（与商户链同构）
                return self.finalizeFromChannel(request.getRequestId(), false, request.getPayChannel(),
                        bill.channelOrderNo(), "查单确认渠道终态=" + bill.rawState() + "（" + bill.detail() + "）", true);
            }
        } catch (RuntimeException e) {
            log.warn("payout query closure failed requestId={} err={}", request.getRequestId(), e.toString());
        }
        return false;
    }

    /** 查单终态双核（同商户侧 verifyQueryBill/回调）：金额=净额、收款人（返回时）=快照账户。 */
    private boolean verifyQueryBill(LineWithdrawRequest request, PayoutChannel.BillState bill) {
        long fee = request.getFeeCents() == null ? 0L : request.getFeeCents();
        long amount = request.getAmountCents() == null ? 0L : request.getAmountCents();
        long netCents = Math.max(0L, amount - fee);
        boolean wechat = "WECHAT".equalsIgnoreCase(request.getPayChannel());
        if ((wechat && bill.amountCents() == null)
                || (bill.amountCents() != null && bill.amountCents() != netCents)) {
            auditService.appendLog(null, "WECHAT_PAYOUT_NOTIFY_MISMATCH", BIZ_LINE_WITHDRAW,
                    String.valueOf(request.getRequestId()),
                    "查单金额核验不通过，保持 PAYING 待人工核对 state=" + bill.rawState());
            return false;
        }
        if (bill.payeeAccountNo() != null && !bill.payeeAccountNo().isBlank()) {
            String expected = null;
            try {
                expected = payoutAccountService.resolveForPayout(
                        resolveSnapshotAccount(request)).accountNoPlain;
            } catch (RuntimeException e) {
                log.warn("line payout query payee resolve failed requestId={} err={}",
                        request.getRequestId(), e.toString());
            }
            if (expected == null || !expected.equals(bill.payeeAccountNo().trim())) {
                auditService.appendLog(null, "WECHAT_PAYOUT_NOTIFY_MISMATCH", BIZ_LINE_WITHDRAW,
                        String.valueOf(request.getRequestId()),
                        "查单收款人核验不通过，保持 PAYING 待人工核对 state=" + bill.rawState());
                return false;
            }
        }
        return true;
    }

    public record PayoutGate(LineWithdrawRequestDto dto, boolean shouldPayout, long requestId) {
        static PayoutGate done(LineWithdrawRequestDto dto) {
            return new PayoutGate(dto, false, dto.requestId() == null ? 0L : dto.requestId());
        }

        static PayoutGate needPayout(LineWithdrawRequestDto dto) {
            return new PayoutGate(dto, true, dto.requestId());
        }
    }

    /** 打款卡 PAYING 的超时阈值：超过即由对账调度兜底处置（H38；真实渠道转人工，MOCK 自动失败）。 */
    static final long PAYING_TIMEOUT_MINUTES = 60;

    /**
     * PAYING 超过 {@link #PAYING_TIMEOUT_MINUTES} 分钟的提现单兜底处置：
     * 先在事务外向渠道查单，命中终态立即收口；查不到时 MOCK 置 FAILED 并解冻，
     * 真实渠道保持 PAYING 转人工，禁止把结果不确定当成失败。
     *
     * @return 本次推进到终态的单数
     */
    public int failStalePayingWithdraws() {
        Instant cutoff = Instant.now().minus(PAYING_TIMEOUT_MINUTES, java.time.temporal.ChronoUnit.MINUTES);
        List<LineWithdrawRequest> stale =
                withdrawMapper.findByStatusAndUpdatedAtBefore("PAYING", cutoff);
        int progressed = 0;
        for (LineWithdrawRequest staleRequest : stale) {
            try {
                if ("PAYING".equals(staleRequest.getStatus())
                        && payoutQueryClosure(staleRequest, staleRequest.getIdemKey())) {
                    progressed++;
                    continue;
                }
                if (self.failSingleStalePaying(staleRequest.getRequestId())) {
                    progressed++;
                }
            } catch (Exception e) {
                log.warn("stale PAYING line withdraw sweep failed requestId={} err={}",
                        staleRequest.getRequestId(), e.toString());
            }
        }
        return progressed;
    }

    @Transactional
    public boolean failSingleStalePaying(long requestId) {
        return runWithLineWalletLock(requireRequest(requestId).getManagerId(), () -> {
            LineWithdrawRequest request = requireRequest(requestId);
            if (!"PAYING".equals(request.getStatus())) {
                return false;
            }
            // F3 判据单点化（P3-1b）：真实渠道回执丢失时自动置 FAILED = 双重支出，禁止
            if (!WithdrawPayoutPolicy.mayAutoFailOnPayingTimeout(request.getPayChannel())) {
                log.warn("stale PAYING line withdraw on real channel left for manual reconciliation requestId={} channel={}",
                        requestId, request.getPayChannel());
                // 2026-12-02（三审 P1，与商户链同构）：真实渠道回执丢失落异常卡点（dedupScope 按单去重，
                // 不借位 order_id 避免撞 V215 ops_exception_order_id_fkey 外键）。已有 OPEN 卡点时抑制每 10 分钟重复写审计。
                String dedupScope = "LW:" + requestId;
                boolean alreadyOpen = opsExceptionService != null
                        && opsExceptionService.hasOpen("LINE_WITHDRAW_PAYING_MANUAL", dedupScope);
                if (opsExceptionService != null) {
                    opsExceptionService.report("LINE_WITHDRAW_PAYING_MANUAL", "CRITICAL",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                            dedupScope,
                            "线长真实渠道提现卡在打款中，需人工核对",
                            "requestId=" + requestId + " manager=" + request.getManagerId()
                                    + " amountCents=" + request.getAmountCents()
                                    + " channel=" + request.getPayChannel()
                                    + " idemKey=" + request.getIdemKey()
                                    + "：真实渠道回执丢失禁止自动置 FAILED，请到渠道后台核对后人工收口");
                }
                if (!alreadyOpen) {
                    auditService.appendLog(0L, "LINE_WITHDRAW_PAYOUT_STALE_MANUAL", BIZ_LINE_WITHDRAW,
                            String.valueOf(requestId),
                            WithdrawPayoutPolicy.payingTimeoutManualNote(request.getPayChannel(), request.getAmountCents()));
                }
                return false;
            }
            String message = WithdrawPayoutPolicy.payingTimeoutFailMessage(PAYING_TIMEOUT_MINUTES);
            if (withdrawMapper.finalizeIfPaying(requestId, "FAILED", Instant.now(), request.getPayChannel(),
                    request.getPayoutRef(), message) == 0) {
                return false;
            }
            request.setStatus("FAILED");
            request.setPayoutMessage(message);
            request.setUpdatedAt(Instant.now());
            lineWalletService.releaseFrozen(request.getManagerId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现打款超时释放");
            auditService.appendLog(0L, "LINE_WITHDRAW_PAYOUT_TIMEOUT", BIZ_LINE_WITHDRAW,
                    String.valueOf(requestId),
                    WithdrawPayoutPolicy.payingTimeoutAutoNote(request.getAmountCents()));
            return true;
        });
    }

    private void validateAmount(long managerId, long amountCents, PayoutAccount payeeAccount) {
        if (amountCents < policy.lineMinAmountCents()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "最低提现 " + (policy.lineMinAmountCents() / 100.0) + " 元");
        }
        // V307 补单笔上限：原先线长侧只有下限+单日，运营手工输大额无代码层拦截
        if (policy.lineMaxAmountCents() > 0 && amountCents > policy.lineMaxAmountCents()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单笔提现上限 " + (policy.lineMaxAmountCents() / 100.0) + " 元");
        }
        long activeDevices = deviceMapper.selectCount(Wrappers.<LineDevice>lambdaQuery()
                .eq(LineDevice::getManagerId, managerId)
                .and(w -> w.isNull(LineDevice::getStatus)
                        .or()
                        .eq(LineDevice::getStatus, "ACTIVE")
                        .or()
                        .eq(LineDevice::getStatus, "BOUND")));
        if (activeDevices <= 0) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "未绑定柜机，禁止提现（请先完成地推柜机绑定）");
        }
        LineWalletAccount account = lineWalletService.ensureAccount(managerId);
        long available = value(account.getBalanceCents()) - value(account.getFrozenCents());
        if (available < amountCents) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "可用余额不足");
        }
        Instant start = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant();
        long used = withdrawMapper.sumAmountByManagerSince(managerId, start);
        // 2026-12-09 复审 #13：0 = 不限制（WithdrawPolicyResolver:24 口径），与商户侧同款守卫
        long dailyLimit = policy.lineDailyLimitCents();
        if (dailyLimit > 0 && used + amountCents > dailyLimit) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "超过单日提现限额");
        }
        validateChannelLimits(payeeAccount, amountCents, start);
    }

    /**
     * V308：渠道维度限额校验，语义与商户侧完全一致（单笔 / 单收款人单日 / 单通道当日总额）。
     *
     * <p>🔴 <b>为什么线长侧也要有</b>：线长默认渠道是微信，而微信单笔默认上限只有 ¥200
     * （{@code WeChatPayoutChannel.channelLimits()}）。若不校验，运营给线长批 ¥500 的提现
     * 会在渠道侧被拒 ⇒ 单子卡PAYING 转人工。提前拦才能给出「单笔不能超 ¥200」的明确提示。
     *
     * <p>⚠️ <b>「单通道当日总额」是全平台共享池</b>：微信那个 5 万/日限制的是
     * <b>整个商户号</b>，商户提现与线长提现<b>共用</b>同一个池子。
     * 因此这里查的是该通道<b>所有主体</b>的当日累计（商户单+ 线长单都算）。
     */
    private void validateChannelLimits(PayoutAccount payeeAccount, long amountCents, Instant dayStart) {
        if (payeeAccount == null || payeeAccount.getChannel() == null) {
            return;
        }
        PayoutChannel channel = payoutChannelRegistry.find(payeeAccount.getChannel()).orElse(null);
        if (channel == null) {
            return;
        }
        PayoutChannelLimits opsLimits = new PayoutChannelLimits(
                policy.lineMaxAmountCents(), 0L, policy.lineDailyLimitCents());
        PayoutChannelLimits limits = channel.channelLimits().effective(opsLimits);

        if (limits.hasSingleLimit() && amountCents > limits.singleCents()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    channel.channel() + " 单笔提现上限 " + yuan(limits.singleCents())
                            + " 元（渠道额度限制，超出请分次提现或改用其它通道）");
        }
        if (limits.hasPerPayeeDailyLimit() && payeeAccount.getAccountId() != null) {
            long payeeUsed = payoutAccountService.sumPaidAmountByPayeeIdentitySince(payeeAccount, dayStart);
            if (payeeUsed + amountCents > limits.perPayeeDailyCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        "该收款账户今日已提现 " + yuan(payeeUsed) + " 元，"
                                + channel.channel() + " 单收款人单日上限 " + yuan(limits.perPayeeDailyCents())
                                + " 元（超出请明日再试或改用其它通道）");
            }
        }
        if (limits.hasDailyTotalLimit()) {
            long channelUsed = payoutAccountService.sumPaidAmountByChannelSince(
                    payeeAccount.getChannel(), dayStart);
            if (channelUsed + amountCents > limits.dailyTotalCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        channel.channel() + " 今日额度已用尽（已用 " + yuan(channelUsed) + " 元 / 上限 "
                                + yuan(limits.dailyTotalCents()) + " 元），请明日再试或改用其它通道");
            }
        }
    }

    private static String yuan(long cents) {
        return String.format(Locale.ROOT, "%.2f", cents / 100.0);
    }

    private LineWithdrawRequest requireRequest(long requestId) {
        return withdrawMapper.findById(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "提现单不存在"));
    }

    private LineWithdrawRequestDto toDto(LineWithdrawRequest request) {
        LineManager manager = managerMapper.findById(request.getManagerId()).orElse(null);
        return new LineWithdrawRequestDto(
                request.getRequestId(),
                request.getRequestNo(),
                request.getManagerId(),
                manager == null ? null : manager.getManagerName(),
                // 脱敏车道：提现单 DTO（运营列表/本人列表同源）经理电话后端脱敏
                manager == null ? null : com.aicabinet.common.util.PhoneMask.mask(manager.getPhone()),
                request.getAmountCents(),
                request.getStatus(),
                request.getPayChannel(),
                request.getReviewerId(),
                request.getReviewRemark(),
                request.getReviewedAt(),
                request.getPayoutRef(),
                request.getPayoutMessage(),
                request.getPaidAt(),
                request.getCreatedAt(),
                request.getUpdatedAt(),
                request.getFeeCents() == null ? 0L : request.getFeeCents(),
                // V308 收款方快照（payeeAccountNoMask 本身已是掩码，直接透传；永不返回明文）
                request.getPayoutAccountId(),
                request.getPayeeAccountType(),
                request.getPayeeAccountName(),
                request.getPayeeAccountNoMask(),
                request.getPayeeBankName(),
                request.getIdemKey(),
                request.getChannelOrderNo()
        );
    }

    private static String normalizeRequestNo(String requestNo) {
        if (requestNo != null && !requestNo.isBlank()) {
            String no = requestNo.trim();
            if (no.length() > 64) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "requestNo 过长（最多 64 字符）");
            }
            return no;
        }
        return BizIds.nextNumeric();
    }

    private static long value(Long value) {
        return value == null ? 0L : value;
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String lineWalletLockKey(long managerId) {
        return "line:wallet:" + managerId;
    }

    private <T> T runWithLineWalletLock(long managerId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(lineWalletLockKey(managerId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "钱包处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                distributedLockService.startHeartbeat(lineWalletLockKey(managerId), 60);
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.stopHeartbeat(heartbeat);
            distributedLockService.unlock(lineWalletLockKey(managerId));
        }
    }
}

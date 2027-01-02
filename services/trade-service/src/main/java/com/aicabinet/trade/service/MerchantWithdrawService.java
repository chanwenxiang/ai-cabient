package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantWalletAccountDto;
import com.aicabinet.common.dto.MerchantWalletLedgerDto;
import com.aicabinet.common.dto.MerchantWalletOverviewDto;
import com.aicabinet.common.dto.MerchantWithdrawRequestDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.config.MerchantWithdrawProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantWalletAccount;
import com.aicabinet.trade.domain.MerchantWalletLedger;
import com.aicabinet.trade.domain.MerchantWalletAdjustHold;
import com.aicabinet.trade.domain.MerchantWithdrawRequest;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantWalletAdjustHoldMapper;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.payout.PayoutChannel;
import com.aicabinet.trade.payout.PayoutChannelLimits;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import com.aicabinet.trade.payout.PayoutConfirmTicketStore;
import com.aicabinet.trade.payout.PayoutConstants;
import com.aicabinet.trade.payout.WeChatTransferClient;
import com.aicabinet.trade.support.CsvCells;
import com.aicabinet.trade.util.BizIds;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class MerchantWithdrawService {
    private static final Logger log = LoggerFactory.getLogger(MerchantWithdrawService.class);

    private static final String PERM_OPS_MERCHANT_WITHDRAW_REVIEW = "ops:merchant-withdraw:review";
    private static final String PERM_OPS_MERCHANT_WITHDRAW_LIST = "ops:merchant-withdraw:list";
    private static final String MERCHANT_WITHDRAW_REVIEW = "MERCHANT_WITHDRAW_REVIEW";
    private static final String PERM_OPS_FINANCE_VIEW = "ops:finance:view";
    /** 安全路2：欠款名单导出必须双码 AND（导出码 + 列表码），与其它导出端点同口径。 */
    private static final String PERM_OPS_FINANCE_EXPORT = "ops:finance:export";
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String WITHDRAW = "WITHDRAW";
    private static final Duration FUNDING_RETRY_DELAY = Duration.ofHours(1);
    /** 备付不足自动重试上限：每小时一次，48 次≈两天；超限转终态 FAILED 走标准失败收尾（防无限循环，WA-034）。 */
    private static final int FUNDING_RETRY_MAX = 48;


    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final MerchantWithdrawRequestMapper withdrawMapper;
    private final MerchantMapper merchantMapper;
    private final MerchantWalletService merchantWalletService;
    private final MerchantWithdrawPayoutService payoutService;
    private final MerchantWithdrawProperties properties;
    private final PayoutAccountService payoutAccountService;
    private final PayoutAccountMapper payoutAccountMapper;
    /** V307：限额/费率解析（运营台配置优先于 yml，运行期生效）。 */
    private final WithdrawPolicyResolver policy;
    /** V308：渠道硬限额（单笔 / 单收款人单日 / 单通道当日总额）。 */
    private final PayoutChannelRegistry payoutChannelRegistry;
    /** V308：T+1 可提现闸门（已入钱包但未到可提现日的金额）。 */
    private final OrderRevenueSplitMapper orderRevenueSplitMapper;
    /** V321 提现资质门禁（实名 + 商户主体资质）。 */
    private final WithdrawEligibilityService withdrawEligibilityService;
    /** CB-033 平台资金池：打款前备付校验 + 打款成功登记流出（测试可传 null 跳过）。 */
    private final PlatformFundService platformFundService;

    /** CB-035：T+1 可提现解锁时刻（小时）读取；null 容忍（测试兜底默认 0 点解锁）。 */
    private final SystemConfigService systemConfigService;
    private final MerchantFeaturePackService merchantFeaturePackService;
    /** CB-086：欠款账龄（钱包列表补「账龄」列；仅余额为负时查）。 */
    private final MerchantWalletArrearsService walletArrearsService;
    private final MerchantScopeService merchantScopeService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final ApprovalWorkflowService approvalWorkflowService;

    /** 2026-12-02（二审 P2）：真实渠道提现卡 PAYING 进异常卡点（可选注入，避免动 20 参构造器与全部测试）。 */
    private OpsExceptionService opsExceptionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }

    /** V605 大额调账冻结待审单（setter 可选注入，避免动构造器与既有单测；生产必注入，缺失时大额调账 fail-closed）。 */
    private MerchantWalletAdjustHoldMapper adjustHoldMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdjustHoldMapper(MerchantWalletAdjustHoldMapper adjustHoldMapper) {
        this.adjustHoldMapper = adjustHoldMapper;
    }
    /** MA-407 确认收款模式：待用户确认票据（24h UX 凭证，放 Redis）。 */
    private final PayoutConfirmTicketStore confirmTicketStore;
    /** 服务号资金通知：提现成功/终态失败；null 容忍（既有单测不关心通知）。 */
    private final NotificationService notificationService;
    private final OpsUserMerchantMapper userMerchantRepository;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final MerchantWithdrawService self;

    /** ⑤ 上级商户代发起提现时的管理员校验（可选注入；缺失时代发起 fail-closed）。 */
    private MerchantPayoutAccountService merchantPayoutAccountService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantPayoutAccountService(MerchantPayoutAccountService merchantPayoutAccountService) {
        this.merchantPayoutAccountService = merchantPayoutAccountService;
    }

    private static final String BIZ_MERCHANT_WITHDRAW = "MERCHANT_WITHDRAW";
    private static final String BIZ_WALLET_ADJUST = "MERCHANT_WALLET_ADJUST";
    /** 调账流水的 refType（与提现生命周期 WITHDRAW 区分；uk_wallet_ledger_ref 对本类型生效）。 */
    private static final String ADJUST_REF_TYPE = "OPS_ADJUST";
    public MerchantWithdrawService(MerchantWithdrawRequestMapper withdrawMapper,
                                   MerchantMapper merchantMapper,
                                   MerchantWalletService merchantWalletService,
                                   MerchantWithdrawPayoutService payoutService,
                                   MerchantWithdrawProperties properties,
                                   PayoutAccountService payoutAccountService,
                                   PayoutAccountMapper payoutAccountMapper,
                                   MerchantFeaturePackService merchantFeaturePackService,
                                   MerchantWalletArrearsService walletArrearsService,
                                   MerchantScopeService merchantScopeService,
                                   PermissionService permissionService,
                                   AdminAuditService auditService,
                                   DistributedLockService distributedLockService,
                                   ApprovalWorkflowService approvalWorkflowService,
                                   WithdrawPolicyResolver policy,
                                   PayoutChannelRegistry payoutChannelRegistry,
                                   OrderRevenueSplitMapper orderRevenueSplitMapper,
                                   WithdrawEligibilityService withdrawEligibilityService,
                                   PlatformFundService platformFundService,
                                   SystemConfigService systemConfigService,
                                   PayoutConfirmTicketStore confirmTicketStore,
                                   NotificationService notificationService,
                                   OpsUserMerchantMapper userMerchantRepository,
                                   @Lazy MerchantWithdrawService self) {
        this.withdrawMapper = withdrawMapper;
        this.merchantMapper = merchantMapper;
        this.merchantWalletService = merchantWalletService;
        this.payoutService = payoutService;
        this.properties = properties;
        this.payoutAccountService = payoutAccountService;
        this.payoutAccountMapper = payoutAccountMapper;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.walletArrearsService = walletArrearsService;
        this.merchantScopeService = merchantScopeService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.approvalWorkflowService = approvalWorkflowService;
        this.policy = policy;
        this.payoutChannelRegistry = payoutChannelRegistry;
        this.orderRevenueSplitMapper = orderRevenueSplitMapper;
        this.withdrawEligibilityService = withdrawEligibilityService;
        this.platformFundService = platformFundService;
        this.systemConfigService = systemConfigService;
        this.confirmTicketStore = confirmTicketStore;
        this.notificationService = notificationService;
        this.userMerchantRepository = userMerchantRepository;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public PageResult<MerchantWalletAccountDto> listAccounts(Long operatorId, String keyword, int page, int size,
                                                             boolean onlyNegative) {
        permissionService.requireAnyPermission(operatorId,
                PERM_OPS_MERCHANT_WITHDRAW_LIST, PERM_OPS_FINANCE_VIEW, "ops:merchant:list");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        if (allowed.isEmpty()) {
            return new PageResult<>(List.of(), p, s, 0);
        }
        // CB-086：欠款名单——先按负余额账户收窄到商户 id 集，再走原有「权限范围 + 关键字」查询，
        // 保证分页/总数与其它 tab 同源（不是前端过滤当前页）。
        if (onlyNegative) {
            Set<String> negativeIds = walletArrearsService.negativeAccounts().stream()
                    .map(MerchantWalletArrearsService.Arrears::merchantId)
                    .filter(allowed::contains)
                    .collect(java.util.stream.Collectors.toSet());
            if (negativeIds.isEmpty()) {
                return new PageResult<>(List.of(), p, s, 0);
            }
            allowed = negativeIds;
        }
        LambdaQueryWrapper<Merchant> q = new LambdaQueryWrapper<>();
        q.in(Merchant::getMerchantId, allowed);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            q.and(w -> w.like(Merchant::getMerchantId, kw)
                    .or().like(Merchant::getMerchantName, kw)
                    .or().like(Merchant::getContactPhone, kw));
        }
        q.orderByAsc(Merchant::getMerchantId);
        Page<Merchant> result = merchantMapper.selectPage(new Page<>(p + 1L, s), q);
        List<MerchantWalletAccountDto> items = result.getRecords().stream().map(this::toAccountDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public List<MerchantWalletLedgerDto> ledgers(Long operatorId, String merchantId, int limit) {
        permissionService.requireAnyPermission(operatorId,
                PERM_OPS_MERCHANT_WITHDRAW_LIST, PERM_OPS_FINANCE_VIEW, "ops:merchant:list");
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        requireMerchant(merchantId);
        return merchantWalletService.listRecentLedger(merchantId, limit).stream()
                .map(this::toLedgerDto)
                .toList();
    }

    /**
     * 运营调账。§04#1（2026-12-06，清单「事务先开、锁后取」/ 自身规则 MA-276「锁必须在事务之外」）：
     * 本方法**刻意不带** {@code @Transactional}。旧形态是「事务包住锁」：事务先开、
     * {@code runWithMerchantWalletLock} 在事务内取锁，解锁发生在提交前 ⇒ 并发方拿到锁读到
     * 未提交的调账流水。修法对齐 {@link #cancelFailed}（AU-007 ①）同款：锁最外层，
     * 事务体经 {@code self} 代理进 {@link #adjustLocked}。
     *
     * <p>2026-12-15 审查 P1-1：新增必填幂等键 {@code requestNo}（CB-089）。原先每次调账都
     * {@code BizIds.nextNumeric()} 生成新流水号，网关 5xx / 浏览器超时后运营原样重试就是第二笔
     * 真实记账，且两笔在审计里都合法。键由前端每次打开调账弹窗生成、重试复用。
     */
    public MerchantWalletAccountDto adjust(Long operatorId, String merchantId, long amountCents, String remark,
                                          String requestNo) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:adjust");
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        requireMerchant(merchantId);
        if (amountCents == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调账金额不能为 0");
        }
        String no = requireAdjustRequestNo(requestNo);
        return runWithMerchantWalletLock(merchantId,
                () -> self.adjustLocked(operatorId, merchantId, amountCents, remark, no));
    }

    /**
     * 调账幂等键校验：必填、不截断（CB-089）。截断会让两个不同意图撞成同一个键 ⇒ 第二笔被
     * 当成重放静默吞掉，比不幂等更坏。
     */
    private static String requireAdjustRequestNo(String requestNo) {
        String no = requestNo == null ? "" : requestNo.trim();
        if (no.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "缺少调账幂等键 requestNo（重试须复用同一键）");
        }
        if (no.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "requestNo 过长（最多 64 字符）");
        }
        return no;
    }

    /**
     * §04#1：调账事务体。只在持有钱包锁后进入；必须经 {@code self.} 调用才走代理。
     *
     * <p>幂等口径（CB-089）：同键同商户同金额 ⇒ 回放（不重复记账、不重复起审批）；同键但金额
     * 不同 ⇒ 409（让运营换键，不静默吞）。回放判定走钱包流水的 (refType, refId) 查重，
     * DB 侧由 {@code uk_wallet_ledger_ref}（V388，ref_type<>'WITHDRAW'）兜并发。
     */
    @Transactional
    public MerchantWalletAccountDto adjustLocked(Long operatorId, String merchantId, long amountCents, String remark,
                                                String requestNo) {
        // CONCURRENCY: 调用方 adjust() 在事务外经 runWithMerchantWalletLock(merchantId) 按商户串行，
        // 事务体仅经 self 代理进入；记账走 creditIfAbsent/debitIfAbsent 的 (refType, refId) 唯一键幂等。
        String note = remark == null || remark.isBlank() ? "运营调账" : remark.trim();
        // 回放判定先于记账：命中同键即不落第二笔流水。
        var replay = merchantWalletService.findLedgerByRef(merchantId, ADJUST_REF_TYPE, requestNo);
        if (replay.isPresent()) {
            long hit = value(replay.get().getAmountCents());
            if (hit != amountCents) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该 requestNo 已用于另一笔调账（金额不同），请重新发起并更换 requestNo");
            }
            return toAccountDto(requireMerchant(merchantId));
        }
        boolean applied = amountCents > 0
                ? merchantWalletService.creditIfAbsent(merchantId, amountCents, "ADJUST", ADJUST_REF_TYPE, requestNo, note)
                : merchantWalletService.debitIfAbsent(merchantId, -amountCents, "ADJUST", ADJUST_REF_TYPE, requestNo, note);
        if (!applied) {
            // 并发同键：另一方刚落下流水。金额已在上面查重分支核对过，这里按回放处理。
            return toAccountDto(requireMerchant(merchantId));
        }
        long freezeThreshold = policy.merchantAdjustFreezeThresholdCents();
        boolean freezePendingReview = freezeThreshold > 0
                && Math.abs(amountCents) > freezeThreshold;
        if (freezePendingReview) {
            // V605：大额调账先冻结待审，终审通过解冻、驳回反向冲正（reviewAdjustment）。
            // 正调账入账后冻结同额（可用余额不变、不可提现）；负调账已扣减，驳回时补回。
            // 冻结流水 refType 必须 WITHDRAW（uk 豁免多行），refId 用 ADJUST_HOLD 前缀与提现单号区分。
            if (adjustHoldMapper == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "大额调账冻结待审未就绪（hold mapper 未注入），已拒绝落账");
            }
            if (amountCents > 0) {
                merchantWalletService.freezeForWithdraw(merchantId, amountCents,
                        WITHDRAW, adjustHoldRefId(requestNo), "大额调账冻结待审 " + requestNo);
            }
            MerchantWalletAdjustHold hold = new MerchantWalletAdjustHold();
            hold.setRequestNo(requestNo);
            hold.setMerchantId(merchantId);
            hold.setAmountCents(amountCents);
            hold.setStatus(MerchantWalletAdjustHold.STATUS_HELD);
            hold.setOperatorId(operatorId);
            hold.setCreatedAt(Instant.now());
            hold.setUpdatedAt(Instant.now());
            adjustHoldMapper.insert(hold);
        }
        auditService.appendLog(operatorId, BIZ_WALLET_ADJUST, "MERCHANT_WALLET", merchantId,
                "金额(分)=" + amountCents + "；备注=" + note + "；requestNo=" + requestNo
                        + (freezePendingReview ? "；冻结待审" : ""));
        if (freezePendingReview) {
            Merchant merchant = requireMerchant(merchantId);
            // fail-closed：无审批定义时整笔回滚，绝不留「冻结了却无人能审」的孤儿资金。
            // 金额带符号登记（负数=扣减）：分级按绝对值，方向落 signed_amount_cents
            // 供待办展示，不再靠标题解析还原；不传金额则待办金额列为空。
            approvalWorkflowService.startRequired(
                    BIZ_WALLET_ADJUST,
                    requestNo,
                    operatorId,
                    "商户调账 " + merchant.getMerchantName() + " ¥"
                            + yuan(amountCents),
                    amountCents);
        } else if (Math.abs(amountCents) >= policy.merchantReviewThresholdCents()) {
            Merchant merchant = requireMerchant(merchantId);
            approvalWorkflowService.start(
                    BIZ_WALLET_ADJUST,
                    requestNo,
                    operatorId,
                    "商户调账 " + merchant.getMerchantName() + " ¥"
                            + yuan(amountCents),
                    amountCents);
        }
        return toAccountDto(requireMerchant(merchantId));
    }

    @Transactional(readOnly = true)
    public PageResult<MerchantWithdrawRequestDto> listWithdraws(
            Long operatorId, String status, String merchantId, int page, int size) {
        return listWithdraws(operatorId, status, merchantId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<MerchantWithdrawRequestDto> listWithdraws(
            Long operatorId, String status, String merchantId, String keyword,
            int page, int size) {
        permissionService.requireAnyPermission(operatorId,
                PERM_OPS_MERCHANT_WITHDRAW_LIST, PERM_OPS_MERCHANT_WITHDRAW_REVIEW, PERM_OPS_FINANCE_VIEW);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        if (allowed.isEmpty()) {
            return new PageResult<>(List.of(), p, s, 0);
        }
        LambdaQueryWrapper<MerchantWithdrawRequest> q = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            q.eq(MerchantWithdrawRequest::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }
        if (merchantId != null && !merchantId.isBlank()) {
            String mid = merchantId.trim();
            merchantScopeService.requireMerchantAccess(operatorId, mid);
            q.eq(MerchantWithdrawRequest::getMerchantId, mid);
        } else {
            q.in(MerchantWithdrawRequest::getMerchantId, allowed);
        }
        // 关键词与商户范围取交集（范围条件在上，关键词 OR 组在内）：深链 requestId 可定位当前单。
        // LIKE 通配符转义，%/_ 不得放大为全量；税号等敏感字段不参与搜索。
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("CAST(request_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("request_no ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("merchant_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("merchant_name ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("payee_account_name ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("payout_ref ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("channel_order_no ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("channel_batch_no ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("idem_key ILIKE {0} ESCAPE '\\'", like));
        }
        q.orderByDesc(MerchantWithdrawRequest::getCreatedAt);
        Page<MerchantWithdrawRequest> result = withdrawMapper.selectPage(new Page<>(p + 1L, s), q);
        List<MerchantWithdrawRequestDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public java.util.Map<String, Object> payoutMode(Long operatorId) {
        permissionService.requireAnyPermission(operatorId,
                PERM_OPS_MERCHANT_WITHDRAW_LIST, PERM_OPS_MERCHANT_WITHDRAW_REVIEW, PERM_OPS_FINANCE_VIEW);
        return payoutService.modeInfo();
    }

    /** 无外层长事务：申请落库短事务提交后再打款，避免渠道占用 DB 连接。 */
    public MerchantWithdrawRequestDto apply(Long operatorId, String merchantId, long amountCents, String requestNo) {
        permissionService.requirePermission(operatorId, "ops:merchant-withdraw:adjust");
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        Merchant merchant = requireMerchant(merchantId);
        // 🔴 V321 商户主体资质门禁（运营代提现场景同样要过）。
        //    ⚠️ **不查申请人实名**：这里的 submitter 是**运营人员**（operatorId），
        //    拿运营的实名状态去代表商户资质是错的 —— 商户主体资质与操作者实名是两件事。
        withdrawEligibilityService.requireMerchantWithdrawEligible(merchantId, null);
        return createWithdraw(merchant, amountCents, requestNo, operatorId);
    }

    public MerchantWithdrawRequestDto merchantApply(Long userId, long amountCents, String requestNo) {
        return merchantApply(userId, amountCents, requestNo, null);
    }

    public MerchantWithdrawRequestDto merchantApply(Long userId, long amountCents, String requestNo, String merchantId) {
        return merchantApply(userId, amountCents, requestNo, merchantId, null);
    }

    /**
     * 商户自主提现：多商户绑定时必须显式指定 merchantId；payoutAccountId 可选（空则走默认账户）。
     */
    public MerchantWithdrawRequestDto merchantApply(Long userId, long amountCents, String requestNo,
                                                    String merchantId, Long payoutAccountId) {
        String resolvedMerchantId = resolveMerchantId(userId, merchantId);
        boolean onBehalf = isOnBehalfMerchant(userId, resolvedMerchantId);
        Merchant merchant = requireMerchant(resolvedMerchantId);
        // 🔴 V321 资质门禁：必须在 createWithdraw **之前** ——
        //    createWithdraw 会开钱包锁、可能直接执行打款（gate.shouldPayout）。
        //    资质不合格却先打款再报错，钱已经出去了。
        withdrawEligibilityService.requireMerchantWithdrawEligible(resolvedMerchantId, userId);
        MerchantWithdrawRequestDto result = createWithdraw(
                merchant, amountCents, requestNo, userId, payoutAccountId);
        if (onBehalf && result != null && result.requestId() != null) {
            // ⑤ 上级代发起审计：在提现申请真正落库后记录真实单号/金额/目标商户，失败申请不伪记已发起。
            //    审计随结果落 admin_audit_log（requestId 为业务键，重放同 requestNo 对应同一笔提现单）。
            auditService.appendLog(userId, "MERCHANT_WITHDRAW_ON_BEHALF", BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(result.requestId()),
                    "targetMerchantId=" + resolvedMerchantId + ",amountCents=" + amountCents
                            + ",requestNo=" + (requestNo == null ? "" : requestNo.trim()));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public MerchantWalletOverviewDto merchantOverview(Long userId) {
        return merchantOverview(userId, null);
    }

    @Transactional(readOnly = true)
    public MerchantWalletOverviewDto merchantOverview(Long userId, String merchantIdParam) {
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null || merchantIds.isEmpty()) {
            return new MerchantWalletOverviewDto(
                    false, null, null, null, null, null, null, List.of(), List.of());
        }
        String merchantId;
        if (merchantIdParam != null && !merchantIdParam.isBlank()) {
            merchantId = merchantIdParam.trim();
            if (!merchantIds.contains(merchantId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该商户钱包");
            }
        } else {
            // 未指定时保持旧行为：单商户直接用；多商户取第一个（只读视图不阻断）
            merchantId = merchantIds.stream().sorted().findFirst().orElse(null);
        }
        Merchant merchant = merchantMapper.findById(merchantId).orElse(null);
        if (merchant == null) {
            return new MerchantWalletOverviewDto(
                    false, null, null, null, null, null, null, List.of(), List.of());
        }
        // 只读视图不建户（与 LineWithdrawService.merchantOverview 同口径）：缺户按 0 展示。
        // 走 ensureAccount 会在这个 readOnly 事务里 INSERT ⇒ PG 25006 ⇒ 门户钱包页对新商户恒 500，
        // 而且 GET 会抢钱包写锁。建档/入账路径（validateAmount 等）继续 ensure。
        MerchantWalletAccount account = merchantWalletService.findAccount(merchantId);
        long balance = value(account == null ? null : account.getBalanceCents());
        long frozen = value(account == null ? null : account.getFrozenCents());
        // CB-035：展示口径与 V308 提现闸门同口径——可提 = 余额 − 冻结 − 待结算（T+1 未到期）
        long pendingSettle = pendingSettleAmount(merchantId);
        List<com.aicabinet.common.dto.PayoutAccountOptionDto> payoutAccounts =
                payoutAccountService == null ? List.of()
                        : payoutAccountService.listByOwner(PayoutConstants.PAYEE_OWNER_MERCHANT, merchantId).stream()
                                .filter(a -> "ACTIVE".equalsIgnoreCase(a.getStatus()))
                                .map(a -> new com.aicabinet.common.dto.PayoutAccountOptionDto(
                                        a.getAccountId(), a.getChannel(), a.getAccountNoMask(),
                                        Boolean.TRUE.equals(a.getIsDefault())))
                                .toList();
        long availableCents = Math.max(0, balance - frozen - pendingSettle);
        List<com.aicabinet.common.dto.PayoutChannelBalanceDto> channelBalances =
                buildChannelBalances(merchantId,
                        availableCents,
                        payoutAccountService == null ? List.of()
                                : payoutAccountService.listByOwner(
                                        PayoutConstants.PAYEE_OWNER_MERCHANT, merchantId));
        return new MerchantWalletOverviewDto(
                true,
                merchant.getMerchantId(),
                merchant.getMerchantName(),
                balance,
                frozen,
                availableCents,
                pendingSettle,
                merchantWalletService.listRecentLedger(merchantId, 10).stream()
                        .map(this::toLedgerDto)
                        .toList(),
                withdrawMapper.findByMerchantIdOrderByCreatedAtDesc(merchantId, 10).stream()
                        .map(this::toDto)
                        .toList(),
                payoutAccounts,
                channelBalances
        );
    }

    /**
     * ⑤ 渠道余额拆分：按 ACTIVE 收款账户出现的渠道分组，展示共享可提现池与各渠道在途金额。
     * 商户钱包是单一资金池（不按渠道分账）——availableCents 为共享池，inTransitCents 才按渠道拆。
     */
    private List<com.aicabinet.common.dto.PayoutChannelBalanceDto> buildChannelBalances(
            String merchantId, long availableCents, List<PayoutAccount> accounts) {
        java.util.Map<String, List<PayoutAccount>> byChannel = new java.util.LinkedHashMap<>();
        for (PayoutAccount a : accounts) {
            if (!a.isActive() || a.getChannel() == null) {
                continue;
            }
            byChannel.computeIfAbsent(a.getChannel(), k -> new java.util.ArrayList<>()).add(a);
        }
        List<com.aicabinet.common.dto.PayoutChannelBalanceDto> out = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, List<PayoutAccount>> e : byChannel.entrySet()) {
            String defaultMask = e.getValue().stream()
                    .filter(a -> Boolean.TRUE.equals(a.getIsDefault()))
                    .map(PayoutAccount::getAccountNoMask)
                    .findFirst()
                    .orElse(null);
            Long inTransit = withdrawMapper.sumInTransitByMerchantAndChannel(merchantId, e.getKey());
            out.add(new com.aicabinet.common.dto.PayoutChannelBalanceDto(
                    e.getKey(),
                    availableCents,
                    inTransit == null ? 0L : inTransit,
                    e.getValue().size(),
                    defaultMask));
        }
        return out;
    }

    /**
     * ⑤ superior（上级商户）代下级发起提现：目标商户不是本人直接绑定商户时，
     * 必须是商户管理员（服务端校验）；校验器未装配时 fail-closed 拒绝。
     * 返回 true 表示属代发起，由调用方在提现单落库后写审计。
     */
    private boolean isOnBehalfMerchant(Long userId, String targetMerchantId) {
        // 生产构造器必注入 userMerchantRepository；旧单测手工构造传 null 时无从判定直接绑定，
        // 按非代发起处理（不改变既有用例语义）。
        if (userMerchantRepository == null) {
            return false;
        }
        boolean direct = userMerchantRepository.findByIdUserId(userId).stream()
                .anyMatch(m -> m.getId() != null && targetMerchantId.equals(m.getId().getMerchantId()));
        if (direct) {
            return false;
        }
        if (merchantPayoutAccountService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "商户管理员校验未装配，拒绝代发起");
        }
        merchantPayoutAccountService.requireMerchantAdmin(userId);
        return true;
    }

    /**
     * MA-166：大额调账审批（MERCHANT_WALLET_ADJUST 实例）的人工审批入口。
     * V605 起超冻结阈值（默认 ¥1000）的调账先冻结待审：终审通过解冻、驳回自动反向冲正
     * （冻结保证余额未被消耗，冲正不再有透支风险）。阈值内小额维持事后留痕语义：
     * 通过=APPROVED（留痕完结）；驳回=REJECTED（留痕，资金已生效需运营另行调账冲回）。
     *
     * MA-166/F1 修（对齐 completeReview:354-359）：
     * ① 实例不存在（无定义/已禁用/未发起）⇒ 409「审批流未发起」；
     * ② 实例已终结 ⇒ 409「当前状态不可审核」；
     * ③ 通过/驳回的实效不再无条件回报 APPROVED/REJECTED，而是读实例真实状态——
     *    双签流里运营节点通过后实例仍 PENDING（移交财务复核），审计留痕与界面显示
     *    从此与实例状态机一致，不再出现「报表说 APPROVED、库里还 PENDING」的失真。
     * 幂等重复点：终态再点挡 409；跨节点再点由工作流「非当前处理人」挡 403（fail-loud）。
     */
    public Map<String, Object> reviewAdjustment(Long operatorId, String bizId, boolean approve, String remark) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_WITHDRAW_REVIEW);
        // 高危4：大额调账审批必须核商户范围（此前只有权限码，跨商户可审他人调账解冻/冲正）。
        // hold 单直接按 hold.merchantId 核；无 hold 的小额事后审批按调账流水在
        // 操作者范围内定位商户，定位不到一律 403（不泄露该调账是否存在/属谁）。
        MerchantWalletAdjustHold scopeHold = adjustHoldMapper == null
                ? null : adjustHoldMapper.selectByRequestNo(bizId);
        if (scopeHold != null) {
            merchantScopeService.requireMerchantAccess(operatorId, scopeHold.getMerchantId());
        } else if (!merchantScopeService.isGlobalScope(operatorId)) {
            boolean inScope = merchantScopeService.allowedMerchantIds(operatorId).stream()
                    .anyMatch(mid -> merchantWalletService
                            .findLedgerByRef(mid, ADJUST_REF_TYPE, bizId).isPresent());
            if (!inScope) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权审核该商户调账");
            }
        }
        // V605：有冻结待审单时，审批推进与解冻/冲正必须同在商户钱包锁 + 同一事务内，
        // 否则终审落库后进程崩溃会留下永久冻结。无 hold 的存量小额调账保持原路径。
        MerchantWalletAdjustHold hold = adjustHoldMapper == null
                ? null : adjustHoldMapper.selectByRequestNo(bizId);
        if (hold != null) {
            return runWithMerchantWalletLock(hold.getMerchantId(),
                    () -> self.reviewAdjustmentLocked(operatorId, bizId, approve, remark));
        }
        return self.reviewAdjustmentLocked(operatorId, bizId, approve, remark);
    }

    /** V605：调账审批事务体（有 hold 时已持钱包锁）。必须经 self 代理调用。 */
    @Transactional
    public Map<String, Object> reviewAdjustmentLocked(Long operatorId, String bizId,
                                                      boolean approve, String remark) {
        // ② 实例存在性 + 终态守卫。无实例时 completeApproved/completeRejected 是静默 no-op，
        //    必须挡在调用前，否则仍会走假 APPROVED/REJECTED 并写假审计行。
        java.util.Optional<String> before =
                approvalWorkflowService.instanceStatus(BIZ_WALLET_ADJUST, bizId);
        if (before.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流未发起（审批定义为空或已禁用），无法" + (approve ? "通过" : "驳回") + "；如需退回冻结资金请走驳回");
        }
        if (!"PENDING".equals(before.get())) {
            // 其它入口（通用审批台）已终审但 hold 未结算：按实例真实终态补结算解冻/冲正，
            // 否则此处 409 与通用入口互锁、冻结永久悬挂。hold 已结算/无 hold 仍 409。
            MerchantWalletAdjustHold hold = adjustHoldMapper == null
                    ? null : adjustHoldMapper.selectByRequestNo(bizId);
            if (hold != null && MerchantWalletAdjustHold.STATUS_HELD.equals(hold.getStatus())
                    && (STATUS_APPROVED.equals(before.get()) || "REJECTED".equals(before.get()))) {
                settleAdjustHold(operatorId, bizId, STATUS_APPROVED.equals(before.get()));
                auditService.appendLog(operatorId, BIZ_WALLET_ADJUST + "_REVIEW",
                        BIZ_WALLET_ADJUST, bizId,
                        "终态补结算冻结 hold；实例状态=" + before.get() + "；备注=" + trim(remark));
                return Map.of("bizId", bizId, "status", before.get());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可审核");
        }
        if (approve) {
            approvalWorkflowService.completeApproved(operatorId, BIZ_WALLET_ADJUST, bizId, trim(remark));
        } else {
            approvalWorkflowService.completeRejected(operatorId, BIZ_WALLET_ADJUST, bizId, trim(remark));
        }
        // ③ 读实例真实状态（双签：本节点过 → 实例移交下一节点仍 PENDING，非 APPROVED）
        String status = approvalWorkflowService.instanceStatus(BIZ_WALLET_ADJUST, bizId).orElse("");
        // V605：仅终审（APPROVED/REJECTED）结算冻结；双签中间节点仍 PENDING 时资金继续冻结。
        if (STATUS_APPROVED.equals(status) || "REJECTED".equals(status)) {
            settleAdjustHold(operatorId, bizId, STATUS_APPROVED.equals(status));
        }
        auditService.appendLog(operatorId, BIZ_WALLET_ADJUST + "_REVIEW", BIZ_WALLET_ADJUST, bizId,
                "结果=" + status + "；备注=" + trim(remark));
        return Map.of("bizId", bizId, "status", status);
    }

    static String adjustHoldRefId(String requestNo) {
        return "ADJUST_HOLD:" + requestNo;
    }

    /**
     * V605 终审结算：通过解冻（正调账）；驳回反向冲正（正调账解冻后扣回、负调账补回）。
     * hold 状态 CAS 先行：0 行 = 已结算，不再动钱。冲正流水幂等键 OPS_ADJUST_REV/requestNo。
     */
    private void settleAdjustHold(Long operatorId, String requestNo, boolean approved) {
        if (adjustHoldMapper == null) {
            return;
        }
        MerchantWalletAdjustHold hold = adjustHoldMapper.selectByRequestNo(requestNo);
        if (hold == null || !MerchantWalletAdjustHold.STATUS_HELD.equals(hold.getStatus())) {
            return;
        }
        String toStatus = approved
                ? MerchantWalletAdjustHold.STATUS_RELEASED
                : MerchantWalletAdjustHold.STATUS_REVERSED;
        if (adjustHoldMapper.casSettle(requestNo, toStatus, operatorId, Instant.now()) == 0) {
            return;
        }
        long amount = hold.getAmountCents();
        if (amount > 0) {
            merchantWalletService.releaseFrozen(hold.getMerchantId(), amount,
                    WITHDRAW, adjustHoldRefId(requestNo),
                    approved ? "大额调账终审通过解冻" : "大额调账驳回解冻冲正");
            if (!approved) {
                merchantWalletService.debitIfAbsentAllowNegative(hold.getMerchantId(), amount,
                        "ADJUST_REVERSE", "OPS_ADJUST_REV", requestNo,
                        "大额调账驳回反向冲正 " + requestNo);
            }
        } else if (!approved) {
            merchantWalletService.creditIfAbsent(hold.getMerchantId(), -amount,
                    "ADJUST_REVERSE", "OPS_ADJUST_REV", requestNo,
                    "大额调账驳回补回 " + requestNo);
        }
    }

    /** 审核短事务提交后，若终审通过再事务外打款。 */
    public MerchantWithdrawRequestDto review(Long operatorId, long requestId, boolean approve, String remark) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_WITHDRAW_REVIEW);
        MerchantWithdrawRequest request = requireRequest(requestId);
        merchantScopeService.requireMerchantAccess(operatorId, request.getMerchantId());
        return runWithMerchantWalletLock(request.getMerchantId(), () -> {
            PayoutGate gate = self.completeReview(operatorId, requestId, approve, remark);
            if (gate.shouldPayout()) {
                return self.executePayout(gate.requestId());
            }
            return gate.dto();
        });
    }

    @Transactional
    public PayoutGate completeReview(Long operatorId, long requestId, boolean approve, String remark) {
        // CONCURRENCY: review() 持商户钱包分布式锁，本方法仅做审核状态短事务。
        MerchantWithdrawRequest request = requireRequest(requestId);
        if (!"PENDING_REVIEW".equals(request.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可审核");
        }
        if (approve && approvalWorkflowService.instanceStatus(
                BIZ_MERCHANT_WITHDRAW, String.valueOf(requestId)).isEmpty()) {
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
                    operatorId, BIZ_MERCHANT_WITHDRAW, String.valueOf(request.getRequestId()), trim(remark));
            request.setStatus("REJECTED");
            withdrawMapper.updateById(request);
            merchantWalletService.releaseFrozen(request.getMerchantId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现驳回释放");
            auditService.appendLog(operatorId, MERCHANT_WITHDRAW_REVIEW, BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(request.getRequestId()), "驳回；金额(分)=" + request.getAmountCents()
                            + "；备注=" + trim(remark));
            notifyWithdrawAfterCommit(request, false,
                    "提现申请已驳回" + (trim(remark).isEmpty() ? "" : "：" + trim(remark)));
            return PayoutGate.done(toDto(request));
        }
        approvalWorkflowService.completeApproved(
                operatorId, BIZ_MERCHANT_WITHDRAW, String.valueOf(request.getRequestId()), trim(remark));
        if (!approvalWorkflowService.isInstanceApproved(
                BIZ_MERCHANT_WITHDRAW, String.valueOf(request.getRequestId()))) {
            String instanceStatus = approvalWorkflowService.instanceStatus(
                    BIZ_MERCHANT_WITHDRAW, String.valueOf(request.getRequestId())).orElse(null);
            if (!"PENDING".equals(instanceStatus)) {
                // 实例已驳回/取消时 completeApproved 静默 no-op：不得报初审通过
                // 让单据永久停 PENDING_REVIEW，整笔 409 回滚说清状态。
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例未批准（当前状态 " + instanceStatus + "），提现单不可批准");
            }
            // 初审人/备注/时间必须落库（此前只改内存，DTO 显示已审、库里仍空）
            withdrawMapper.updateById(request);
            auditService.appendLog(operatorId, MERCHANT_WITHDRAW_REVIEW, BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(request.getRequestId()), "初审通过；金额(分)=" + request.getAmountCents());
            return PayoutGate.done(toDto(request));
        }
        request.setStatus(STATUS_APPROVED);
        withdrawMapper.updateById(request);
        auditService.appendLog(operatorId, MERCHANT_WITHDRAW_REVIEW, BIZ_MERCHANT_WITHDRAW,
                String.valueOf(request.getRequestId()), "通过；金额(分)=" + request.getAmountCents()
                        + "；备注=" + trim(remark));
        return PayoutGate.needPayout(toDto(request));
    }

    public MerchantWithdrawRequestDto payout(Long operatorId, long requestId) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_WITHDRAW_REVIEW);
        MerchantWithdrawRequest pre = requireRequest(requestId);
        merchantScopeService.requireMerchantAccess(operatorId, pre.getMerchantId());
        return runWithMerchantWalletLock(pre.getMerchantId(), () -> {
            // AU-007 同形修正：闸门以<b>锁内重查</b>为准。原先判的是加锁前读的快照 ——
            // 等锁期间并发方可能已把单据推到 PAID/FAILED，用旧快照放行会多一次渠道调用与记账。
            MerchantWithdrawRequest current = requireRequest(requestId);
            if (!Set.of(STATUS_APPROVED, "FAILED").contains(current.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可打款");
            }
            // 2026-12-02（二审 P2）：渠道明确拒绝过的单，同号重试必然徒劳——微信商家转账口径
            // 「终态失败须换新单号，同号重试判重复」，重试只会让单据再进 PAYING 假在途 1 小时
            // 并给商户多发一次失败通知。引导走「取消解冻 → 重新申请」（新单新号，语义干净）。
            if ("FAILED".equals(current.getStatus()) && Boolean.TRUE.equals(current.getChannelRejected())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "渠道已明确拒绝该笔打款（" + (current.getPayoutMessage() == null ? "原因见备注"
                                : current.getPayoutMessage()) + "），同号重试无效，请取消后由商户重新申请");
            }
            auditService.appendLog(operatorId, "MERCHANT_WITHDRAW_PAYOUT", BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(requestId), "打款金额(分)=" + pre.getAmountCents());
            return self.executePayout(requestId);
        });
    }

    /**
     * 打款失败后取消：解冻资金并标记 CANCELLED，不可再重试打款。
     *
     * <p>AU-007（审计 B-1 F-02）两层修正：
     * ① 改「先锁后事务」—— 原方法级 {@code @Transactional} 在事务内取分布式锁，
     *    锁在提交前释放，并发方能拿到锁读到未提交的旧状态；
     * ② 状态守卫在<b>锁内重查</b>单据 —— 原先用加锁前快照判 FAILED，
     *    与 payout 并发时可对已 PAID 单重复 releaseFrozen（出款后又放钱，资损可复现）。</p>
     */
    public MerchantWithdrawRequestDto cancelFailed(Long operatorId, long requestId, String remark) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_WITHDRAW_REVIEW);
        MerchantWithdrawRequest pre = requireRequest(requestId);
        merchantScopeService.requireMerchantAccess(operatorId, pre.getMerchantId());
        return runWithMerchantWalletLock(pre.getMerchantId(),
                () -> self.cancelFailedLocked(requestId, operatorId, remark));
    }

    /**
     * 批次2 商户自助撤回提现：仅本人绑定商户、仅 PENDING_REVIEW 可撤回；
     * 与运营驳回同构释放冻结并取消待审批实例，落 CANCELLED（复用既有状态域）。
     * 已批准进入打款（APPROVED/PAYING/PAID）不可撤回，防与渠道打款分叉。
     */
    public MerchantWithdrawRequestDto withdrawMine(Long userId, long requestId) {
        MerchantWithdrawRequest pre = requireRequest(requestId);
        // 归属校验：单据商户必须在账号绑定集合内（resolveMerchantId 同口径）
        resolveMerchantId(userId, pre.getMerchantId());
        return runWithMerchantWalletLock(pre.getMerchantId(),
                () -> self.withdrawMineLocked(userId, requestId));
    }

    /** {@link #withdrawMine} 的事务体：持钱包锁进入，状态以锁内重查为准。 */
    @Transactional
    public MerchantWithdrawRequestDto withdrawMineLocked(Long userId, long requestId) {
        MerchantWithdrawRequest request = requireRequest(requestId);
        resolveMerchantId(userId, request.getMerchantId());
        if ("CANCELLED".equals(request.getStatus())) {
            return toDto(request);
        }
        if (!"PENDING_REVIEW".equals(request.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前状态不可撤回（" + request.getStatus() + "），已进入打款流程请联系客服");
        }
        Instant now = Instant.now();
        if (!approvalWorkflowService.cancelPending(userId, BIZ_MERCHANT_WITHDRAW,
                String.valueOf(requestId), "商户撤回提现申请")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "提现已审批通过，不可撤回（防解冻与打款分叉），请联系客服");
        }
        request.setStatus("CANCELLED");
        request.setReviewRemark("商户撤回");
        request.setReviewedAt(now);
        request.setUpdatedAt(now);
        withdrawMapper.updateById(request);
        merchantWalletService.releaseFrozen(request.getMerchantId(), request.getAmountCents(),
                WITHDRAW, String.valueOf(request.getRequestId()), "提现撤回释放");
        auditService.appendLog(userId, "MERCHANT_WITHDRAW_WITHDRAW", BIZ_MERCHANT_WITHDRAW,
                String.valueOf(requestId), "商户撤回；金额(分)=" + request.getAmountCents());
        return toDto(request);
    }

    /** {@link #cancelFailed} 的事务体：只在持有钱包锁后进入，行状态以锁内重查为准。 */
    @Transactional
    public MerchantWithdrawRequestDto cancelFailedLocked(long requestId, Long operatorId, String remark) {
        MerchantWithdrawRequest request = requireRequest(requestId);
        if (!"FAILED".equals(request.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅打款失败的提现单可取消解冻");
        }
        Instant now = Instant.now();
        String note = trim(remark);
        request.setStatus("CANCELLED");
        request.setReviewRemark(note == null || note.isBlank() ? "打款失败取消解冻" : note);
        request.setUpdatedAt(now);
        withdrawMapper.updateById(request);
        merchantWalletService.releaseFrozen(request.getMerchantId(), request.getAmountCents(),
                WITHDRAW, String.valueOf(request.getRequestId()), "提现失败取消解冻");
        auditService.appendLog(operatorId, "MERCHANT_WITHDRAW_CANCEL", BIZ_MERCHANT_WITHDRAW,
                String.valueOf(requestId), "取消解冻；金额(分)=" + request.getAmountCents());
        return toDto(request);
    }

    private MerchantWithdrawRequestDto createWithdraw(Merchant merchant, long amountCents, String requestNo,
                                                      Long submitterUserId) {
        return createWithdraw(merchant, amountCents, requestNo, submitterUserId, null);
    }

    private MerchantWithdrawRequestDto createWithdraw(Merchant merchant, long amountCents, String requestNo,
                                                      Long submitterUserId, Long payoutAccountId) {
        return runWithMerchantWalletLock(merchant.getMerchantId(), () -> {
            PayoutGate gate = self.persistWithdrawApplication(
                    merchant, amountCents, requestNo, submitterUserId, payoutAccountId);
            if (gate.shouldPayout()) {
                return self.executePayout(gate.requestId());
            }
            return gate.dto();
        });
    }

    @Transactional
    public PayoutGate persistWithdrawApplication(Merchant merchant, long amountCents, String requestNo,
                                                 Long submitterUserId) {
        return persistWithdrawApplication(merchant, amountCents, requestNo, submitterUserId, null);
    }

    @Transactional
    public PayoutGate persistWithdrawApplication(Merchant merchant, long amountCents, String requestNo,
                                                 Long submitterUserId, Long payoutAccountId) {
        // CONCURRENCY: requestNo 唯一索引（uk_merchant_withdraw_request_no，V139）兜底并发重放——
        // 并发双击同号时后到者 insert 撞唯一约束回滚；余额冻结走 WalletEngine 钱包行级条件扣减。
        // R2-B2：幂等回放查询必须在 validateAmount **之前**。
        // 首笔已冻结入库、客户端 20s 超时按设计保留 requestNo 重试 —— 此时余额已被自己冻结，
        // validateAmount 必然报「可用余额不足/超限额」，前端当业务失败清键，等于幂等契约在最常见
        // 场景（超时重试）下失效（不会双扣，但钱其实已提、界面报错）。回放命中只需归属+金额，
        // 不依赖收款账户，所以查询先走、账户与限额校验留给真正新建的分支。
        String no = normalizeRequestNo(requestNo);
        var existing = withdrawMapper.findByRequestNo(no);
        if (existing.isPresent()) {
            MerchantWithdrawRequest hit = existing.get();
            // AU-006（审计 B-1 F-01）：requestNo 全局唯一 ⇒ 命中必须校验「归属+金额」。
            // 原先直接返回命中单：他人 requestNo 泄露后，B 商户提交同号会拿到 A 的
            // 提现 DTO（金额/收款方/打款流水号跨租户泄露），且 B 自己的请求被静默吞。
            // 同商户同金额才算真重放，其余一律显式 409（让调用方换单号，不吞不泄）。
            if (!merchant.getMerchantId().equals(hit.getMerchantId())
                    || value(hit.getAmountCents()) != amountCents
                    // 幂等回放须核收款账户：同号同额但指定了另一收款账户不是重放，
                    // 静默回放会把钱打到首单账户而调用方以为已改。未指定账户（默认）
                    // 无法判意图，保持回放（超时重试契约）。
                    || (payoutAccountId != null
                    && !payoutAccountId.equals(hit.getPayoutAccountId()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "提现单号已被其它请求占用，请更换 requestNo 后重新提交");
            }
            // R4-D4：终态单（驳回/取消）不再回放 —— 客户端会把它当「已提交」假成功。
            // PAID/PAYING/FAILED 回放仍是诚实语义（资金动作由打款状态机看护，不在此拦）。
            if ("REJECTED".equals(hit.getStatus()) || "CANCELLED".equals(hit.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该 requestNo 对应的提现单已"
                                + ("REJECTED".equals(hit.getStatus()) ? "驳回" : "取消")
                                + "（单 " + hit.getRequestId() + "），请更换 requestNo 重新提交");
            }
            return PayoutGate.done(toDto(hit));
        }
        // V307：申请时锁定收款账户（不指定则用默认）—— 快照后历史不可变。
        // 🔴 必须在 validateAmount 之前：限额校验依赖账户的 channel 与 accountId
        //    （单收款人单日 / 单通道当日总额两个维度都要用到）。
        PayoutAccount payeeAccount = resolvePayeeForApply(merchant.getMerchantId(), payoutAccountId);
        validateAmount(merchant.getMerchantId(), amountCents, payeeAccount);
        Instant now = Instant.now();
        MerchantWithdrawRequest request = new MerchantWithdrawRequest();
        request.setRequestNo(no);
        request.setMerchantId(merchant.getMerchantId());
        request.setMerchantName(merchant.getMerchantName());
        request.setAmountCents(amountCents);
        request.setFeeCents(WithdrawFeeCalculator.computeFeeCents(
                amountCents, policy.merchantFeeCents(), policy.merchantFeeBpsFor(merchant.getMerchantId()),
                policy.merchantFeeCapCents()));
        // 🔴 渠道取自「所选收款账户」，不再是 mock 开关的字面量：一个商户可按账户走不同通道
        request.setPayChannel(payeeAccount.getChannel());
        applyPayeeSnapshot(request, payeeAccount);
        request.setCreatedAt(now);
        request.setUpdatedAt(now);
        if (amountCents >= policy.merchantReviewThresholdCents()) {
            request.setStatus("PENDING_REVIEW");
            withdrawMapper.insert(request);
            // MA-073：提现申请全族唯一无留痕的动作（审核/打款/取消都有）⇒ 事后无法回答「谁提的这笔」
            auditService.appendLog(submitterUserId, "MERCHANT_WITHDRAW_APPLY", BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(request.getRequestId()),
                    "amountCents=" + amountCents + ",requestNo=" + request.getRequestNo()
                            + ",status=" + request.getStatus());
            applyIdemKey(request);
            merchantWalletService.freezeForWithdraw(merchant.getMerchantId(), amountCents,
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现申请冻结");
            // V636 金额分级：带本单金额（分）+申请人 userId 发起，≤¥500（当日累计判定）
            // 直达财务复核单节点，>¥500 双节点；单人自批上限亦按此金额校验。
            // startRequired：定义缺失/停用/无节点时整笔回滚（含冻结），不留悬挂冻结单。
            approvalWorkflowService.startRequired(
                    BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(request.getRequestId()),
                    submitterUserId,
                    "商户提现 " + request.getRequestNo() + " ¥"
                            + yuan(amountCents),
                    amountCents);
            return PayoutGate.done(toDto(request));
        }
        request.setStatus(STATUS_APPROVED);
        request.setReviewRemark("低于审核阈值自动通过");
        request.setReviewedAt(now);
        withdrawMapper.insert(request);
        // MA-073：低额自动通过的申请同样要留痕（此分支不落 review，只有本行能回答「谁提的」）
        auditService.appendLog(submitterUserId, "MERCHANT_WITHDRAW_APPLY", BIZ_MERCHANT_WITHDRAW,
                String.valueOf(request.getRequestId()),
                "amountCents=" + amountCents + ",requestNo=" + request.getRequestNo()
                        + ",status=" + request.getStatus() + "（低于阈值自动通过）");
        applyIdemKey(request);
        merchantWalletService.freezeForWithdraw(merchant.getMerchantId(), amountCents,
                WITHDRAW, String.valueOf(request.getRequestId()), "提现申请冻结");
        return PayoutGate.needPayout(toDto(request));
    }

    /**
     * 写打款幂等键。<b>必须在 insert 之后</b> —— 键里含 requestId（自增主键）。
     *
     * <p>形态：{@code MW} + {@code %010d(requestId)}（如 {@code MW0000000001}，12 位纯字母数字，
     * 不含冒号等渠道拒绝的特殊字符，{@code isChannelSafeBillNo} 断言把关）。
     * 只由不变业务要素构成，同一单据的不同重试保持同一个键（重试不换键 ⇒ 渠道侧幂等），而不同单据天然不同。
     */
    private void applyIdemKey(MerchantWithdrawRequest request) {
        request.setIdemKey(PayoutAccountService.newIdemKey(
                MerchantWithdrawPayoutService.IDEM_PREFIX, request.getRequestId()));
        withdrawMapper.updateById(request);
    }

    /**
     * 取申请该用的收款账户。
     *
     * <p>🔴 <b>不提供「未装配 ⇒ 兜底」分支</b>：曾写过 {@code payoutAccountService == null ⇒ 抛 500}，
     * 结果把并发测试的 4 个用例全拦成 500 —— 测的是「兜底生效」而非「提现流程正确」，
     * 反而掩盖了真实问题。现在依赖由 Spring 保证装配，测试则显式注入 mock。
     */
    private PayoutAccount resolvePayeeForApply(String merchantId, Long payoutAccountId) {
        // 3 参 resolveForApply 默认对账户行加 FOR UPDATE（在 persistWithdrawApplication 事务内持有），
        // 与 PayoutAccountService.update 的行锁互斥；保留 3 参签名兼容既有 Mockito stub。
        return payoutAccountService.resolveForApply(
                PayoutConstants.PAYEE_OWNER_MERCHANT, merchantId, payoutAccountId);
    }

    /**
     * 把收款账户信息<b>快照</b>进提现单。
     *
     * <p>只写掩码，<b>永不写明文</b>：快照列可能被列表接口直接返回。
     */
    private void applyPayeeSnapshot(MerchantWithdrawRequest request, PayoutAccount account) {
        request.setPayoutAccountId(account.getAccountId());
        request.setPayeeAccountType(account.getAccountType());
        request.setPayeeAccountName(account.getAccountName());
        request.setPayeeAccountNoMask(account.getAccountNoMask());
    }

    /**
     * 短事务标 PAYING → 渠道打款（事务外）→ 短事务落 PAID/FAILED。
     *
     * <p>V307：打款时按 {@code payoutAccountId} 取<b>申请时快照</b>对应的账户；
     * 若该账户已被物理删除（不应发生，仅数据损坏），回落查主体默认账户并留日志。
     */
    /**
     * 唯一打款入口：新建自动通过 / 审批通过 / 人工重试 / 备付恢复自动重试全部汇聚于此，
     * 每条真正调渠道前都必须先过平台资金池备付 gate（fail-closed）。
     *
     * <p>2026-12-30 验收修复：此前自动恢复重试带 {@code channelAuthority=true} 跳过 gate、
     * 「由渠道结果裁决」——台账 ¥0.00 的单被 gate 拦下登记重试后，1 小时后自动重试直达
     * 微信商家转账（403 NO_AUTH 才暴露，未出款靠渠道权限兜底）。备付 gate 的意义就是
     * 渠道调用前拦截，任何重试路径不得绕过；台账仍不足时重新登记下一次重试
     * （{@code markFundingBlocked} 计数递增，达上限走既有超限收尾，不无限循环），
     * 充值登记后 gate 放行才真正调渠道。渠道自身 NOT_ENOUGH 仍由 finalizePayout 收尾。</p>
     */
    public MerchantWithdrawRequestDto executePayout(long requestId) {
        return executePayout(requestId, false);
    }

    /**
     * @param autoRetry 备付恢复自动重试为 true（gate 拦截计入重试计数）；
     *                  人工打款/新建/审批触发为 false，不消耗自动重试额度。
     */
    public MerchantWithdrawRequestDto executePayout(long requestId, boolean autoRetry) {
        MerchantWithdrawRequest pending = requireRequest(requestId);
        // 状态闸必须在备付门禁之前：非 APPROVED/FAILED 的单此前先被 gate 判备付不足、
        // 写 markFundingBlocked（0 行）+ 审计后静默返回旧 DTO，调用方以为已受理重试。
        if (!Set.of(STATUS_APPROVED, "FAILED").contains(pending.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可打款");
        }
        // channelRejected 口径收口到打款汇聚点：人工 payout 入口拦、自动重试/直调
        // executePayout 不拦时，同号重试仍会撞渠道终态拒绝（假在途+重复通知）。
        if ("FAILED".equals(pending.getStatus())
                && Boolean.TRUE.equals(pending.getChannelRejected())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "渠道已明确拒绝该笔打款，同号重试无效，请取消后由商户重新申请");
        }
        // 高危2/3：确定未出款的前置校验全部在 markPaying 之前完成——快照账户
        // 删除/owner/channel/户名不一致/停用/商户缺失/限额复查，失败走打款前
        // 终态 CAS（FAILED+channelRejected+按原状态释冻），绝不先卡 PAYING 再逃逸。
        PayoutAccount account = null;
        try {
            // mock 记账打款不解密/不需要收款账户（同 MerchantWithdrawPayoutService 口径），
            // 前置快照校验只对真实出款成立。
            account = properties.mockEnabled() ? null : resolveSnapshotAccount(pending);
            if (account != null && !account.isActive()) {
                throw new IllegalStateException("收款账户已停用，已解冻，请重新申请提现");
            }
            requireMerchant(pending.getMerchantId());
        } catch (ResponseStatusException e) {
            return failBeforePayout(pending, "收款账户信息不可用（" + e.getReason() + "），已解冻，请重新绑定收款账户后重新申请");
        } catch (RuntimeException e) {
            log.error("merchant withdraw pre-payout check failed requestId={}", requestId, e);
            return failBeforePayout(pending, e.getMessage() == null
                    ? "收款账户信息不可用，已解冻，请重新申请提现" : e.getMessage());
        }
        try {
            validatePayoutLimits(pending, account);
        } catch (ResponseStatusException e) {
            // 限额复查不通过不是终态拒绝：保留原状态与冻结，运营/商户明日再打。
            auditService.appendLog(null, "MERCHANT_WITHDRAW_PAYOUT_BLOCKED", BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(requestId), "打款前限额复查拦截（保留原状态，未调渠道）；原因=" + e.getReason());
            return toDto(requireRequest(requestId));
        }
        if (platformFundService == null) {
            // 备付守卫未装配 fail-closed（与线长侧同口径），保留原状态待装配修复后重试。
            auditService.appendLog(null, "MERCHANT_WITHDRAW_PAYOUT_BLOCKED", BIZ_MERCHANT_WITHDRAW,
                    String.valueOf(requestId), "平台资金池备付守卫未装配，拒绝打款（保留原状态）");
            return toDto(requireRequest(requestId));
        }
        // 资金池 gate 无预留时两笔并发可双双通过：渠道锁内 gate+markPaying 原子化，
        // markPaying 后本单以 PAYING 计入他人在途，锁释放后预留仍然成立。
        String gateLockKey = "platform-fund:gate:" + String.valueOf(pending.getPayChannel()).trim().toUpperCase(Locale.ROOT);
        if (!distributedLockService.tryLock(gateLockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "打款处理中，请稍后重试");
        }
        java.util.concurrent.ScheduledFuture<?> gateHeartbeat =
                distributedLockService.startHeartbeat(gateLockKey, 60);
        MerchantWithdrawRequest paying;
        try {
            long fee = pending.getFeeCents() == null ? 0L : pending.getFeeCents();
            long netCents = Math.max(0L, pending.getAmountCents() - fee);
            Optional<String> blocked = platformFundService.gatePayout(
                    pending.getPayChannel(), netCents, requestId);
            if (blocked.isPresent()) {
                Instant now = Instant.now();
                String reason = blocked.get();
                withdrawMapper.markFundingBlocked(requestId, reason, now.plus(FUNDING_RETRY_DELAY), now, autoRetry);
                auditService.appendLog(null, "MERCHANT_WITHDRAW_PAYOUT_BLOCKED", BIZ_MERCHANT_WITHDRAW,
                        String.valueOf(requestId),
                        "备付不足跳过打款（保留原状态，未调渠道；充值登记后 1 小时自动重试仍先过备付 gate）；金额(分)=" + netCents
                                + "；原因=" + reason);
                return toDto(requireRequest(requestId));
            }
            paying = self.markPaying(requestId);
        } finally {
            distributedLockService.stopHeartbeat(gateHeartbeat);
            distributedLockService.unlock(gateLockKey);
        }
        Merchant merchant = requireMerchant(paying.getMerchantId());
        MerchantWithdrawPayoutService.PayoutResult result;
        try {
            result = payoutService.payout(paying, merchant, account);
        } catch (PayoutChannel.PayeeIncompatibleException | ResponseStatusException e) {
            // 确定未出款（通道未注册/解密失败，均发生在渠道调用前）：收敛为
            // FAILED+解冻+channelRejected，不卡 PAYING。PayoutPendingException
            // （结果不确定）不在此列，继续上抛保持 PAYING 查单收口。
            log.error("merchant withdraw determinate pre-channel failure requestId={}", requestId, e);
            self.finalizeFromChannel(requestId, false, null,
                    "收款账户信息不可用（" + e.getMessage() + "），已解冻，请重新申请提现", true);
            return toDto(requireRequest(requestId));
        }
        MerchantWithdrawRequestDto dto = self.finalizePayout(requestId, result);
        // CB-033：打款成功后登记平台资金池流出（放在 finalize 事务提交后，台账坏了不影响打款事实）
        if (result.success() && platformFundService != null) {
            long fee = paying.getFeeCents() == null ? 0L : paying.getFeeCents();
            platformFundService.recordPayoutQuietly(result.payChannel(),
                    Math.max(0L, paying.getAmountCents() - fee), requestId);
        }
        return dto;
    }

    /** 打款前确定失败终态化：CAS 抢到才按原状态释冻（APPROVED 已冻结、FAILED 已释放）。 */
    @Transactional
    public MerchantWithdrawRequestDto failBeforePayoutTx(long requestId, String previousStatus, String message) {
        if (withdrawMapper.failBeforePayout(requestId, Instant.now(), message) == 0) {
            return toDto(requireRequest(requestId));
        }
        MerchantWithdrawRequest request = requireRequest(requestId);
        if (STATUS_APPROVED.equals(previousStatus)) {
            merchantWalletService.releaseFrozen(request.getMerchantId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(requestId), "提现打款前校验失败释放");
        }
        auditService.appendLog(null, "MERCHANT_WITHDRAW_PAYOUT_PRECHECK_FAILED", BIZ_MERCHANT_WITHDRAW,
                String.valueOf(requestId), message);
        notifyWithdrawAfterCommit(request, false, message);
        return toDto(request);
    }

    private MerchantWithdrawRequestDto failBeforePayout(MerchantWithdrawRequest pending, String message) {
        return self.failBeforePayoutTx(pending.getRequestId(), pending.getStatus(), message);
    }

    /**
     * 打款前限额复查（申请时查过不等于打款时仍合规：跨日打款、他人先占额度、
     * 限额被调低都会让申请时结论失效）。口径同 validateChannelLimits，
     * 当日已计入本单时扣除自身避免自拦。mock/无账户单不复查（无渠道额度概念）。
     */
    private void validatePayoutLimits(MerchantWithdrawRequest request, PayoutAccount account) {
        if (account == null || account.getChannel() == null
                || "MOCK".equalsIgnoreCase(request.getPayChannel())) {
            return;
        }
        Instant start = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant();
        long selfCounted = request.getCreatedAt() != null && !request.getCreatedAt().isBefore(start)
                && Set.of("PENDING_REVIEW", STATUS_APPROVED, "PAYING", "PAID").contains(request.getStatus())
                ? request.getAmountCents() : 0L;
        PayoutChannel channel = payoutChannelRegistry.find(account.getChannel()).orElse(null);
        if (channel == null) {
            // 渠道未注册 fail-closed：跳过限额复查等于无限额放行到打款步。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "打款通道未注册，拒绝打款（保留原状态）：" + account.getChannel());
        }
        PayoutChannelLimits opsLimits = new PayoutChannelLimits(
                policy.merchantMaxAmountCents(), 0L, policy.merchantDailyLimitCents());
        PayoutChannelLimits limits = channel.channelLimits().effective(opsLimits);
        long amountCents = request.getAmountCents();
        if (limits.hasSingleLimit() && amountCents > limits.singleCents()) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    channel.channel() + " 单笔提现上限 " + yuan(limits.singleCents()) + " 元（打款前复查）");
        }
        if (limits.hasPerPayeeDailyLimit()) {
            long payeeUsed = payoutAccountService.sumPaidAmountByPayeeIdentitySince(account, start) - selfCounted;
            if (payeeUsed + amountCents > limits.perPayeeDailyCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        "该收款人今日已提现 " + yuan(Math.max(0, payeeUsed)) + " 元，"
                                + channel.channel() + " 单收款人单日上限 " + yuan(limits.perPayeeDailyCents())
                                + " 元（打款前复查，超出请明日再试）");
            }
        }
        if (limits.hasDailyTotalLimit()) {
            long channelUsed = payoutAccountService.sumPaidAmountByChannelSince(account.getChannel(), start) - selfCounted;
            if (channelUsed + amountCents > limits.dailyTotalCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        channel.channel() + " 今日额度已用尽（打款前复查），请明日再试");
            }
        }
        long dailyLimit = policy.merchantDailyLimitCents();
        if (dailyLimit > 0) {
            long used = withdrawMapper.sumAmountByMerchantSince(request.getMerchantId(), start) - selfCounted;
            if (used + amountCents > dailyLimit) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "超过单日提现限额（打款前复查）");
            }
        }
    }

    /** 每小时扫描备付失败单并自动重试；重试仍先过备付 gate（见 executePayout），台账不足不调渠道。 */
    public int retryFundingBlockedWithdraws() {
        Instant now = Instant.now();
        // WA-034：先收尾「重试已达上限」的单——不能让备付长期不足的单每小时无限循环
        // （freeze→打款→fail→release 直至人工取消）。走标准失败收尾：释放冻结 + 商户失败通知。
        finalizeFundingRetryExhausted();
        List<MerchantWithdrawRequest> candidates =
                withdrawMapper.findFundingRetryCandidates(now, FUNDING_RETRY_MAX);
        int attempted = 0;
        for (MerchantWithdrawRequest candidate : candidates) {
            try {
                attempted += runWithMerchantWalletLock(candidate.getMerchantId(), () -> {
                    MerchantWithdrawRequest current = requireRequest(candidate.getRequestId());
                    if (!Set.of(STATUS_APPROVED, "FAILED").contains(current.getStatus())
                            || current.getLastPayoutBlockReason() == null
                            || current.getLastPayoutBlockReason().isBlank()
                            || current.getNextPayoutRetryAt() == null
                            || current.getNextPayoutRetryAt().isAfter(Instant.now())) {
                        return 0;
                    }
                    auditService.appendLog(null, "MERCHANT_WITHDRAW_PAYOUT_RETRY", BIZ_MERCHANT_WITHDRAW,
                            String.valueOf(current.getRequestId()),
                            "备付恢复自动重试（先过备付 gate，台账不足不调渠道）；金额(分)=" + current.getAmountCents()
                                    + "；上次原因=" + current.getLastPayoutBlockReason());
                    self.executePayout(current.getRequestId(), true);
                    return 1;
                });
            } catch (PayoutChannel.PayoutPendingException e) {
                log.warn("funding retry remains PAYING requestId={} orderNo={} reason={}",
                        candidate.getRequestId(), e.channelOrderNo(), e.getMessage());
            } catch (ResponseStatusException e) {
                // §04#21：runWithMerchantWalletLock 已把「渠道结果不确定」映射成 202，
                // 这里按「仍在途」记，别降级成普通失败日志（否则运维会以为重试没发出去）。
                if (e.getStatusCode().value() == HttpStatus.ACCEPTED.value()) {
                    log.warn("funding retry remains PAYING requestId={} reason={}",
                            candidate.getRequestId(), e.getReason());
                } else {
                    log.warn("funding retry failed requestId={} err={}", candidate.getRequestId(), e.toString());
                }
            } catch (Exception e) {
                log.warn("funding retry failed requestId={} err={}", candidate.getRequestId(), e.toString());
            }
        }
        return attempted;
    }

    /**
     * WA-034：备付不足自动重试达到 {@link #FUNDING_RETRY_MAX} 的单，停止无限循环并走标准失败收尾
     * （释放冻结 + 商户失败通知 + 留痕），由人工决定取消或充值后重提。
     *
     * <p>🔴 收尾<b>不能</b>走 {@code self.finalizePayout(...)}：其落库闸门 {@code markPayoutFailed}
     * 的 WHERE 限 {@code status='PAYING'}，而超限单状态是 APPROVED/FAILED ⇒ 永远 0 行 ⇒
     * 走 lost-race 分支静默 return——冻结不释放、通知不发、状态不终态化（假修复，资金悬挂）。
     * 这里用专用 CAS {@link com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper#markFundingRetryExhausted}
     * （WHERE status IN (APPROVED,FAILED)）抢收尾权：1 行=本次收尾，0 行=并发方已收尾跳过。
     *
     * <p>🔴 收尾消息<b>不得</b>携带 {@code NOT_ENOUGH}/{@code 备付金不足} 关键词（详见
     * {@link #finalizeFundingRetryExhaustedOne}）；逐单收尾经 {@code self} 代理进事务。
     */
    private void finalizeFundingRetryExhausted() {
        Instant now = Instant.now();
        for (MerchantWithdrawRequest stale : withdrawMapper.findFundingRetryExhausted(FUNDING_RETRY_MAX)) {
            try {
                // 🔴 逐单经 self 代理进事务：CAS 终态 + 释放冻结 + 通知同一事务，中途失败
                //    整体回滚——绝不留「FAILED 但冻结未释 / 通知丢失」的半收尾态（复核 2026-11-29）。
                self.finalizeFundingRetryExhaustedOne(stale, now);
            } catch (Exception e) {
                log.warn("funding retry exhausted finalize failed requestId={} err={}",
                        stale.getRequestId(), e.toString());
            }
        }
    }

    /**
     * 单笔备付重试超限收尾（§04#1，2026-12-06 / MA-276「锁必须在事务之外」）：
     * 本方法**刻意不带** {@code @Transactional}——旧形态「事务包住锁」的解锁早于提交，
     * 并发收尾方在锁失效窗口里能读到未提交的终态改写。现在是锁最外层，四步
     * （条件更新 CAS 抢收尾权 ⇒ 审计 ⇒ 释放冻结 ⇒ 通知）作为事务体经 {@code self}
     * 代理进 {@link #doFinalizeFundingRetryExhaustedOneTx}，同一事务原子生效。
     *
     * <p>🔴 收尾消息<b>不得</b>携带 {@code NOT_ENOUGH}/{@code 备付金不足} 关键词：
     * {@link #isFundingFailure} 命中会再排下一次重试，收尾就永远收不住。
     * 原始 blockReason 只进审计留痕，不进消息。
     *
     * @return 1=本笔完成收尾；0=条件不满足或并发方已收尾。
     */
    public int finalizeFundingRetryExhaustedOne(MerchantWithdrawRequest stale, Instant now) {
        return runWithMerchantWalletLock(stale.getMerchantId(),
                () -> self.doFinalizeFundingRetryExhaustedOneTx(stale, now));
    }

    /** §04#1：收尾事务体。只在持有钱包锁后进入；必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public int doFinalizeFundingRetryExhaustedOneTx(MerchantWithdrawRequest stale, Instant now) {
        MerchantWithdrawRequest current = requireRequest(stale.getRequestId());
        if (!Set.of(STATUS_APPROVED, "FAILED").contains(current.getStatus())
                || (current.getPayoutRetryCount() == null ? 0 : current.getPayoutRetryCount()) < FUNDING_RETRY_MAX
                || current.getLastPayoutBlockReason() == null
                || current.getLastPayoutBlockReason().isBlank()) {
            return 0;
        }
        log.warn("funding retry exhausted, finalize FAILED requestId={} retryCount={} lastReason={}",
                current.getRequestId(), current.getPayoutRetryCount(), current.getLastPayoutBlockReason());
        // 🔴 CAS 先行：只有真的拿到收尾权才留审计/释放冻结/发通知；
        //    0 行=并发方（另一实例/线程）已收尾，跳过，绝不重复解冻。
        String closingMessage = "备付恢复自动重试已达上限，停止自动重试转人工处理";
        if (withdrawMapper.markFundingRetryExhausted(current.getRequestId(), now, closingMessage) == 0) {
            log.info("funding retry exhausted lost race (already finalized): requestId={}",
                    current.getRequestId());
            return 0;
        }
        auditService.appendLog(null, "MERCHANT_WITHDRAW_PAYOUT_RETRY_EXHAUSTED",
                BIZ_MERCHANT_WITHDRAW, String.valueOf(current.getRequestId()),
                "备付不足自动重试超限（" + current.getPayoutRetryCount()
                        + " 次），停止自动重试转人工处理；最后原因=" + current.getLastPayoutBlockReason());
        // 内存快照与 DB 对齐（通知参数与后续日志读取一致）
        current.setStatus("FAILED");
        current.setPayoutMessage(closingMessage);
        current.setLastPayoutBlockReason(null);
        current.setNextPayoutRetryAt(null);
        current.setUpdatedAt(now);
        merchantWalletService.releaseFrozen(current.getMerchantId(), current.getAmountCents(),
                WITHDRAW, String.valueOf(current.getRequestId()),
                "提现打款失败释放（备付重试超限收尾）");
        notifyWithdrawAfterCommit(current, false, closingMessage);
        return 1;
    }

    private static boolean isFundingFailure(MerchantWithdrawPayoutService.PayoutResult result) {
        String message = result.message() == null ? "" : result.message().toUpperCase(Locale.ROOT);
        return message.contains("NOT_ENOUGH") || message.contains("备付金不足");
    }

    /**
     * 取本次提现单的收款账户快照源。
     *
     * <p>优先级：① 单据上的 payout_account_id（申请时用的那个，最准确）
     * → ② 主体默认账户（老单无 id 时的兜底）。
     *
     * <p>⚠️ <b>不按快照内容出款</b>：快照的 {@code payee_*} 列只用于展示与对账，
     * 真实出款必须解密账户密文（快照里没有明文）。
     */
    private PayoutAccount resolveSnapshotAccount(MerchantWithdrawRequest request) {
        if (request.getPayoutAccountId() != null) {
            PayoutAccount snapshot = payoutAccountMapper.findByAccountId(request.getPayoutAccountId())
                    .orElseThrow(() -> new IllegalStateException(
                            "申请时收款账户已被删除，已解冻，请重新绑定收款账户后重新申请提现"));
            // 高危2：快照账户必须复核 owner/channel/户名/类型与单据快照一致，
            // 删除后回落默认或账户被改绑他人都会把钱打到未经申请确认的收款人。
            if (!PayoutConstants.PAYEE_OWNER_MERCHANT.equals(snapshot.getOwnerType())
                    || !request.getMerchantId().equals(snapshot.getOwnerId())) {
                throw new IllegalStateException("收款账户归属与提现商户不一致，已解冻，请重新申请提现");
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
            if (request.getPayeeAccountType() != null && !request.getPayeeAccountType().isBlank()
                    && !request.getPayeeAccountType().equals(snapshot.getAccountType())) {
                throw new IllegalStateException("收款账户类型与申请快照不一致，已解冻，请重新申请提现");
            }
            // 🔴 P0 第二道防线：账号掩码快照复核。守卫靠「编辑时 409」拦截在途变更，
            //    但任何未来新增的编辑路径若漏接守卫，这里在解密出款**之前**再拦一次：
            //    申请时落库的 payee_account_no_mask 与账户当前掩码不一致 = 账号在申请后被改过，
            //    一律拒付解冻（宁可误伤要求重新申请，也不把钱打去未经申请确认的新账号）。
            if (request.getPayeeAccountNoMask() != null && !request.getPayeeAccountNoMask().isBlank()
                    && snapshot.getAccountNoMask() != null
                    && !request.getPayeeAccountNoMask().equals(snapshot.getAccountNoMask())) {
                throw new IllegalStateException(
                        "收款账号与申请快照不一致（疑似申请后被修改），已解冻，请重新申请提现");
            }
            return snapshot;
        }
        // 历史单无快照 id：才允许回落默认账户（仍须渠道与单据一致）。
        PayoutAccount fallback = payoutAccountService.resolveForApply(
                PayoutConstants.PAYEE_OWNER_MERCHANT, request.getMerchantId(), null);
        if (request.getPayChannel() != null && !request.getPayChannel().isBlank()
                && !"MOCK".equalsIgnoreCase(request.getPayChannel())
                && !request.getPayChannel().equalsIgnoreCase(fallback.getChannel())) {
            throw new IllegalStateException("默认收款账户渠道与提现单不一致，已解冻，请重新申请提现");
        }
        return fallback;
    }

    @Transactional
    public MerchantWithdrawRequest markPaying(long requestId) {
        MerchantWithdrawRequest request = requireRequest(requestId);
        String previousStatus = request.getStatus();
        // 🔴 不再允许 PAYING → PAYING：那等于「本地拦不住重复出款，只剩渠道幂等键」。
        //    提现锁租约 60s 且无看门狗，渠道 I/O 挂过 60s 后第二个请求能拿到锁并重入这里。
        //    陈旧 PAYING 本来就没有合法调用方（review 只发 APPROVED、payout 只发 APPROVED/FAILED），
        //    它的正确处置是 failStalePayingWithdraws：MOCK 置 FAILED 后走 payout 重试，真渠道转人工核对。
        if (!Set.of(STATUS_APPROVED, "FAILED").contains(previousStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不可打款");
        }
        Instant now = Instant.now();
        // CONCURRENCY: 条件 UPDATE 抢出款权：单据没有 @Version，读-改-写之间有窗口；
        // 抢不到（0 行）说明并发方已把状态推走，此时向渠道转账就是重复出款。
        if (withdrawMapper.claimForPayout(requestId, previousStatus, now) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该提现单已有出款在进行中，请稍后刷新查看结果");
        }
        request.setStatus("PAYING");
        request.setUpdatedAt(now);
        request.setNextPayoutRetryAt(null);
        request.setLastPayoutBlockReason(null);
        if ("FAILED".equals(previousStatus)) {
            // FAILED 落账时已释放冻结；重试打款前需重新冻结，保证 PAID consumeFrozen 口径
            merchantWalletService.freezeForWithdraw(request.getMerchantId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(request.getRequestId()), "重试打款重新冻结");
        }
        return request;
    }

    @Transactional
    public MerchantWithdrawRequestDto finalizePayout(long requestId,
                                                     MerchantWithdrawPayoutService.PayoutResult result) {
        // CONCURRENCY: 条件 UPDATE —— 出款权由上游 markPaying 的 claimForPayout（WHERE status=?）抢占，
        // 本方法只回写「本线程刚抢到的那一行」；awaitingUserConfirm 分支写的 PAYING 与原状态同值（幂等），
        // 把单据从 PAYING 推到终态一律走 finalizeIfPaying（UPDATE ... WHERE status='PAYING'，0 行即放弃）。
        MerchantWithdrawRequest request = requireRequest(requestId);
        Instant now = Instant.now();
        request.setPayChannel(result.payChannel());
        request.setPayoutRef(result.payoutRef());
        request.setPayoutMessage(trim(result.message()));
        request.setUpdatedAt(now);
        if (result.awaitingUserConfirm()) {
            // MA-407 确认收款模式：渠道已建单并锁定资金，等用户确认。
            // 🔴 三个「不做」：不落 PAID（钱没到账）、不释放冻结（钱已锁在渠道）、不解幂等键
            //    （用户确认后的回调/查单还要靠 out_bill_no 定位这笔）。
            request.setStatus("PAYING");
            if (withdrawMapper.markAwaitingUserConfirm(requestId, now, result.payChannel(),
                    result.payoutRef(), trim(result.message())) == 0) {
                // 并发回调/查单已推走终态：不能为旧结果存确认票据。
                log.info("sync payout awaiting-confirm lost race: requestId={}", requestId);
                return toDto(requireRequest(requestId));
            }
            // 🔴 票据 key 必须是**渠道单号（idem_key）**，不是 transfer_bill_no：
            //    读取点 confirmTicket() 用 request.getIdemKey() 反查，存的是 transfer_bill_no
            //    会导致「钱锁在渠道、商户却永远拿不到确认入口」（2026-11-23 复核发现）。
            confirmTicketStore.save(MerchantWithdrawPayoutService.billNoOf(request),
                    new PayoutConfirmTicketStore.Ticket(
                            requestId, result.payChannel(), result.confirmPackage(),
                            now.plusSeconds(24 * 3600)));
            request.setNextPayoutRetryAt(null);
            request.setLastPayoutBlockReason(null);
            return toDto(request);
        }
        if (result.success()) {
            request.setStatus("PAID");
            request.setPaidAt(now);
            request.setNextPayoutRetryAt(null);
            request.setLastPayoutBlockReason(null);
            int finalized = withdrawMapper.finalizeIfPaying(requestId, "PAID", now,
                    result.payoutRef(), trim(result.message()));
            if (finalized > 0) {
                // 2026-12-09 复审 #12：渠道列单独补写（条件 UPDATE、幂等）。
                // 不把 payChannel 塞进 finalizeIfPaying 签名——那样会波及全部打款测试桩。
                withdrawMapper.markPayChannel(requestId, result.payChannel());
            }
            if (finalized == 0) {
                log.info("sync payout finalize lost race: requestId={}, target=PAID", requestId);
                return toDto(requireRequest(requestId));
            }
            // V308：拆分记账 —— 渠道实发净额，手续费单列一行（合计仍等于毛额）
            long feeCents = request.getFeeCents() == null ? 0L : request.getFeeCents();
            merchantWalletService.consumeFrozenSplit(
                    request.getMerchantId(),
                    WithdrawFeeCalculator.netPayoutCents(request.getAmountCents(), feeCents),
                    feeCents,
                    WITHDRAW, String.valueOf(request.getRequestId()), "提现打款成功");
            notifyWithdrawAfterCommit(request, true, null);
            return toDto(request);
        }
        request.setStatus("FAILED");
        boolean fundingFailure = isFundingFailure(result);
        boolean firstFundingFailure = fundingFailure
                && (request.getPayoutRetryCount() == null || request.getPayoutRetryCount() == 0);
        String blockReason = fundingFailure ? trim(result.message()) : null;
        Instant nextRetryAt = fundingFailure ? now.plus(FUNDING_RETRY_DELAY) : null;
        request.setLastPayoutBlockReason(blockReason);
        request.setNextPayoutRetryAt(nextRetryAt);
        if (fundingFailure) {
            request.setPayoutRetryCount((request.getPayoutRetryCount() == null ? 0 : request.getPayoutRetryCount()) + 1);
        }
        if (withdrawMapper.markPayoutFailed(requestId, now, result.payoutRef(), trim(result.message()),
                blockReason, nextRetryAt) == 0) {
            // 并发方已落终态：绝不能拿旧失败结果再释放一次冻结。
            log.info("sync payout failure lost race: requestId={}", requestId);
            return toDto(requireRequest(requestId));
        }
        // 2026-12-02（V543）：渠道明确拒绝落标记，重试入口据此拦截同号重试（独立条件 UPDATE，幂等）
        if (result.channelRejected()) {
            withdrawMapper.markChannelRejected(requestId);
        }
        // 打款失败即释放冻结，避免冻结悬挂（与人工 cancelFailed 解冻口径一致；日限额统计仍排除终态）
        merchantWalletService.releaseFrozen(request.getMerchantId(), request.getAmountCents(),
                WITHDRAW, String.valueOf(request.getRequestId()), "提现打款失败释放");
        // 首次备付失败通知一次；后续每小时恢复重试保持静默，成功后再发成功通知。
        if (!fundingFailure || firstFundingFailure) {
            notifyWithdrawAfterCommit(request, false, trim(result.message()));
        }
        return toDto(request);
    }

    /**
     * <b>渠道终态汇聚点</b>（MA-407）：把 PAYING 单据按渠道结果落 PAID / FAILED。
     *
     * <p>三个入口共用这一处（铁律：扣款/释冻类闸放汇聚点，不放各入口）：
     * ① 微信转账结果回调 {@code /api/v2/payout/wechat/transfer-notify}；
     * ② 定时查单收口（回调丢失 / 未配 notify_url）；
     * ③ 商户点「去确认收款」时的即时查单（用户刚确认完，回调可能还没到）。
     *
     * <p>🔴 幂等与并发：靠 {@code UPDATE ... WHERE status='PAYING'}，0 行即整条放弃
     * （已有别人落过终态），绝不重复解冻/重复记账。
     *
     * @return true=本次真的推进了状态
     */
    @Transactional
    public boolean finalizeFromChannel(long requestId, boolean success, String channelOrderNo,
                                       String message) {
        return self.finalizeFromChannel(requestId, success, channelOrderNo, message, false);
    }

    /**
     * @param channelRejected 渠道<b>明确拒绝</b>（可确定未出款）：落 FAILED 时写入标记列，
     *                        重试入口据此拦截同号重试（2026-12-02 二审 P2，V543）。
     */
    @Transactional
    public boolean finalizeFromChannel(long requestId, boolean success, String channelOrderNo,
                                       String message, boolean channelRejected) {
        MerchantWithdrawRequest request = requireRequest(requestId);
        if (!"PAYING".equals(request.getStatus())) {
            log.info("channel finalize skipped (not PAYING): requestId={}, status={}",
                    requestId, request.getStatus());
            return false;
        }
        Instant now = Instant.now();
        String status = success ? "PAID" : "FAILED";
        String ref = channelOrderNo != null && !channelOrderNo.isBlank()
                ? channelOrderNo : request.getPayoutRef();
        if (withdrawMapper.finalizeIfPaying(requestId, status, now, ref, trim(message)) == 0) {
            log.info("channel finalize lost race: requestId={}, target={}", requestId, status);
            return false;
        }
        // 2026-12-02（V543）：明确拒绝独立落标记（不动 finalizeIfPaying 签名——加列不波及测试桩）
        if (!success && channelRejected) {
            withdrawMapper.markChannelRejected(requestId);
        }
        long feeCents = request.getFeeCents() == null ? 0L : request.getFeeCents();
        if (success) {
            merchantWalletService.consumeFrozenSplit(request.getMerchantId(),
                    WithdrawFeeCalculator.netPayoutCents(request.getAmountCents(), feeCents), feeCents,
                    WITHDRAW, String.valueOf(requestId), "提现到账（渠道确认收款）");
        } else {
            merchantWalletService.releaseFrozen(request.getMerchantId(), request.getAmountCents(),
                    WITHDRAW, String.valueOf(requestId), "提现打款失败释放（渠道终态）");
        }
        // 票据按渠道单号（idem_key）存，故清理也必须用同一个键（用 payoutRef 会残留到 TTL 到期）
        confirmTicketStore.clear(MerchantWithdrawPayoutService.billNoOf(request));
        auditService.appendLog(0L,
                success ? "MERCHANT_WITHDRAW_PAYOUT_CONFIRMED" : "MERCHANT_WITHDRAW_PAYOUT_CHANNEL_FAILED",
                BIZ_MERCHANT_WITHDRAW, String.valueOf(requestId),
                "渠道终态=" + status + "；渠道单号=" + ref + "；" + trim(message));
        if (success && platformFundService != null) {
            // 资金池流水是 REQUIRES_NEW 独立提交：在本事务内登记时，若后续审计/通知或
            // 提交本身回滚，PAID 没落库而台账已扣钱。挂 afterCommit 与 executePayout
            // 「finalize 提交后登记」同口径；无事务同步时直接登记。
            String payChannel = request.getPayChannel();
            long netCents = Math.max(0L, request.getAmountCents() - feeCents);
            if (org.springframework.transaction.support.TransactionSynchronizationManager
                    .isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager
                        .registerSynchronization(
                                new org.springframework.transaction.support.TransactionSynchronization() {
                                    @Override
                                    public void afterCommit() {
                                        platformFundService.recordPayoutQuietly(
                                                payChannel, netCents, requestId);
                                    }
                                });
            } else {
                platformFundService.recordPayoutQuietly(payChannel, netCents, requestId);
            }
        }
        notifyWithdrawAfterCommit(request, success, message);
        return true;
    }

    /**
     * 提现结果通知在事务提交后发：NotificationService 可能同步调微信 HTTP，
     * 放在扣款/释冻事务里会长时间持锁。重复回调/CAS 未推进的路径不会走到这里。
     */
    private void notifyWithdrawAfterCommit(MerchantWithdrawRequest request, boolean success,
                                           String failureMessage) {
        if (notificationService == null || userMerchantRepository == null) {
            return;
        }
        // NotificationService 统一负责站内信同事务落库与外部渠道 afterCommit；这里不能再包一层。
        notifyWithdrawOperators(request, success, failureMessage);
    }

    private void notifyWithdrawOperators(MerchantWithdrawRequest request, boolean success,
                                         String failureMessage) {
        try {
            List<OpsUserMerchant> binds = userMerchantRepository.findActiveByMerchantId(request.getMerchantId());
            if (binds.isEmpty()) {
                return;
            }
            // 模板 character_string5 只接受数字/字母/符号，不能填中文商户名。
            String account = request.getMerchantId();
            long amount = request.getAmountCents() == null ? 0L : request.getAmountCents();
            long fee = request.getFeeCents() == null ? 0L : request.getFeeCents();
            String requestTime = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")
                    .withZone(ZONE)
                    .format(request.getCreatedAt() == null ? Instant.now() : request.getCreatedAt());
            Map<String, String> params = new java.util.LinkedHashMap<>();
            params.put("amount", yuan(amount));
            params.put("fee", yuan(fee));
            params.put("receivedAmount", yuan(Math.max(0L, amount - fee)));
            params.put("account", account);
            params.put("requestTime", requestTime);
            // WA-025：站内信 body 与运营台都该看到真实失败原因（trim，null→""），不再归一化成「其他原因」；
            // 微信卡片侧由 ExternalNotificationDispatcher.withdrawFailureEnum 映射成已过审枚举，不会把长中文塞进卡片。
            params.put("failureReason", success ? "" : realWithdrawFailureReason(failureMessage));
            for (OpsUserMerchant bind : binds) {
                if (bind.getUserId() == null) {
                    continue;
                }
                try {
                    if (success) {
                        notificationService.send("MERCHANT", bind.getUserId(), request.getMerchantId(),
                                "merchant_withdraw_success", params, "WITHDRAW_SUCCESS",
                                String.valueOf(request.getRequestId()));
                    } else {
                        notificationService.send("MERCHANT", bind.getUserId(), request.getMerchantId(),
                                "merchant_withdraw_failed", params, "WITHDRAW_FAILED",
                                String.valueOf(request.getRequestId()));
                    }
                } catch (Exception e) {
                    log.warn("withdraw notification failed requestId={} userId={}: {}",
                            request.getRequestId(), bind.getUserId(), e.toString());
                }
            }
        } catch (Exception e) {
            log.warn("withdraw notification dispatch failed requestId={}", request.getRequestId(), e);
        }
    }

    /**
     * WA-025：通知参数传真实失败原因（trim，null→""）——47003 省略字段恢复后站内信/运营台能看到原始原因。
     * 历史上的 normalizeWithdrawFailureReason 只服务微信卡片枚举映射，卡片侧映射现在收口在
     * ExternalNotificationDispatcher.withdrawFailureEnum；本方法保留供其它调用方继续使用。
     */
    private static String realWithdrawFailureReason(String message) {
        return message == null ? "" : message.trim();
    }

    /** 与「提现失败提醒」模板审核通过的枚举逐字对齐；未过审原因归入可用大类。 */
    private static String normalizeWithdrawFailureReason(String message) {
        String raw = message == null ? "" : message.toUpperCase(Locale.ROOT);
        if (raw.contains("SENDNUM_LIMIT") || raw.contains("次数") || raw.contains("COUNT_LIMIT")) {
            return "提现次数超限";
        }
        if (raw.contains("账户") || raw.contains("银行卡") || raw.contains("ACCOUNT")
                || raw.contains("BANK") || raw.contains("拒收") || raw.contains("REJECT")) {
            return "账户信息有误";
        }
        return "其他原因";
    }

    /**
     * 微信转账结果回调收口（MA-407 确认收款模式）。
     *
     * <p>🔴 <b>为什么不放在控制器里查库</b>：`..api..` 不许依赖 `..mapper..`
     * （{@code TradeArchitectureTest.controllersShouldNotDependOnMappers}）。控制器只负责验签与
     * 抽字段，定位单据 / 判终态 / 落账 / 留痕全部收在这里——顺带保证「回调」与「定时查单」
     * 走的是同一套终态语义（都进 {@link #finalizeFromChannel} 的条件 UPDATE）。
     *
     * @return 命中的提现单 requestId；未命中返回 empty（已留痕，调用方回 2xx 免得微信反复重投）
     */
    public Optional<Long> handleTransferNotify(String outBillNo, String state, String transferBillNo) {
        return handleTransferNotify(outBillNo, state, transferBillNo, null, null);
    }

    /**
     * 带金额/收款人核验的回调收口：终态落账前必须核 transfer_amount == 单据净额、
     * openid == 快照账户解密账号。缺失/不一致不落终态（保持 PAYING 查单/人工），
     * 防串单/改金额回调把冻结按错误事实释放或消费。
     */
    public Optional<Long> handleTransferNotify(String outBillNo, String state, String transferBillNo,
                                               Long transferAmountCents, String openid) {
        if (outBillNo == null || outBillNo.isBlank()) {
            return Optional.empty();
        }
        Optional<MerchantWithdrawRequest> hit = withdrawMapper.findByIdemKey(outBillNo);
        if (hit.isEmpty()) {
            log.warn("wechat transfer notify 未匹配到提现单: outBillNo={}, state={}", outBillNo, state);
            auditService.appendLog(null, "WECHAT_PAYOUT_NOTIFY_UNMATCHED", BIZ_MERCHANT_WITHDRAW,
                    outBillNo, "转账结果通知 state=" + state + "（无对应提现单）");
            return Optional.empty();
        }
        long requestId = hit.get().getRequestId();
        if (WeChatTransferClient.isSuccessState(state)
                || WeChatTransferClient.isTerminalFailState(state)) {
            long fee = hit.get().getFeeCents() == null ? 0L : hit.get().getFeeCents();
            long netCents = Math.max(0L, hit.get().getAmountCents() - fee);
            String expectedOpenid = null;
            try {
                PayoutAccount snapshot = resolveSnapshotAccount(hit.get());
                expectedOpenid = payoutAccountService.resolveForPayout(snapshot).accountNoPlain;
            } catch (RuntimeException e) {
                log.warn("wechat transfer notify payee resolve failed requestId={} err={}",
                        requestId, e.toString());
            }
            if (transferAmountCents == null || transferAmountCents != netCents
                    || openid == null || openid.isBlank()
                    || expectedOpenid == null || !expectedOpenid.equals(openid.trim())) {
                log.warn("wechat transfer notify amount/payee mismatch requestId={} state={} "
                                + "amountPresent={} amountMatch={} openidPresent={}",
                        requestId, state, transferAmountCents != null,
                        transferAmountCents != null && transferAmountCents == netCents,
                        openid != null && !openid.isBlank());
                auditService.appendLog(null, "WECHAT_PAYOUT_NOTIFY_MISMATCH", BIZ_MERCHANT_WITHDRAW,
                        String.valueOf(requestId),
                        "回调金额/收款人核验不通过，保持 PAYING 待查单人工核对 state=" + state);
                return Optional.of(requestId);
            }
        }
        // 终态判定走渠道状态的唯一真值源（MA-409）：此前这里手抄了一份字面量且含 CANCELING
        // ⇒ 渠道还在「撤销中」就落 FAILED 释放冻结。CANCELING 是非终态，等它走到 CANCELLED 再收口。
        if (WeChatTransferClient.isSuccessState(state)) {
            // WA-001：必须经 self 代理进入 @Transactional 的 finalizeFromChannel——裸自调用绕过
            // 代理令事务失效，终态 UPDATE 先独立提交、钱包步失败即冻结悬挂（查单路径 :1057 同款）。
            self.finalizeFromChannel(requestId, true, transferBillNo, "微信转账到账（用户已确认收款）");
        } else if (WeChatTransferClient.isTerminalFailState(state)) {
            // WA-001：同上——FAILED 分支裸调时状态已落 FAILED 而冻结未释放，重试 markPaying 会二次冻结。
            // 2026-12-02（三审 P2）：渠道回调报终态失败 = 渠道明确拒绝（钱确定没出）⇒ channelRejected=true，
            // 否则确认收款模式（默认模式）下收口成 FAILED 的单不会被重试入口拦，仍拿旧单号撞渠道。
            self.finalizeFromChannel(requestId, false, transferBillNo, "微信转账终态=" + state + "（回调）", true);
        } else {
            // 非终态（WAIT_USER_CONFIRM / ACCEPTED / PROCESSING / TRANSFERING / CANCELING）与未知 state：
            // 不动单据，等下一次通知或定时查单——这里绝不能当失败处理（会误释放冻结）。
            log.info("wechat transfer notify 非终态忽略: requestId={}, state={}", requestId, state);
        }
        return Optional.of(requestId);
    }

    /**
     * 商户取「去确认收款」票据（MA-407 确认模式）。
     *
     * <p>顺带做一次<b>即时查单收口</b>：用户可能刚在微信里确认完、回调还没到，
     * 此时本地仍是 PAYING。查单发现已成功就当场落 PAID 并返回「已到账」，
     * 免得商户反复点确认（微信侧会回「单据已终态」）。
     */
    public PayoutConfirmTicket confirmTicket(Long userId, long requestId) {
        MerchantWithdrawRequest request = requireRequest(requestId);
        // 多商户绑定时按单据所属商户校验归属（同 withdrawMine）；此前 resolveMerchantId(userId, null)
        // 对多商户直接抛「请指定提现商户」，第二商户的确认收款入口永远打不开。
        resolveMerchantId(userId, request.getMerchantId());
        // 与写入侧（finalizePayout）同一个键：渠道单号/幂等键，历史单据缺键时按同一规则补齐
        String billNo = MerchantWithdrawPayoutService.billNoOf(request);
        weChatQueryClosure(request, billNo);
        MerchantWithdrawRequest fresh = requireRequest(requestId);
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

    /** 微信单查询收口（走通道抽象，未实现查单的通道返回 empty ⇒ 保持现状转人工）。 */
    private void weChatQueryClosure(MerchantWithdrawRequest request, String idemKey) {
        if (idemKey == null || idemKey.isBlank()) {
            return;
        }
        try {
            Optional<PayoutChannel.BillState> state = payoutChannelRegistry.find(request.getPayChannel())
                    .flatMap(channel -> channel.queryBill(idemKey));
            if (state.isEmpty()) {
                return;
            }
            PayoutChannel.BillState bill = state.get();
            if ((bill.success() || bill.failed()) && !verifyQueryBill(request, bill)) {
                return;
            }
            if (bill.success()) {
                self.finalizeFromChannel(request.getRequestId(), true, bill.channelOrderNo(),
                        "查单确认已到账");
            } else if (bill.failed()) {
                // 2026-12-02（三审 P2）：查单确认渠道终态失败 = 明确拒绝 ⇒ 置 channelRejected（同回调分支）
                self.finalizeFromChannel(request.getRequestId(), false, bill.channelOrderNo(),
                        "查单确认渠道终态=" + bill.rawState() + "（" + bill.detail() + "）", true);
            }
        } catch (RuntimeException e) {
            log.warn("payout query closure failed requestId={} err={}", request.getRequestId(), e.toString());
        }
    }

    /**
     * 查单终态双核（同回调 handleTransferNotify）：金额须等于单据净额、收款人
     * （渠道返回时）须等于快照账户。微信查单金额缺失 fail-closed；支付宝查单
     * 应答不保证带金额/收款人，带出时核、不带时放行（残留见报告）。
     */
    private boolean verifyQueryBill(MerchantWithdrawRequest request, PayoutChannel.BillState bill) {
        long fee = request.getFeeCents() == null ? 0L : request.getFeeCents();
        long netCents = Math.max(0L, request.getAmountCents() - fee);
        boolean wechat = "WECHAT".equalsIgnoreCase(request.getPayChannel());
        if ((wechat && bill.amountCents() == null)
                || (bill.amountCents() != null && bill.amountCents() != netCents)) {
            log.warn("payout query amount mismatch requestId={} channel={} amountPresent={}",
                    request.getRequestId(), request.getPayChannel(), bill.amountCents() != null);
            auditService.appendLog(null, "WECHAT_PAYOUT_NOTIFY_MISMATCH", BIZ_MERCHANT_WITHDRAW,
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
                log.warn("payout query payee resolve failed requestId={} err={}",
                        request.getRequestId(), e.toString());
            }
            if (expected == null || !expected.equals(bill.payeeAccountNo().trim())) {
                auditService.appendLog(null, "WECHAT_PAYOUT_NOTIFY_MISMATCH", BIZ_MERCHANT_WITHDRAW,
                        String.valueOf(request.getRequestId()),
                        "查单收款人核验不通过，保持 PAYING 待人工核对 state=" + bill.rawState());
                return false;
            }
        }
        return true;
    }

    /** 确认收款票据（对外返回体；不含任何敏感账号信息）。 */
    public record PayoutConfirmTicket(Long requestId, String packageInfo, Instant expireAt,
                                      Long amountCents, String payChannel) {
    }

    /** 申请/审核落库结果：是否需要在事务提交后发起打款。 */
    public record PayoutGate(MerchantWithdrawRequestDto dto, boolean shouldPayout, long requestId) {
        static PayoutGate done(MerchantWithdrawRequestDto dto) {
            return new PayoutGate(dto, false, dto.requestId() == null ? 0L : dto.requestId());
        }

        static PayoutGate needPayout(MerchantWithdrawRequestDto dto) {
            return new PayoutGate(dto, true, dto.requestId());
        }
    }

    /** 打款卡 PAYING 的超时阈值：见 {@link WithdrawPayoutPolicy#PAYING_TIMEOUT_MINUTES}（P3-1b 单点化）。 */
    static final long PAYING_TIMEOUT_MINUTES = WithdrawPayoutPolicy.PAYING_TIMEOUT_MINUTES;

    /**
     * PAYING 超时的兜底扫描（MA-407 后分两步）。
     *
     * <p>🔴 <b>本方法刻意不加 {@code @Transactional}</b>：第 ① 步要向渠道查单（HTTP I/O），
     * 渠道调用绝不能包在数据库事务里（长事务 + 锁等待，`check:tx-boundary-channel-call` 也会红）。
     *
     * <p>处置顺序：
     * <ol>
     *   <li><b>先查单</b>：确认模式下的 PAYING 单据大多是「用户在微信里确认了、回调还没到」，
     *       查单能直接收口成 PAID / FAILED —— 这是把「卡 PAYING」变成「自动到账」的关键一步；</li>
     *   <li>查不到终态才走原策略：MOCK 置 FAILED 解冻（可重试）；真实渠道保持 PAYING 转人工
     *       （F3：回执丢失时自动失败 = 双重支出）。</li>
     * </ol>
     *
     * @return 本次推进（落终态）的单数
     */
    public int failStalePayingWithdraws() {
        Instant cutoff = Instant.now().minus(PAYING_TIMEOUT_MINUTES, java.time.temporal.ChronoUnit.MINUTES);
        List<MerchantWithdrawRequest> stale =
                withdrawMapper.findByStatusAndUpdatedAtBefore("PAYING", cutoff);
        int progressed = 0;
        for (MerchantWithdrawRequest staleRequest : stale) {
            try {
                // ① 渠道查单收口（事务外）
                if ("PAYING".equals(staleRequest.getStatus())) {
                    weChatQueryClosure(staleRequest, staleRequest.getIdemKey());
                }
                // ② 仍未终态才按超时策略处理（独立短事务 + 钱包锁）
                if (self.failSingleStalePaying(staleRequest.getRequestId())) {
                    progressed++;
                }
            } catch (Exception e) {
                log.warn("stale PAYING merchant withdraw sweep failed requestId={} err={}",
                        staleRequest.getRequestId(), e.toString());
            }
        }
        return progressed;
    }

    /**
     * PAYING 超时单笔收口（§04#1，2026-12-06 / MA-276「锁必须在事务之外」）：
     * 本方法**刻意不带** {@code @Transactional}——旧形态「事务包住锁」的解锁早于提交，
     * 并发方（渠道回调/查单收口）在锁失效窗口里读不到未提交的 FAILED 终态。
     * 现在是锁最外层（锁键所需的 merchantId 先做一次只读查询，锁内正文重查为准），
     * 事务体经 {@code self} 代理进 {@link #doFailSingleStalePayingTx}。
     */
    public boolean failSingleStalePaying(long requestId) {
        return runWithMerchantWalletLock(requireRequest(requestId).getMerchantId(),
                () -> self.doFailSingleStalePayingTx(requestId));
    }

    /** §04#1：超时收口事务体。只在持有钱包锁后进入；必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public boolean doFailSingleStalePayingTx(long requestId) {
        MerchantWithdrawRequest request = requireRequest(requestId);
        if (!"PAYING".equals(request.getStatus())) {
            return false;
        }
        // F3 判据单点化（P3-1b）：真实渠道回执丢失时自动置 FAILED = 双重支出，禁止
        if (!WithdrawPayoutPolicy.mayAutoFailOnPayingTimeout(request.getPayChannel())) {
            log.warn("stale PAYING merchant withdraw on real channel left for manual reconciliation requestId={} channel={}",
                    requestId, request.getPayChannel());
            // 2026-12-02（三审 P1）：真实渠道回执丢失禁止自动 FAILED，落异常卡点（dedupScope 按单去重，
            // 不借位 order_id 避免撞 V215 ops_exception_order_id_fkey 外键）。已有 OPEN 卡点时抑制每 10 分钟重复写审计。
            String dedupScope = "MW:" + requestId;
            boolean alreadyOpen = opsExceptionService != null
                    && opsExceptionService.hasOpen("WITHDRAW_PAYING_MANUAL", dedupScope);
            if (opsExceptionService != null) {
                opsExceptionService.report("WITHDRAW_PAYING_MANUAL", "CRITICAL",
                        new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                        dedupScope,
                        "真实渠道提现卡在打款中，需人工核对",
                        "requestId=" + requestId + " merchant=" + request.getMerchantId()
                                + " amountCents=" + request.getAmountCents()
                                + " channel=" + request.getPayChannel()
                                + " idemKey=" + request.getIdemKey()
                                + "：真实渠道回执丢失禁止自动置 FAILED（双重支出），请到渠道后台核对后人工收口");
            }
            if (!alreadyOpen) {
                auditService.appendLog(0L, "MERCHANT_WITHDRAW_PAYOUT_STALE_MANUAL", BIZ_MERCHANT_WITHDRAW,
                        String.valueOf(requestId),
                        WithdrawPayoutPolicy.payingTimeoutManualNote(request.getPayChannel(), request.getAmountCents()));
            }
            return false;
        }
        // 🔴 条件 UPDATE：与渠道回调/查单收口并发时，拿快照直写会覆盖已落终态的单
        if (withdrawMapper.finalizeIfPaying(requestId, "FAILED", Instant.now(), request.getPayoutRef(),
                WithdrawPayoutPolicy.payingTimeoutFailMessage(PAYING_TIMEOUT_MINUTES)) == 0) {
            return false;
        }
        merchantWalletService.releaseFrozen(request.getMerchantId(), request.getAmountCents(),
                WITHDRAW, String.valueOf(request.getRequestId()), "提现打款超时释放");
        auditService.appendLog(0L, "MERCHANT_WITHDRAW_PAYOUT_TIMEOUT", BIZ_MERCHANT_WITHDRAW,
                String.valueOf(requestId),
                WithdrawPayoutPolicy.payingTimeoutAutoNote(request.getAmountCents()));
        return true;
    }

    private void validateAmount(String merchantId, long amountCents, PayoutAccount payeeAccount) {
        if (amountCents < policy.merchantMinAmountCents()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "最低提现 " + yuan(policy.merchantMinAmountCents()) + " 元");
        }        // V307 补单笔上限：原先只控下限与单日，运营手工输入大额无代码层拦截
        if (policy.merchantMaxAmountCents() > 0 && amountCents > policy.merchantMaxAmountCents()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单笔提现上限 " + yuan(policy.merchantMaxAmountCents()) + " 元");
        }
        MerchantWalletAccount account = merchantWalletService.ensureAccount(merchantId);
        long available = value(account.getBalanceCents()) - value(account.getFrozenCents());
        // 🔴 V308：扣掉「已入钱包但还没到 T+1 可提现日」的钱。
        //    settleAfter 此前只是展示字段 —— creditWalletIfLedgerOnly 下单即入钱包，
        //    商户能当天提走昨天货款，T+1 风控（等退款/争议窗口）形同虚设。
        long pendingSettle = pendingSettleAmount(merchantId);
        if (available - pendingSettle < amountCents) {
            String extra = pendingSettle > 0
                    ? "（含待结算 " + yuan(pendingSettle) + " 元，需到可提现日之后）"
                    : "";
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "可用余额不足" + extra);
        }
        Instant start = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant();
        long used = withdrawMapper.sumAmountByMerchantSince(merchantId, start);
        // 2026-12-09 复审 #13：0 = 不限制（WithdrawPolicyResolver:24 口径）。
        // 缺 > 0 守卫时，运营按提示把日限额填 0 反而会把该侧提现全部禁掉；
        // 单笔上限有同款守卫，日限额此前漏了。
        long dailyLimit = policy.merchantDailyLimitCents();
        if (dailyLimit > 0 && used + amountCents > dailyLimit) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "超过单日提现限额");
        }
        validateChannelLimits(payeeAccount, amountCents, start);
    }

    /**
     * 渠道维度限额校验（V308）。
     *
     * <p>🔴 <b>为什么必须在申请时拦，而不是等渠道拒</b>：渠道硬拒时钱已冻结、状态已 PAYING，
     * 只能转人工释放冻结 —— 商户体验是「申请成功但迟迟不到账」。三个维度分别对应：
     * <ol>
     *   <li><b>单笔</b> —— 微信默认 ¥200（2026-10-06 用户纠正：200 是<b>单笔</b>，不是总额）；</li>
     *   <li><b>单收款人单日</b> —— 同一收款账户当日累计（微信 ¥2000）；</li>
     *   <li><b>单通道当日总额</b> —— 该打款通道<b>全平台</b>当日累计（微信单商户号 ¥5 万，
     *       是<b>共享池</b>，不是每商户各一份）。</li>
     * </ol>
     *
     * <p><b>限额取渠道硬限与运营限的更严者</b>（{@link PayoutChannelLimits#effective}）——
     * 运营限额可以把渠道额度调更小，但<b>永远调不松</b>（那等于让商户撞渠道拒单）。
     *
     * <p>⚠️ 三维度都基于 {@code createdAt 当日 + 非终态单}统计，与
     * {@link com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper} 内各查询口径一致；
     * 打款失败置 FAILED 会<b>释放额度</b>（商户可重新申请），与商户维度日限额口径一致。
     *
     * <p>🔴 <b>「单通道当日总额」维度必须加平台级短锁</b>：单商户钱包锁串行不了两个商户，
     * 两个商户并发申请时都读到旧额度各自放行 ⇒ 合计可超渠道日额度（渠道拒单 → PAYING→FAILED→解冻）。
     * 锁 key = 渠道+日期，持有到申请落库事务提交/回滚之后才释放（见 {@link #assertChannelDailyTotalUnderLock}）。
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
                policy.merchantMaxAmountCents(), 0L, policy.merchantDailyLimitCents());
        PayoutChannelLimits limits = channel.channelLimits().effective(opsLimits);

        if (limits.hasSingleLimit() && amountCents > limits.singleCents()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    channel.channel() + " 单笔提现上限 " + yuan(limits.singleCents())
                            + " 元（渠道额度限制，超出请分次提现或改用其它通道）");
        }
        if (limits.hasPerPayeeDailyLimit() && payeeAccount.getAccountId() != null) {
            // 2026-12-09 复审 #2：单收款人单日额度必须跨主体（商户单 + 线长单），
            // 同一 openid 既收货款又收佣金时，只查商户表会各算一半、超额被渠道拒。
            long payeeUsed = payoutAccountService.sumPaidAmountByPayeeIdentitySince(payeeAccount, dayStart);
            if (payeeUsed + amountCents > limits.perPayeeDailyCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        "该收款账户今日已提现 " + yuan(payeeUsed) + " 元，"
                                + channel.channel() + " 单收款人单日上限 " + yuan(limits.perPayeeDailyCents())
                                + " 元（超出请明日再试或改用其它通道）");
            }
        }
        if (limits.hasDailyTotalLimit()) {
            // 2026-12-09 复审 #1：必须走联合方法（商户单 + 线长单）。
            // 微信 ¥5 万/日 限的是整个商户号共享池，只查商户表等于把池子算小一半。
            assertChannelDailyTotalUnderLock(channel, payeeAccount.getChannel(), amountCents, dayStart,
                    limits);
        }
    }

    /**
     * WA-026：分→元的仓内标准单源实现。此前这里是 double 除法（cents / 100.0 再
     * String.format），与仓内其它路径（BigDecimal.valueOf(cents, 2).toPlainString()）
     * 两套并存；统一收敛到 BigDecimal 保两位小数、无浮点误差，且 500 分输出 "5.00"
     * 而非 double 的 "5.0"。
     */
    private static String yuan(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    /**
     * 已入钱包但尚未到 T+1 可提现日的金额（分）。
     *
     * <p><b>为何做成「查询式扣减」而不是「入账时冻结」</b>：改入账路径要动分账主链路
     * （含幂等、冲正、部分退款重算），风险面远大于收益；而且商户钱包的 {@code frozen_cents}
     * 已被提现流程独占占用，再塞一种语义会让「提现冻结」与「待结算冻结」互相污染，
     * 出问题时无法区分谁该解冻。
     *
     * <p><b>代价</b>：每次提现多一次 {@code order_revenue_split} 聚合查询。
     * 提现是人工触发的低频操作，这个代价可接受（与 {@link WithdrawPolicyResolver}
     * 每次读 SystemConfig 同理——都不缓存，避免「刚改的限额不生效」）。
     *
     * <p>⚠️ 依赖注入缺失时返回 0（=不拦截）而非抛错：这是<b>收紧</b>型闸门，
     * 取 0 意味着回到接入前行为；反过来 fail-closed 会在装配异常时让所有提现全挂。
     */
    private long pendingSettleAmount(String merchantId) {
        if (orderRevenueSplitMapper == null) {
            return 0L;
        }
        // CB-035：解锁时刻可配（0-23 点，默认 0=次日零点即解冻）。只挪「能提」的时刻，
        // 不动日结/入账/账单展示——settleAfter 仍=T+1。
        int unlockHour = systemConfigService == null
                ? 0
                : systemConfigService.getInt(SystemConfigService.MERCHANT_WITHDRAW_SETTLE_UNLOCK_HOUR, 0);
        return orderRevenueSplitMapper.sumWalletCreditedButNotYetWithdrawable(
                merchantId, unlockedThroughDate(LocalDate.now(ZONE), java.time.LocalTime.now(ZONE), unlockHour));
    }

    /**
     * CB-035：settleAfter ≤ 该日期的分账已可提现（闸门 SQL 口径为 {@code gt(settleAfter, 该日期)}）。
     *
     * <p>unlockHour 点前，昨天的销售款（settleAfter=今天）尚未解锁 ⇒ 返回昨天；
     * 到点后返回今天。unlockHour=0 时恒返回今天（次日零点即解冻）。</p>
     */
    static java.time.LocalDate unlockedThroughDate(java.time.LocalDate today, java.time.LocalTime now, int unlockHour) {
        int hour = Math.min(Math.max(unlockHour, 0), 23);
        return now.getHour() >= hour ? today : today.minusDays(1);
    }

    private String resolveMerchantId(Long userId, String merchantIdParam) {
        Set<String> merchantIds = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (merchantIds == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "运营账号请走后台调账/代提现");
        }
        if (merchantIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未绑定商户");
        }
        if (merchantIdParam != null && !merchantIdParam.isBlank()) {
            String mid = merchantIdParam.trim();
            if (!merchantIds.contains(mid)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "提现商户与账号绑定不一致");
            }
            return mid;
        }
        if (merchantIds.size() > 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定提现商户");
        }
        return merchantIds.stream().sorted(Comparator.naturalOrder()).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "未绑定商户"));
    }

    private Merchant requireMerchant(String merchantId) {
        if (merchantId == null || merchantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户 ID 无效");
        }
        return merchantMapper.findById(merchantId.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "商户不存在"));
    }

    private MerchantWithdrawRequest requireRequest(long requestId) {
        return withdrawMapper.findById(requestId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "提现单不存在"));
    }

    private MerchantWalletAccountDto toAccountDto(Merchant merchant) {
        MerchantWalletAccount account = merchantWalletService.findAccount(merchant.getMerchantId());
        long balance = account == null ? 0L : value(account.getBalanceCents());
        long frozen = account == null ? 0L : value(account.getFrozenCents());
        // CB-035：availableCents 与 V308 提现闸门同口径（扣 T+1 待结算），并把待结算透出给运营台
        long pendingSettle = account == null ? 0L : pendingSettleAmount(merchant.getMerchantId());
        // CB-086：仅余额为负时补账龄（负余额是少数，避免列表页对每行都查账本）
        MerchantWalletArrearsService.Arrears arrears =
                balance < 0 ? walletArrearsService.arrearsOf(merchant.getMerchantId()).orElse(null) : null;
        return new MerchantWalletAccountDto(
                merchant.getMerchantId(),
                merchant.getMerchantName(),
                // 脱敏车道：运营钱包账户列表与商户列表同口径，联系电话后端脱敏
                com.aicabinet.common.util.PhoneMask.mask(merchant.getContactPhone()),
                merchant.getStatus(),
                balance,
                frozen,
                Math.max(0, balance - frozen - pendingSettle),
                pendingSettle,
                arrears == null || arrears.since() == null ? null : arrears.since().toString(),
                arrears == null || arrears.ageDays() < 0 ? null : arrears.ageDays()
        );
    }

    /**
     * CB-086：欠款名单 CSV（线下追缴用）。口径与 {@code walletArrearsService.negativeAccounts()} 同源：
     * **包含**账龄不可判的欠款人（ageDays 留空），按欠款金额降序。仅返回当前运营有范围的商户。
     * 前端以 blob 下载（管理端 token 在 sessionStorage，不能裸链）。
     */
    @Transactional(readOnly = true)
    public String arrearsCsv(Long operatorId) {
        // 安全路2：导出是列表的超集（不翻页、直接落盘且含联系电话）⇒ 双码 AND（导出码 + 列表码），
        // 与 Controller 注解及其它导出端点同口径；service 层再各查一次防内部直调绕过。
        permissionService.requirePermission(operatorId, PERM_OPS_FINANCE_EXPORT);
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_WITHDRAW_LIST);
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        StringBuilder sb = new StringBuilder(csvHeader());
        if (allowed.isEmpty()) {
            return sb.toString();
        }
        // 处置提示与配置同源：阈值改了文案跟着变，不写死 90（否则报表会撒谎）
        int lockDays = walletArrearsService.lockThresholdDays();
        List<MerchantWalletArrearsService.Arrears> arrears =
                walletArrearsService.negativeAccounts().stream()
                        .filter(a -> allowed.contains(a.merchantId()))
                        .sorted(Comparator.comparingLong(
                                MerchantWalletArrearsService.Arrears::arrearsCents).reversed())
                        .toList();
        // 批量预取商户（原循环内 findById = N+1，铁律 88②）：按非空主键一次 IN 查回；
        // 四参 toMap 带合并函数与 HashMap factory 防重复键异常。
        Map<String, Merchant> merchants = arrears.isEmpty() ? Map.of()
                : merchantMapper.findAllById(arrears.stream()
                                .map(MerchantWalletArrearsService.Arrears::merchantId)
                                .distinct().toList())
                        .stream()
                        .collect(java.util.stream.Collectors.toMap(
                                Merchant::getMerchantId, m -> m, (a, b) -> a,
                                java.util.HashMap::new));
        for (MerchantWalletArrearsService.Arrears a : arrears) {
            Merchant m = merchants.get(a.merchantId());
            String phone = m == null ? "" : firstNonBlank(m.getContactPhone(), m.getAlertContactPhone());
            String hint;
            if (a.ageDays() < 0) {
                hint = "账龄不可判（无流水），人工核对";
            } else if (lockDays > 0 && a.ageDays() >= lockDays) {
                hint = "已满 " + lockDays + " 天（可停售；核销需商户非 ACTIVE）";
            } else if (lockDays > 0) {
                hint = "未满 " + lockDays + " 天";
            } else {
                hint = "锁柜已关闭（仅告警）";
            }
            // 统一走 CsvCells：CSV 公式注入中和 + RFC 转义（审计 P1-7 纪律）
            sb.append(CsvCells.escape(a.merchantId())).append(',')
                    .append(CsvCells.escape(m == null ? "" : m.getMerchantName())).append(',')
                    // 脱敏车道：欠款 CSV 落盘电话脱敏，全号走商户详情（编辑权限）查看
                    .append(CsvCells.escape(
                            com.aicabinet.common.util.PhoneMask.mask(phone))).append(',')
                    .append(CsvCells.escape(m == null ? "" : m.getStatus())).append(',')
                    .append(BigDecimal.valueOf(a.arrearsCents(), 2).toPlainString()).append(',')
                    .append(CsvCells.escape(a.since() == null ? "" : a.since().toString())).append(',')
                    .append(a.ageDays() < 0 ? "" : String.valueOf(a.ageDays())).append(',')
                    .append(CsvCells.escape(hint))
                    .append('\n');
        }
        return sb.toString();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private static String csvHeader() {
        // BOM 让 Excel 按 UTF-8 打开中文表头
        return "\uFEFF商户编号,商户名称,联系电话,商户状态,欠款金额(元),欠款起算日,账龄(天),处置提示\n";
    }

    private MerchantWithdrawRequestDto toDto(MerchantWithdrawRequest request) {
        String merchantName = request.getMerchantName();
        if (merchantName == null || merchantName.isBlank()) {
            Merchant merchant = merchantMapper.findById(request.getMerchantId()).orElse(null);
            merchantName = merchant == null ? null : merchant.getMerchantName();
        }
        return new MerchantWithdrawRequestDto(
                request.getRequestId(),
                request.getRequestNo(),
                request.getMerchantId(),
                merchantName,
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
                // V307 收款方快照（payeeAccountNoMask 本身已是掩码，直接透传）
                request.getPayoutAccountId(),
                request.getPayeeAccountType(),
                request.getPayeeAccountName(),
                request.getPayeeAccountNoMask(),
                request.getPayeeBankName(),
                request.getIdemKey(),
                request.getChannelOrderNo(),
                request.getChannelBatchNo()
        );
    }

    private MerchantWalletLedgerDto toLedgerDto(MerchantWalletLedger ledger) {
        return new MerchantWalletLedgerDto(
                ledger.getLedgerId(),
                ledger.getMerchantId(),
                ledger.getMerchantName(),
                ledger.getEntryType(),
                ledger.getAmountCents(),
                ledger.getBalanceAfter(),
                ledger.getFrozenAfter(),
                ledger.getRefType(),
                ledger.getRefId(),
                ledger.getRemark(),
                ledger.getCreatedAt()
        );
    }

    private static String normalizeRequestNo(String requestNo) {
        if (requestNo != null && !requestNo.isBlank()) {
            return requestNo.trim();
        }
        // 与订单/会话一致：纯数字业务单号（禁 MW- 字母前缀）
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

    static String merchantWalletLockKey(String merchantId) {
        return "merchant:wallet:" + merchantId;
    }

    /**
     * 单通道当日总额校验（跨商户共享池）：读额度与落单之间持有平台级「渠道+日期」短锁。
     *
     * <p>🔴 锁顺序：商户钱包锁（外，{@link #runWithMerchantWalletLock}）→ 渠道日锁（内）；
     * 本锁内不再取其它分布式锁，故不会反序死锁。解锁挂 {@code afterCompletion}（R21-3 同款，
     * 对齐 {@code InventoryService.runWithDeviceLock}）⇒ 锁的持有区间 ⊇ 申请落库事务区间，
     * 否则后一个商户会在「已解锁、未提交」窗口里读到旧额度；无事务（直调）时本方法返回前释放。</p>
     */
    private void assertChannelDailyTotalUnderLock(PayoutChannel channel, String payChannel, long amountCents,
                                                 Instant dayStart, PayoutChannelLimits limits) {
        String key = channelDayLockKey(payChannel, dayStart);
        // 租约 30s（申请落库事务远小于此，实例宕机可自愈）；最多等 2s，拿不到就 409 让商户稍后重试。
        if (!distributedLockService.tryLock(key, 30, 2)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "渠道额度校验繁忙，请稍后重试");
        }
        boolean deferred = false;
        try {
            // 接缝审查（第10轮）：无实际事务时 afterCompletion 永不触发，锁漏放到租约到期。
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                    && org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCompletion(int status) {
                                distributedLockService.unlockImmediately(key);
                            }
                        });
                deferred = true;
            }
            long channelUsed = payoutAccountService.sumPaidAmountByChannelSince(payChannel, dayStart);
            if (channelUsed + amountCents > limits.dailyTotalCents()) {
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        channel.channel() + " 今日额度已用尽（已用 " + yuan(channelUsed) + " 元 / 上限 "
                                + yuan(limits.dailyTotalCents()) + " 元），请明日再试或改用其它通道");
            }
        } finally {
            if (!deferred) {
                distributedLockService.unlock(key);
            }
        }
    }

    /** 渠道日锁 key：渠道 + 统计日（跨商户共享；日期与额度统计口径 dayStart 同源）。 */
    static String channelDayLockKey(String channel, Instant dayStart) {
        return "withdraw:channel-day:" + channel.trim().toUpperCase(Locale.ROOT) + ":"
                + DateTimeFormatter.BASIC_ISO_DATE.format(LocalDate.ofInstant(dayStart, ZONE));
    }

    private <T> T runWithMerchantWalletLock(String merchantId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(merchantWalletLockKey(merchantId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "钱包处理中，请稍后重试");
        }
        // 渠道 I/O 可越 60s 租约：心跳续租防第二持有者接管重入打款（claimForPayout 是第二道闸）。
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                distributedLockService.startHeartbeat(merchantWalletLockKey(merchantId), 60);
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (PayoutChannel.PayoutPendingException e) {
            // 报告 §04#21（P2）：渠道结果不确定（超时/未知）时 executePayout 保持 PAYING 并抛
            // PayoutPendingException。原先被下面的 catch-all 包成 500，运营台只看到「服务器错误」，
            // 无法区分「打款其实已发起、在途等回执」与「真正失败」——最常见后果是再点一次打款/再提一单，
            // 而资金侧其实已经出款（只靠渠道幂等键兜底，心理上也不该让运营去赌）。
            // 映射为 202 Accepted + 明确文案：单据留在 PAYING，由查单/回调收口；客户端据 202 提示「打款在途」。
            throw new ResponseStatusException(HttpStatus.ACCEPTED,
                    "打款已提交，渠道结果在途（单号 " + (e.channelOrderNo() == null ? "见单据" : e.channelOrderNo())
                            + "），请勿重复申请，稍后在单据详情查单", e);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.stopHeartbeat(heartbeat);
            distributedLockService.unlock(merchantWalletLockKey(merchantId));
        }
    }
}

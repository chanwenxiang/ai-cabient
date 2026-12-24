package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantWalletAccount;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.OpsUserRole;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.DeviceRentalDepositMapper;
import com.aicabinet.trade.mapper.MerchantDebtRecoveryMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V604 商户治理（2026-12-24 业务审查第二轮拍板）：
 *
 * <ol>
 *   <li><b>资质审核</b>：PENDING 待审 / APPROVED 通过 / REJECTED 驳回（+审核人/时间/驳回原因）。
 *       提现门禁改认审核通过（{@link WithdrawEligibilityService}）；存量商户迁移时置待审
 *       +30 天宽限，宽限内可提现并告警。</li>
 *   <li><b>退出四步清算</b>：冻结新开门（status=INACTIVE，消费者开门校验据此拒绝）
 *       → 30 天观察期 → 钱包/押金/欠款净额结算（负净额挂欠款追偿记录）→ 团队批量停用。
 *       每步 CAS 推进、重复调用幂等（已到该步或更后直接返回当前态）。</li>
 * </ol>
 *
 * <p>🔴 净额口径：钱包 {@code balance_cents}（含 frozen）+ HELD 押金剩余可退合计。
 * 结算时钱包 frozen 必须为 0（有在途提现冻结时拒绝结算，先处理提现单），
 * 否则冻结额会被净额与提现打款双算。本步只落<b>净额快照 + 欠款追偿记录</b>，
 * 不新造打款通道：正净额仍走既有提现链路付出，押金行不擅自置 SETTLED
 * （运营须在结算前/后按既有租赁结算处置押金，避免月退任务与净额重复付出，见汇报风险项）。
 *
 * <p>团队停用只调用既有运营停用入口 {@link OpsRbacService#disableOperator}，不改其内部；
 * 为防误伤，仅停用「角色全为商户团队角色 + 仅绑定本商户 + 非操作人本人 + 当前 ACTIVE」
 * 的成员，其余（兼运营角色/多商户绑定/本人）跳过并在结果与审计中列明，须人工处置。
 */
@Service
public class MerchantGovernanceService {

    private static final Logger log = LoggerFactory.getLogger(MerchantGovernanceService.class);

    public static final String QUAL_PENDING = "PENDING";
    public static final String QUAL_APPROVED = "APPROVED";
    public static final String QUAL_REJECTED = "REJECTED";

    public static final String EXIT_NONE = "NONE";
    public static final String EXIT_FROZEN = "EXIT_FROZEN";
    public static final String EXIT_OBSERVING = "EXIT_OBSERVING";
    public static final String EXIT_SETTLED = "EXIT_SETTLED";
    public static final String EXIT_COMPLETED = "EXIT_COMPLETED";

    static final Duration OBSERVATION_PERIOD = Duration.ofDays(30);

    private static final String PERM_EDIT = "ops:merchant:governance:edit";
    private static final String TARGET_MERCHANT = "MERCHANT";

    /** 商户团队角色 ID 集合（与 MerchantTeamAdminService 的 seed 对齐常量同源，不另抄数字）。 */
    private static final Set<Long> TEAM_ROLE_IDS = Set.of(
            MerchantTeamAdminService.MERCHANT_ROLE_ID,
            MerchantTeamAdminService.MERCHANT_STAFF_ROLE_ID,
            MerchantTeamAdminService.MERCHANT_FINANCE_ROLE_ID,
            MerchantTeamAdminService.MERCHANT_STORE_MANAGER_ROLE_ID,
            MerchantTeamAdminService.MERCHANT_REPLENISHER_ROLE_ID,
            MerchantTeamAdminService.MERCHANT_SERVICE_ROLE_ID);

    private final MerchantMapper merchantMapper;
    private final MerchantWalletService merchantWalletService;
    private final DeviceRentalDepositMapper depositMapper;
    private final MerchantDebtRecoveryMapper debtRecoveryMapper;
    private final OpsUserMerchantMapper userMerchantMapper;
    private final OpsUserRoleMapper userRoleMapper;
    private final UserInfoMapper userInfoMapper;
    private final OpsRbacService opsRbacService;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final AdminAuditService auditService;
    private final Supplier<Instant> clock;

    @Autowired
    public MerchantGovernanceService(MerchantMapper merchantMapper,
                                     MerchantWalletService merchantWalletService,
                                     DeviceRentalDepositMapper depositMapper,
                                     MerchantDebtRecoveryMapper debtRecoveryMapper,
                                     OpsUserMerchantMapper userMerchantMapper,
                                     OpsUserRoleMapper userRoleMapper,
                                     UserInfoMapper userInfoMapper,
                                     OpsRbacService opsRbacService,
                                     PermissionService permissionService,
                                     MerchantScopeService merchantScopeService,
                                     AdminAuditService auditService) {
        this(merchantMapper, merchantWalletService, depositMapper, debtRecoveryMapper,
                userMerchantMapper, userRoleMapper, userInfoMapper, opsRbacService,
                permissionService, merchantScopeService, auditService, Instant::now);
    }

    MerchantGovernanceService(MerchantMapper merchantMapper,
                              MerchantWalletService merchantWalletService,
                              DeviceRentalDepositMapper depositMapper,
                              MerchantDebtRecoveryMapper debtRecoveryMapper,
                              OpsUserMerchantMapper userMerchantMapper,
                              OpsUserRoleMapper userRoleMapper,
                              UserInfoMapper userInfoMapper,
                              OpsRbacService opsRbacService,
                              PermissionService permissionService,
                              MerchantScopeService merchantScopeService,
                              AdminAuditService auditService,
                              Supplier<Instant> clock) {
        this.merchantMapper = merchantMapper;
        this.merchantWalletService = merchantWalletService;
        this.depositMapper = depositMapper;
        this.debtRecoveryMapper = debtRecoveryMapper;
        this.userMerchantMapper = userMerchantMapper;
        this.userRoleMapper = userRoleMapper;
        this.userInfoMapper = userInfoMapper;
        this.opsRbacService = opsRbacService;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /** 治理视图：资质 + 退出清算全量状态（金额分）。team* 仅团队停用步回填，其余为 null/空。 */
    public record GovernanceView(
            String merchantId,
            String merchantStatus,
            String qualificationStatus,
            Long qualificationReviewerId,
            Instant qualificationReviewedAt,
            String qualificationRejectReason,
            Instant qualificationGraceUntil,
            String exitStatus,
            Instant exitFrozenAt,
            Instant exitObservationEndsAt,
            Instant exitSettledAt,
            Instant exitCompletedAt,
            Long exitWalletBalanceCents,
            Long exitWalletFrozenCents,
            Long exitDepositBalanceCents,
            Long exitNetCents,
            Long exitDebtCents,
            Integer teamDisabledCount,
            List<Long> teamSkippedUserIds) {}

    @Transactional(readOnly = true)
    public GovernanceView get(Long operatorId, String merchantId) {
        permissionService.requireAnyPermission(operatorId,
                "ops:merchant:list", "ops:merchant:onboard:list", PERM_EDIT);
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        return toView(requireMerchant(merchantId), null, List.of());
    }

    // ── 资质审核 ─────────────────────────────────────────────

    /**
     * 资质审核：approve=true 通过（须已填法人+营业执照），false 驳回（须填原因）。
     * 允许 PENDING→APPROVED/REJECTED、REJECTED→APPROVED（补件后复审）、APPROVED→REJECTED（撤销）。
     * 已是目标状态时幂等返回，不改审核人/时间。
     */
    @Transactional
    public GovernanceView reviewQualification(Long operatorId, String merchantId,
                                              boolean approve, String rejectReason) {
        requireEdit(operatorId, merchantId);
        Merchant merchant = requireMerchant(merchantId);
        String target = approve ? QUAL_APPROVED : QUAL_REJECTED;
        String current = normalizeQual(merchant.getQualificationStatus());
        if (target.equals(current)) {
            return toView(merchant, null, List.of());
        }
        String reason = null;
        if (approve) {
            if (isBlank(merchant.getLegalPerson()) || isBlank(merchant.getBusinessLicenseUrl())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "商户法人姓名/营业执照未补齐，不能审核通过");
            }
        } else {
            if (isBlank(rejectReason)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "驳回必须填写驳回原因");
            }
            reason = rejectReason.trim();
            if (reason.length() > 512) {
                reason = reason.substring(0, 512);
            }
        }
        Instant now = clock.get();
        int updated = merchantMapper.casQualificationStatus(
                merchantId, current, target, operatorId, reason, now);
        if (updated == 0) {
            Merchant reread = requireMerchant(merchantId);
            if (target.equals(normalizeQual(reread.getQualificationStatus()))) {
                return toView(reread, null, List.of());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "资质状态已被并发变更，请刷新后重试");
        }
        auditService.appendLog(operatorId, "MERCHANT_QUALIFICATION_REVIEW", TARGET_MERCHANT,
                merchantId, current + "->" + target + (reason == null ? "" : ",reason=" + reason));
        return toView(requireMerchant(merchantId), null, List.of());
    }

    // ── 退出四步清算 ─────────────────────────────────────────

    /** 步1 冻结：status=INACTIVE 冻结消费者新开门，观察期截止 = 现在+30 天。重复调用幂等。 */
    @Transactional
    public GovernanceView freezeForExit(Long operatorId, String merchantId) {
        requireEdit(operatorId, merchantId);
        Merchant merchant = requireMerchant(merchantId);
        if (!EXIT_NONE.equals(normalizeExit(merchant.getExitStatus()))) {
            return toView(merchant, null, List.of());
        }
        Instant now = clock.get();
        Instant observationEndsAt = now.plus(OBSERVATION_PERIOD);
        int updated = merchantMapper.casExitFreeze(merchantId, operatorId, now, observationEndsAt);
        if (updated == 0) {
            Merchant reread = requireMerchant(merchantId);
            if (!EXIT_NONE.equals(normalizeExit(reread.getExitStatus()))) {
                return toView(reread, null, List.of());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "退出状态已被并发变更，请刷新后重试");
        }
        auditService.appendLog(operatorId, "MERCHANT_EXIT_FREEZE", TARGET_MERCHANT, merchantId,
                "observationEndsAt=" + observationEndsAt);
        log.warn("merchant exit frozen merchant={} observationEndsAt={}", merchantId, observationEndsAt);
        return toView(requireMerchant(merchantId), null, List.of());
    }

    /** 步2 进入观察期：EXIT_FROZEN → EXIT_OBSERVING（截止点不顺延）。 */
    @Transactional
    public GovernanceView beginObservation(Long operatorId, String merchantId) {
        requireEdit(operatorId, merchantId);
        Merchant merchant = requireMerchant(merchantId);
        String current = normalizeExit(merchant.getExitStatus());
        if (EXIT_OBSERVING.equals(current) || EXIT_SETTLED.equals(current)
                || EXIT_COMPLETED.equals(current)) {
            return toView(merchant, null, List.of());
        }
        if (EXIT_NONE.equals(current)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "商户尚未冻结，请先执行退出冻结");
        }
        int updated = merchantMapper.casExitObserve(merchantId, operatorId, clock.get());
        if (updated == 0) {
            Merchant reread = requireMerchant(merchantId);
            String rereadStatus = normalizeExit(reread.getExitStatus());
            if (!EXIT_FROZEN.equals(rereadStatus) && !EXIT_NONE.equals(rereadStatus)) {
                return toView(reread, null, List.of());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "退出状态已被并发变更，请刷新后重试");
        }
        auditService.appendLog(operatorId, "MERCHANT_EXIT_OBSERVE", TARGET_MERCHANT, merchantId,
                "observationEndsAt=" + merchant.getExitObservationEndsAt());
        return toView(requireMerchant(merchantId), null, List.of());
    }

    /**
     * 步3 净额结算：观察期满后计算 钱包 balance + HELD 押金合计，落快照；
     * 负净额挂欠款追偿记录（唯一键保幂等）。钱包 frozen 非 0 时拒绝（在途提现未结清）。
     */
    @Transactional
    public GovernanceView settleExit(Long operatorId, String merchantId) {
        requireEdit(operatorId, merchantId);
        Merchant merchant = requireMerchant(merchantId);
        String current = normalizeExit(merchant.getExitStatus());
        if (EXIT_SETTLED.equals(current) || EXIT_COMPLETED.equals(current)) {
            return toView(merchant, null, List.of());
        }
        if (!EXIT_OBSERVING.equals(current)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "商户不在观察期（当前 " + current + "），不能结算");
        }
        Instant now = clock.get();
        Instant endsAt = merchant.getExitObservationEndsAt();
        if (endsAt != null && now.isBefore(endsAt)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "观察期未满（截止 " + endsAt + "），不能提前结算");
        }
        MerchantWalletAccount wallet = merchantWalletService.findAccount(merchantId);
        long walletBalanceCents = wallet == null || wallet.getBalanceCents() == null
                ? 0L : wallet.getBalanceCents();
        long walletFrozenCents = wallet == null || wallet.getFrozenCents() == null
                ? 0L : wallet.getFrozenCents();
        if (walletFrozenCents != 0L) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "商户钱包仍有冻结额 " + walletFrozenCents + " 分（在途提现未结清），不能结算");
        }
        long depositBalanceCents = depositMapper.sumHeldBalanceByMerchant(merchantId);
        long netCents = computeNetCents(walletBalanceCents, depositBalanceCents);
        long debtCents = computeDebtCents(netCents);
        int updated = merchantMapper.casExitSettle(merchantId, operatorId, now,
                walletBalanceCents, walletFrozenCents, depositBalanceCents, netCents, debtCents);
        if (updated == 0) {
            Merchant reread = requireMerchant(merchantId);
            String rereadStatus = normalizeExit(reread.getExitStatus());
            if (EXIT_SETTLED.equals(rereadStatus) || EXIT_COMPLETED.equals(rereadStatus)) {
                return toView(reread, null, List.of());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "退出状态已被并发变更，请刷新后重试");
        }
        if (debtCents > 0) {
            // CAS 已赢下结算步，同事务内挂追偿记录；唯一键 + ON CONFLICT 兜底重复执行。
            debtRecoveryMapper.insertExitDebtIfAbsent(merchantId, debtCents, netCents,
                    walletBalanceCents, depositBalanceCents, operatorId);
            log.warn("merchant exit debt recorded merchant={} netCents={} debtCents={}",
                    merchantId, netCents, debtCents);
        }
        auditService.appendLog(operatorId, "MERCHANT_EXIT_SETTLE", TARGET_MERCHANT, merchantId,
                "walletCents=" + walletBalanceCents + ",depositCents=" + depositBalanceCents
                        + ",netCents=" + netCents + ",debtCents=" + debtCents);
        return toView(requireMerchant(merchantId), null, List.of());
    }

    /**
     * 步4 团队批量停用：只调用既有 {@link OpsRbacService#disableOperator}。
     * 兼运营角色/多商户绑定/操作人本人跳过并列明；全部处理完 CAS 到 EXIT_COMPLETED。
     * 同事务内任一停用失败整体回滚，可安全重试（已停用成员下次自动跳过）。
     */
    @Transactional
    public GovernanceView disableTeamForExit(Long operatorId, String merchantId) {
        requireEdit(operatorId, merchantId);
        Merchant merchant = requireMerchant(merchantId);
        String current = normalizeExit(merchant.getExitStatus());
        if (EXIT_COMPLETED.equals(current)) {
            return toView(merchant, 0, List.of());
        }
        if (!EXIT_SETTLED.equals(current)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "商户尚未完成净额结算（当前 " + current + "），不能停用团队");
        }
        List<Long> memberIds = userMerchantMapper.findByMerchantId(merchantId).stream()
                .map(OpsUserMerchant::getUserId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        int disabled = 0;
        List<Long> skipped = new ArrayList<>();
        for (Long memberId : memberIds) {
            if (!isDisableEligible(operatorId, merchantId, memberId)) {
                skipped.add(memberId);
                continue;
            }
            opsRbacService.disableOperator(operatorId, memberId);
            disabled++;
        }
        int updated = merchantMapper.casExitComplete(merchantId, operatorId, clock.get());
        if (updated == 0) {
            Merchant reread = requireMerchant(merchantId);
            if (EXIT_COMPLETED.equals(normalizeExit(reread.getExitStatus()))) {
                return toView(reread, disabled, skipped);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "退出状态已被并发变更，请刷新后重试");
        }
        auditService.appendLog(operatorId, "MERCHANT_EXIT_TEAM_DISABLE", TARGET_MERCHANT, merchantId,
                "disabled=" + disabled + ",skippedUserIds=" + skipped);
        if (!skipped.isEmpty()) {
            log.warn("merchant exit team disable skipped merchant={} skippedUserIds={} "
                    + "(兼运营角色/多商户绑定/本人，须人工处置)", merchantId, skipped);
        }
        return toView(requireMerchant(merchantId), disabled, skipped);
    }

    /** 仅停用纯商户团队成员：角色全为团队角色、仅绑定本商户、非本人、当前 ACTIVE。 */
    private boolean isDisableEligible(Long operatorId, String merchantId, Long memberId) {
        if (memberId.equals(operatorId)) {
            return false;
        }
        // 既有停用入口只认运营号段账号；号段外绑定账号跳过列明，避免单人卡死整步事务。
        if (memberId < CabinetConstants.OPERATOR_USER_ID_START) {
            return false;
        }
        UserInfo user = userInfoMapper.findById(memberId).orElse(null);
        if (user == null || !"ACTIVE".equalsIgnoreCase(
                user.getStatus() == null ? "" : user.getStatus().trim())) {
            return false;
        }
        Set<Long> roleIds = userRoleMapper.findByIdUserId(memberId).stream()
                .map(OpsUserRole::getRoleId)
                .collect(Collectors.toSet());
        if (roleIds.isEmpty() || !TEAM_ROLE_IDS.containsAll(roleIds)) {
            return false;
        }
        Set<String> boundMerchants = userMerchantMapper.findByIdUserId(memberId).stream()
                .map(OpsUserMerchant::getMerchantId)
                .collect(Collectors.toSet());
        return boundMerchants.equals(Set.of(merchantId));
    }

    static long computeNetCents(long walletBalanceCents, long depositBalanceCents) {
        return Math.addExact(walletBalanceCents, depositBalanceCents);
    }

    static long computeDebtCents(long netCents) {
        return netCents < 0 ? Math.negateExact(netCents) : 0L;
    }

    private void requireEdit(Long operatorId, String merchantId) {
        permissionService.requirePermission(operatorId, PERM_EDIT);
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
    }

    private Merchant requireMerchant(String merchantId) {
        if (merchantId == null || merchantId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户 ID 无效");
        }
        return merchantMapper.findById(merchantId.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "商户不存在"));
    }

    private static String normalizeQual(String status) {
        return status == null || status.isBlank() ? QUAL_PENDING : status.trim().toUpperCase();
    }

    private static String normalizeExit(String status) {
        return status == null || status.isBlank() ? EXIT_NONE : status.trim().toUpperCase();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static GovernanceView toView(Merchant m, Integer teamDisabledCount,
                                         List<Long> teamSkippedUserIds) {
        return new GovernanceView(
                m.getMerchantId(), m.getStatus(),
                normalizeQual(m.getQualificationStatus()), m.getQualificationReviewerId(),
                m.getQualificationReviewedAt(), m.getQualificationRejectReason(),
                m.getQualificationGraceUntil(),
                normalizeExit(m.getExitStatus()), m.getExitFrozenAt(),
                m.getExitObservationEndsAt(), m.getExitSettledAt(), m.getExitCompletedAt(),
                m.getExitWalletBalanceCents(), m.getExitWalletFrozenCents(),
                m.getExitDepositBalanceCents(), m.getExitNetCents(), m.getExitDebtCents(),
                teamDisabledCount, teamSkippedUserIds == null ? List.of() : teamSkippedUserIds);
    }
}

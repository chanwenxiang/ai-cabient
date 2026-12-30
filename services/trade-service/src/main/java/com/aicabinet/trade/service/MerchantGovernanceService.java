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

    /** 资质审核结果通知（可选 setter 注入，不改构造器签名打挂测试桩）。 */
    private NotificationService notificationService;

    @Autowired(required = false)
    public void setNotificationService(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    /** 资质提交时站内执照图的归属校验（可选 setter 注入，同通知口径不改构造器）。 */
    private FileAttachmentService fileAttachmentService;

    @Autowired(required = false)
    public void setFileAttachmentService(FileAttachmentService fileAttachmentService) {
        this.fileAttachmentService = fileAttachmentService;
    }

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
            List<Long> teamSkippedUserIds,
            String legalPerson,
            String businessLicenseUrl) {}

    @Transactional(readOnly = true)
    public GovernanceView get(Long operatorId, String merchantId) {
        permissionService.requireAnyPermission(operatorId,
                "ops:merchant:list", "ops:merchant:onboard:list", PERM_EDIT);
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        return toView(requireMerchant(merchantId), null, List.of());
    }

    /**
     * 商户自助只读状态（商户小程序「我的」）：资质/退出/商户状态回流到商户本人。
     * 此前资质驳回、退出冻结只在运营后台可见，商户提现被资质门禁拦下或柜机被冻结
     * 时在小程序里看不到原因与宽限期。不下发审核人、退出金额快照等运营侧字段。
     */
    public record MerchantAccountStatusView(
            String merchantId,
            String merchantName,
            String merchantStatus,
            String qualificationStatus,
            String qualificationRejectReason,
            Instant qualificationGraceUntil,
            String exitStatus,
            Instant exitObservationEndsAt,
            String legalPerson,
            String businessLicenseUrl) {}

    @Transactional(readOnly = true)
    public List<MerchantAccountStatusView> myAccountStatus(Long userId) {
        Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (allowed == null || allowed.isEmpty()) {
            return List.of();
        }
        return merchantMapper.selectBatchIds(allowed).stream()
                .map(m -> new MerchantAccountStatusView(
                        m.getMerchantId(),
                        com.aicabinet.trade.support.MerchantNameSupport.resolve(
                                m.getMerchantId(), m.getMerchantName()),
                        m.getStatus(),
                        normalizeQual(m.getQualificationStatus()),
                        QUAL_REJECTED.equals(normalizeQual(m.getQualificationStatus()))
                                ? m.getQualificationRejectReason() : null,
                        m.getQualificationGraceUntil(),
                        normalizeExit(m.getExitStatus()),
                        m.getExitObservationEndsAt(),
                        m.getLegalPerson(),
                        m.getBusinessLicenseUrl()))
                .sorted(java.util.Comparator.comparing(MerchantAccountStatusView::merchantName))
                .toList();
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
        notifyQualificationResult(merchantId, target, reason, now);
        return toView(requireMerchant(merchantId), null, List.of());
    }

    /**
     * 资质审核结果通知商户（此前只写审计，商户无从知晓驳回原因）。
     * 口径拍板（2026-12-30，测试环境可决定）：资质是商户实体事项（影响提现门禁、
     * 驳回需补件），提交人可能不在岗 ⇒ 全团队可见 + 按人已读（V657）；
     * 个人事项（反馈回复）仍只发本人。事务提交后发送，幂等键由不可变字段
     * （商户+目标状态+本次审核时刻，CAS 已落库）哈希派生，重复审核不吞新通知。
     */
    private void notifyQualificationResult(String merchantId, String target, String reason,
                                           Instant reviewedAt) {
        if (notificationService == null) {
            return;
        }
        boolean approved = QUAL_APPROVED.equals(target);
        String title = approved ? "资质审核已通过" : "资质审核未通过";
        String body = approved
                ? "贵商户资质审核已通过，提现等资质门禁已解除。"
                : "贵商户资质审核未通过，原因：" + reason + "。请补齐资料后联系运营复审，"
                        + "审核通过前提现可能受限。";
        String clientMsgId = "mq:" + java.util.UUID.nameUUIDFromBytes(
                (merchantId + "|" + target + "|" + reviewedAt.toEpochMilli())
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Runnable send = () -> {
            try {
                notificationService.notifyMerchantDirectInApp(merchantId, "merchant_qualification",
                        title, body, "MERCHANT_QUALIFICATION", merchantId, clientMsgId);
            } catch (Exception e) {
                log.warn("merchant qualification notify failed merchant={} target={}",
                        merchantId, target, e);
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    send.run();
                                }
                            });
        } else {
            send.run();
        }
    }

    /**
     * 商户自助提交/重提资质：仅绑定商户、仅 PENDING/REJECTED、未进入退出流程。
     * 法人+营业执照地址必填（与审核通过门禁同口径）；提交后落 PENDING 待运营审核，
     * 已 APPROVED 不可自改（防绕过审核换证），变更须联系运营撤销后重提。
     */
    @Transactional
    public MerchantAccountStatusView submitQualification(Long userId, String merchantId,
                                                         String legalPerson,
                                                         String businessLicenseUrl) {
        String mid = merchantId == null ? "" : merchantId.trim();
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (mid.isEmpty() || allowed == null || !allowed.contains(mid)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该商户");
        }
        String legal = legalPerson == null ? "" : legalPerson.trim();
        String license = businessLicenseUrl == null ? "" : businessLicenseUrl.trim();
        if (legal.isEmpty() || legal.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "法人姓名必填且最多 64 字");
        }
        if (!isValidLicenseUrl(license)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "营业执照地址必填且须为 http(s) 或站内路径");
        }
        Merchant before = requireMerchant(mid);
        license = canonicalLicense(userId, mid, license, before.getBusinessLicenseUrl());
        if (QUAL_APPROVED.equals(normalizeQual(before.getQualificationStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "资质已审核通过，不可自助变更；如需换证请联系运营");
        }
        if (!EXIT_NONE.equals(normalizeExit(before.getExitStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "商户退出清算中，不可提交资质");
        }
        int updated = merchantMapper.casQualificationSubmit(mid, legal, license, clock.get());
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "资质状态已变化，请刷新后重试");
        }
        auditService.appendLog(userId, "MERCHANT_QUALIFICATION_SUBMIT", TARGET_MERCHANT, mid,
                normalizeQual(before.getQualificationStatus()) + "->PENDING");
        return myAccountStatus(userId).stream()
                .filter(v -> mid.equals(v.merchantId()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "商户不存在"));
    }

    /**
     * 商户自助上传营业执照照片（资质提交前置）：仅绑定商户，复用附件通道
     * （魔数嗅探/去 EXIF/MinIO 存储/私有媒体读取）。返回的 url 回填资质提交。
     * 已 APPROVED/退出中与提交同口径拒绝，避免传了也提交不了的孤儿图堆积。
     */
    @Transactional
    public com.aicabinet.common.dto.FileAttachmentDto uploadQualificationLicense(
            Long userId, String merchantId,
            org.springframework.web.multipart.MultipartFile file) {
        String mid = merchantId == null ? "" : merchantId.trim();
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (mid.isEmpty() || allowed == null || !allowed.contains(mid)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该商户");
        }
        Merchant merchant = requireMerchant(mid);
        if (QUAL_APPROVED.equals(normalizeQual(merchant.getQualificationStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "资质已审核通过，不可自助变更；如需换证请联系运营");
        }
        if (!EXIT_NONE.equals(normalizeExit(merchant.getExitStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "商户退出清算中，不可提交资质");
        }
        if (fileAttachmentService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "营业执照照片上传暂不可用，请稍后重试");
        }
        com.aicabinet.common.dto.FileAttachmentDto uploaded =
                fileAttachmentService.uploadBusinessLicenseForMerchant(userId, mid, file);
        auditService.appendLog(userId, "MERCHANT_QUALIFICATION_LICENSE_UPLOAD",
                TARGET_MERCHANT, mid, "fileId=" + uploaded.fileId());
        return uploaded;
    }

    /**
     * 站内营业执照附件 URL（相对或完整域名）fileId 提取式。尾斜杠/query/fragment
     * 一并纳入匹配（高危7：此前加 ?x=1 或尾斜杠即不匹配、归属校验被整体跳过）；
     * 命中后归一化为相对路径落库，外域名前缀不进档案。
     */
    private static final java.util.regex.Pattern LICENSE_FILE_ID_PATTERN =
            java.util.regex.Pattern.compile(
                    "^(?:https?://[^/]+)?/api/v2/media/business-licenses/(\\d+)/?(?:[?#].*)?$");

    /**
     * 执照地址形态校验：http(s) 外链或站内路径；拒协议相对 //host、反斜杠与
     * 空白/控制字符（此前 startsWith("/") 放行 //evil.example，审核页 img 直出）。
     */
    static boolean isValidLicenseUrl(String license) {
        if (license == null || license.isEmpty() || license.length() > 1024) {
            return false;
        }
        for (int i = 0; i < license.length(); i++) {
            char c = license.charAt(i);
            if (c <= ' ' || c == '\\' || c == '"' || c == '\'' || c == '<' || c == '>') {
                return false;
            }
        }
        if (license.startsWith("https://") || license.startsWith("http://")) {
            return license.length() > (license.startsWith("https://") ? 8 : 7);
        }
        return license.startsWith("/") && !license.startsWith("//");
    }

    /**
     * 商户自助执照地址收口（高危7）：只接受站内营业执照附件（归属须为本商户，
     * 防挂他人 fileId 骗审 + 私有媒体反查误放行），命中后归一化相对路径落库；
     * 与档案现值完全相同则原样放行（运营代传存量图/存量外链重提不卡死）。
     * 新外链、其它站内路径、query/尾斜杠变体一律不放行或归一化后校验——
     * 此前不匹配正则即跳过归属校验，外链与变体形态可任意挂图。
     * 附件服务未注入时 fail-closed。
     */
    private String canonicalLicense(Long userId, String merchantId, String license,
                                    String currentLicenseUrl) {
        if (license.equals(currentLicenseUrl)) {
            return license;
        }
        java.util.regex.Matcher matcher = LICENSE_FILE_ID_PATTERN.matcher(license);
        if (!matcher.matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "营业执照须通过站内上传提交，请重新上传照片后再提交");
        }
        if (fileAttachmentService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "营业执照照片校验暂不可用，请稍后重试");
        }
        fileAttachmentService.requireLicenseOwnedByMerchant(
                userId, merchantId, Long.valueOf(matcher.group(1)));
        return "/api/v2/media/business-licenses/" + matcher.group(1);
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
                teamDisabledCount, teamSkippedUserIds == null ? List.of() : teamSkippedUserIds,
                m.getLegalPerson(), m.getBusinessLicenseUrl());
    }
}

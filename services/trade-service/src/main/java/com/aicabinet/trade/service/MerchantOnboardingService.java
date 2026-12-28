package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.MerchantPaymentOnboardingDto;
import com.aicabinet.common.dto.UpsertMerchantOnboardingRequest;
import com.aicabinet.trade.config.AlipayProperties;
import com.aicabinet.trade.config.PayScoreProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.MerchantPaymentOnboarding;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.MerchantPaymentOnboardingMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class MerchantOnboardingService {
    private static final String MERCHANT_ONBOARD_REVIEW = "MERCHANT_ONBOARD_REVIEW";
    private static final String SUBMITTED = "SUBMITTED";
    private static final String MERCHANT = "MERCHANT";
    private static final String PAYSCORE = "PAYSCORE";
    private static final String STATUS_REJECTED = "REJECTED";


    private static final String BIZ_MERCHANT_ONBOARD = "MERCHANT_ONBOARD";
    private static final Set<String> CHANNELS = Set.of(CabinetConstants.PAY_CHANNEL_WECHAT, CabinetConstants.PAY_CHANNEL_ALIPAY, PAYSCORE);
    private static final Set<String> STATUSES = Set.of(CabinetConstants.PROMOTION_STATUS_DRAFT, SUBMITTED, CabinetConstants.PROMOTION_STATUS_ACTIVE, STATUS_REJECTED);

    private final MerchantPaymentOnboardingMapper onboardingMapper;
    private final MerchantMapper merchantMapper;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final AdminAuditService auditService;
    private final SecurityProperties securityProperties;
    private final WeChatPayProperties weChatPayProperties;
    private final AlipayProperties alipayProperties;
    private final PayScoreProperties payScoreProperties;
    private final DistributedLockService distributedLockService;
    private final ApprovalWorkflowService approvalWorkflowService;

    public MerchantOnboardingService(MerchantPaymentOnboardingMapper onboardingMapper,
                                     MerchantMapper merchantMapper,
                                     PermissionService permissionService,
                                     MerchantScopeService merchantScopeService,
                                     AdminAuditService auditService,
                                     SecurityProperties securityProperties,
                                     WeChatPayProperties weChatPayProperties,
                                     AlipayProperties alipayProperties,
                                     PayScoreProperties payScoreProperties,
                                     DistributedLockService distributedLockService,
                                     ApprovalWorkflowService approvalWorkflowService) {
        this.onboardingMapper = onboardingMapper;
        this.merchantMapper = merchantMapper;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.securityProperties = securityProperties;
        this.weChatPayProperties = weChatPayProperties;
        this.alipayProperties = alipayProperties;
        this.payScoreProperties = payScoreProperties;
        this.distributedLockService = distributedLockService;
        this.approvalWorkflowService = approvalWorkflowService;
    }

    @Transactional(readOnly = true)
    public List<MerchantPaymentOnboardingDto> list(Long operatorId, String merchantId, String channel, String status) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:onboard:list", "ops:merchant:list");
        Map<String, String> names = merchantMapper.findAll().stream()
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        return onboardingMapper.search(merchantId, channel, status).stream()
                .filter(o -> {
                    try {
                        merchantScopeService.requireMerchantAccess(operatorId, o.getMerchantId());
                        return true;
                    } catch (ResponseStatusException e) {
                        return false;
                    }
                })
                .map(o -> toDto(o, names.get(o.getMerchantId())))
                .toList();
    }

    @Transactional
    public MerchantPaymentOnboardingDto upsert(Long operatorId, Long onboardingId, UpsertMerchantOnboardingRequest req) {
        String mid = req.merchantId().trim();
        String channel = req.channel().trim().toUpperCase();
        return runWithOnboardingLock(mid, channel, () -> doUpsert(operatorId, onboardingId, req, mid, channel));
    }

    @Transactional
    public MerchantPaymentOnboardingDto review(Long operatorId, long onboardingId, boolean approve, String remark) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:onboard:list", "ops:merchant:onboard:edit");
        // 先无锁读商户/渠道定分布式锁键，进锁后再 FOR UPDATE 复读：与 upsert 同序
        // （分布式锁 → 行锁），避免 review 先持行锁等分布式锁、upsert 持分布式锁等行锁的互等。
        MerchantPaymentOnboarding snapshot = onboardingMapper.findById(onboardingId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "进件记录不存在"));
        merchantScopeService.requireMerchantAccess(operatorId, snapshot.getMerchantId());
        return runWithOnboardingLock(snapshot.getMerchantId(), snapshot.getChannel(), () -> {
            MerchantPaymentOnboarding row = onboardingMapper.findByIdForUpdate(onboardingId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "进件记录不存在"));
            merchantScopeService.requireMerchantAccess(operatorId, row.getMerchantId());
            return doReview(operatorId, row, approve, remark);
        });
    }

    private MerchantPaymentOnboardingDto doReview(Long operatorId, MerchantPaymentOnboarding row,
                                                  boolean approve, String remark) {
        if (!SUBMITTED.equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已提交进件可审批");
        }
        String bizId = String.valueOf(row.getOnboardingId());
        if (approvalWorkflowService.instanceStatus(BIZ_MERCHANT_ONBOARD, bizId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "审批流尚未发起，请重新提交进件");
        }
        if (!approve) {
            approvalWorkflowService.completeRejected(operatorId, BIZ_MERCHANT_ONBOARD, bizId, trim(remark));
            row.setStatus(STATUS_REJECTED);
            row.setUpdatedAt(Instant.now());
            onboardingMapper.updateById(row);
            auditService.appendLog(operatorId, MERCHANT_ONBOARD_REVIEW, MERCHANT,
                    row.getMerchantId(), row.getChannel() + ":REJECTED");
            return toDto(row, merchantName(row.getMerchantId()));
        }
        approvalWorkflowService.completeApproved(operatorId, BIZ_MERCHANT_ONBOARD, bizId, trim(remark));
        if (approvalWorkflowService.isInstanceApproved(BIZ_MERCHANT_ONBOARD, bizId)) {
            row.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE);
            row.setLastSyncedAt(Instant.now());
            row.setUpdatedAt(Instant.now());
            onboardingMapper.updateById(row);
            auditService.appendLog(operatorId, MERCHANT_ONBOARD_REVIEW, MERCHANT,
                    row.getMerchantId(), row.getChannel() + ":ACTIVE");
        } else {
            auditService.appendLog(operatorId, MERCHANT_ONBOARD_REVIEW, MERCHANT,
                    row.getMerchantId(), row.getChannel() + ":NODE_APPROVED");
        }
        return toDto(row, merchantName(row.getMerchantId()));
    }

    private MerchantPaymentOnboardingDto doUpsert(Long operatorId, Long onboardingId,
                                                  UpsertMerchantOnboardingRequest req,
                                                  String mid, String channel) {
        permissionService.requirePermission(operatorId, "ops:merchant:onboard:edit");
        merchantScopeService.requireMerchantAccess(operatorId, mid);
        merchantMapper.findById(mid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "商户不存在"));
        if (!CHANNELS.contains(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel 仅支持 WECHAT/ALIPAY/PAYSCORE");
        }
        String status = normalizeOnboardingStatus(req.status());
        MerchantPaymentOnboarding row = loadOrCreateOnboarding(onboardingId, mid, channel);
        String previousStatus = row.getOnboardingId() == null ? null : row.getStatus();
        boolean externalChanged = row.getOnboardingId() != null
                && (!java.util.Objects.equals(blankToNull(row.getExternalMchId()), blankToNull(req.externalMchId()))
                || !java.util.Objects.equals(blankToNull(row.getExternalRef()), blankToNull(req.externalRef())));
        assertUpsertStatusTransition(previousStatus, status, row.getOnboardingId(), externalChanged);
        applyOnboardingFields(row, mid, channel, status, req);
        if (row.getOnboardingId() == null) {
            onboardingMapper.insert(row);
        } else {
            // updateById 忽略 null 字段：清外部商户号/外部单号/备注会假成功、旧号仍在库里。
            // 显式 set 全部可编辑字段（含 null）保证换号/清号真实落库。
            onboardingMapper.update(null,
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantPaymentOnboarding>lambdaUpdate()
                            .eq(MerchantPaymentOnboarding::getOnboardingId, row.getOnboardingId())
                            .set(MerchantPaymentOnboarding::getStatus, row.getStatus())
                            .set(MerchantPaymentOnboarding::getExternalMchId, row.getExternalMchId())
                            .set(MerchantPaymentOnboarding::getExternalRef, row.getExternalRef())
                            .set(MerchantPaymentOnboarding::getNote, row.getNote())
                            .set(MerchantPaymentOnboarding::getLastSyncedAt, row.getLastSyncedAt())
                            .set(MerchantPaymentOnboarding::getUpdatedAt, row.getUpdatedAt()));
        }
        maybeStartOnboardingApproval(operatorId, mid, channel, status, previousStatus, row);
        auditService.appendLog(operatorId, "MERCHANT_ONBOARD_UPSERT", MERCHANT, mid,
                channel + ":" + status + (externalChanged ? ":EXTERNAL_CHANGED" : ""));
        return toDto(row, merchantName(mid));
    }

    private static String normalizeOnboardingStatus(String rawStatus) {
        String status = rawStatus == null || rawStatus.isBlank()
                ? CabinetConstants.PROMOTION_STATUS_DRAFT
                : rawStatus.trim().toUpperCase();
        if (!STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 status");
        }
        return status;
    }

    private MerchantPaymentOnboarding loadOrCreateOnboarding(Long onboardingId, String mid, String channel) {
        if (onboardingId != null) {
            MerchantPaymentOnboarding row = onboardingMapper.findByIdForUpdate(onboardingId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "进件记录不存在"));
            // 进件记录的商户/渠道是身份字段，不可借更新接口改挂到别的商户/渠道（串号）；
            // 前端编辑时本就禁用这两项，后端必须同口径 fail-closed。
            if (!mid.equals(row.getMerchantId()) || !channel.equals(row.getChannel())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "进件记录的商户/渠道不可变更");
            }
            return row;
        }
        MerchantPaymentOnboarding row = onboardingMapper.findByMerchantAndChannelForUpdate(mid, channel)
                .orElseGet(MerchantPaymentOnboarding::new);
        if (row.getOnboardingId() == null) {
            row.setCreatedAt(Instant.now());
        }
        return row;
    }

    private void assertUpsertStatusTransition(String previousStatus, String status, Long onboardingId,
                                              boolean externalChanged) {
        boolean approvalEnabled = approvalWorkflowService.isDefinitionEnabled(BIZ_MERCHANT_ONBOARD);
        // 审批中冻结整行（含外部商户号/外部单号/备注）：审批人看到的快照不得被提交后改号掉包。
        if (SUBMITTED.equals(previousStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "审批中的进件请通过审批操作处理");
        }
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(previousStatus)) {
            // 已生效进件不许借更新接口降级/停用：降到草稿再改号重提会撞上旧 APPROVED 实例，
            // 形成无新审批的假生效。停用流程未定版前 fail-closed（待产品拍板）。
            if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(status)
                    && !SUBMITTED.equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "已生效进件不可直接改为草稿/驳回；换号请提交审批");
            }
            // 换号（外部商户号或外部单号变更）必须重新走审批：保持 ACTIVE 直接改号等于
            // 拿旧号的批准给新号生效。审批流停用时维持既有「可直接生效」口径。
            if (externalChanged && approvalEnabled
                    && CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "已生效进件换号须重新提交审批（状态选「提交审批」）");
            }
            if (!externalChanged && SUBMITTED.equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "已生效进件无变更无需重复提交审批");
            }
        }
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(status) && approvalEnabled
                && !CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(previousStatus)) {
            String bizId = onboardingId == null ? null : String.valueOf(onboardingId);
            if (bizId == null || !approvalWorkflowService.isInstanceApproved(BIZ_MERCHANT_ONBOARD, bizId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "进件须审批通过后方可生效");
            }
            // 实例虽已批准，但批准后又在草稿/驳回态改过号：旧批准不覆盖新号，须重新提交。
            if (externalChanged) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "外部商户号已变更，须重新提交审批后方可生效");
            }
        }
    }

    private static void applyOnboardingFields(MerchantPaymentOnboarding row, String mid, String channel,
                                              String status, UpsertMerchantOnboardingRequest req) {
        row.setMerchantId(mid);
        row.setChannel(channel);
        row.setStatus(status);
        row.setExternalMchId(blankToNull(req.externalMchId()));
        row.setExternalRef(blankToNull(req.externalRef()));
        row.setNote(blankToNull(req.note()));
        row.setUpdatedAt(Instant.now());
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(status) || SUBMITTED.equals(status)) {
            row.setLastSyncedAt(Instant.now());
        }
    }

    private void maybeStartOnboardingApproval(Long operatorId, String mid, String channel,
                                              String status, String previousStatus,
                                              MerchantPaymentOnboarding row) {
        if (!SUBMITTED.equals(status)) {
            return;
        }
        String bizId = String.valueOf(row.getOnboardingId());
        String approvalStatus = approvalWorkflowService.instanceStatus(BIZ_MERCHANT_ONBOARD, bizId).orElse(null);
        String title = "商户进件 " + merchantName(mid) + " · " + channelLabel(channel);
        if ("PENDING".equals(approvalStatus)) {
            // 本行刚从非 SUBMITTED 转入提交，却已有进行中的审批实例（存量不一致状态）：
            // 字段已改而审批快照是旧的，fail-closed 回滚整笔，禁止掉包。
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该进件已有审批进行中，请先处理审批");
        }
        if ("APPROVED".equals(approvalStatus)) {
            // 第二轮提交（已生效换号，或存量草稿带着旧批准）：start 对 APPROVED 是 no-op，
            // 必须显式重开一轮，否则旧批准会被当成新号的批准直接生效。
            approvalWorkflowService.restartAfterApproved(BIZ_MERCHANT_ONBOARD, bizId, operatorId, title);
            return;
        }
        approvalWorkflowService.start(BIZ_MERCHANT_ONBOARD, bizId, operatorId, title);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> liveHints() {
        boolean mock = securityProperties.mockEnabled();
        return Map.of(
                "mockEnabled", mock,
                "registryOnly", true,
                "approvalEnabled", approvalWorkflowService.isDefinitionEnabled(BIZ_MERCHANT_ONBOARD),
                "wechatPayLive", weChatPayProperties.isConfigured() && !mock,
                "alipayPayLive", alipayProperties.isConfigured() && !mock,
                "payScoreLive", payScoreProperties.liveChargeEnabled() && !mock,
                "hint", mock
                        ? "仅登记：进件状态与外部门店号只留痕，不调用微信/支付宝进件 OpenAPI"
                        : "仅登记：生产亦可先登记外部门店号；真实进件 OpenAPI 尚未挂接"
        );
    }

    private MerchantPaymentOnboardingDto toDto(MerchantPaymentOnboarding o, String merchantName) {
        boolean live = switch (o.getChannel()) {
            case CabinetConstants.PAY_CHANNEL_WECHAT -> weChatPayProperties.isConfigured() && !securityProperties.mockEnabled();
            case CabinetConstants.PAY_CHANNEL_ALIPAY -> alipayProperties.isConfigured() && !securityProperties.mockEnabled();
            case PAYSCORE -> payScoreProperties.liveChargeEnabled() && !securityProperties.mockEnabled();
            default -> false;
        };
        String approvalStatus = o.getOnboardingId() == null ? null
                : approvalWorkflowService.instanceStatus(BIZ_MERCHANT_ONBOARD, String.valueOf(o.getOnboardingId()))
                .orElse(null);
        return new MerchantPaymentOnboardingDto(
                o.getOnboardingId(), o.getMerchantId(), merchantName, o.getChannel(), o.getStatus(),
                o.getExternalMchId(), o.getExternalRef(), o.getNote(), o.getLastSyncedAt(),
                o.getCreatedAt(), o.getUpdatedAt(), live, approvalStatus);
    }

    private String merchantName(String merchantId) {
        return merchantMapper.findById(merchantId).map(Merchant::getMerchantName).orElse(merchantId);
    }

    private static String channelLabel(String channel) {
        return switch (channel) {
            case CabinetConstants.PAY_CHANNEL_WECHAT -> "微信";
            case CabinetConstants.PAY_CHANNEL_ALIPAY -> "支付宝";
            case PAYSCORE -> "支付分";
            default -> channel;
        };
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static String trim(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    static String onboardingLockKey(String merchantId, String channel) {
        return "merchant:onboarding:" + merchantId + ":" + channel;
    }

    private <T> T runWithOnboardingLock(String merchantId, String channel,
                                        java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(onboardingLockKey(merchantId, channel), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "商户进件处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(onboardingLockKey(merchantId, channel));
        }
    }
}

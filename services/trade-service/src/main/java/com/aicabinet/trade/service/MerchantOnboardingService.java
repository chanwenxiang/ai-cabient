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
        return list(operatorId, merchantId, channel, status, null);
    }

    /** 无分页兼容入口：数据范围下推 SQL，不再 LIMIT 500 静默截断后冒充全量/总数。 */
    @Transactional(readOnly = true)
    public List<MerchantPaymentOnboardingDto> list(Long operatorId, String merchantId, String channel,
                                                   String status, Long onboardingId) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:onboard:list", "ops:merchant:list");
        String channelFilter = normalizeChannelFilter(channel);
        String statusFilter = normalizeStatusFilter(status);
        assertOnboardingIdFilter(onboardingId);
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        Map<String, String> names = new java.util.HashMap<>();
        return onboardingMapper.searchScoped(merchantId, channelFilter, statusFilter, allowed, onboardingId)
                .stream()
                .map(o -> toDto(o, names.computeIfAbsent(o.getMerchantId(), this::merchantName)))
                .toList();
    }

    /** 服务端分页：total 为数据范围内真实总数；page 0-based，size 上限 200。 */
    @Transactional(readOnly = true)
    public Map<String, Object> listPage(Long operatorId, String merchantId, String channel, String status,
                                        Long onboardingId, int page, int size) {
        return listPage(operatorId, merchantId, channel, status, onboardingId, null, page, size);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> listPage(Long operatorId, String merchantId, String channel, String status,
                                        Long onboardingId, String keyword, int page, int size) {
        permissionService.requireAnyPermission(operatorId, "ops:merchant:onboard:list", "ops:merchant:list");
        if (page < 0 || size < 1 || size > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page 须 >=0，size 须在 1..200");
        }
        String channelFilter = normalizeChannelFilter(channel);
        String statusFilter = normalizeStatusFilter(status);
        assertOnboardingIdFilter(onboardingId);
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        java.util.Collection<String> nameMatched = null;
        if (keyword != null && !keyword.isBlank()) {
            // 商户名称不在进件表：先在数据范围内按名称/编号解析商户，再并入进件查询（不放宽范围）。
            nameMatched = merchantMapper.searchPage(allowed, keyword.trim(), 0, 1000)
                    .getRecords().stream().map(Merchant::getMerchantId).toList();
        }
        var result = onboardingMapper.searchPage(merchantId, channelFilter, statusFilter, allowed,
                onboardingId, keyword, nameMatched, page, size);
        Map<String, String> names = new java.util.HashMap<>();
        List<MerchantPaymentOnboardingDto> items = result.getRecords().stream()
                .map(o -> toDto(o, names.computeIfAbsent(o.getMerchantId(), this::merchantName)))
                .toList();
        return Map.of("items", items, "total", result.getTotal());
    }

    /**
     * 商户自助只读进件状态（商户小程序「我的」）：进件由运营登记/审批，此前商户
     * 看不到自己各渠道是草稿/待审/已生效/已驳回，驳回原因更无处看。只下发渠道、
     * 状态与驳回原因，不下发 externalMchId/externalRef 等渠道登记字段。
     */
    public record MerchantOnboardingStatusView(
            String merchantId,
            String merchantName,
            String channel,
            String status,
            String rejectReason,
            Instant updatedAt) {}

    @Transactional(readOnly = true)
    public List<MerchantOnboardingStatusView> myOnboardingStatus(Long userId) {
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (allowed == null || allowed.isEmpty()) {
            return List.of();
        }
        Map<String, String> names = new java.util.HashMap<>();
        return onboardingMapper.searchScoped(null, null, null, allowed, null).stream()
                .map(o -> new MerchantOnboardingStatusView(
                        o.getMerchantId(),
                        names.computeIfAbsent(o.getMerchantId(), this::merchantName),
                        o.getChannel(),
                        o.getStatus(),
                        STATUS_REJECTED.equals(o.getStatus()) && o.getOnboardingId() != null
                                ? approvalWorkflowService.approvalRejectReason(
                                        BIZ_MERCHANT_ONBOARD, String.valueOf(o.getOnboardingId()))
                                        .orElse(null)
                                : null,
                        o.getUpdatedAt()))
                .toList();
    }

    private static String normalizeChannelFilter(String channel) {
        if (channel == null || channel.isBlank()) {
            return null;
        }
        String normalized = channel.trim().toUpperCase();
        if (!CHANNELS.contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel 仅支持 WECHAT/ALIPAY/PAYSCORE");
        }
        return normalized;
    }

    private static String normalizeStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String normalized = status.trim().toUpperCase();
        if (!STATUSES.contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 status");
        }
        return normalized;
    }

    private static void assertOnboardingIdFilter(Long onboardingId) {
        if (onboardingId != null && onboardingId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "onboardingId 须为正整数");
        }
    }

    @Transactional
    public MerchantPaymentOnboardingDto upsert(Long operatorId, Long onboardingId, UpsertMerchantOnboardingRequest req) {
        if (req == null || req.merchantId() == null || req.merchantId().isBlank()
                || req.channel() == null || req.channel().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户编号与渠道必填");
        }
        String mid = req.merchantId().trim();
        String channel = req.channel().trim().toUpperCase();
        if (!CHANNELS.contains(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel 仅支持 WECHAT/ALIPAY/PAYSCORE");
        }
        return runWithOnboardingLock(mid, channel, () -> doUpsert(operatorId, onboardingId, req, mid, channel, false));
    }

    /**
     * 商户自助建单/重提进件：仅绑定商户，状态强制 SUBMITTED 走运营审批（不可自达 ACTIVE，
     * 也不借编辑直写 REJECTED）。已有草稿/驳回行按商户+渠道定位重提；已生效/审批中由
     * doUpsert 状态机 fail-closed。仅登记口径不变：审批通过不代表渠道已开通。
     */
    @Transactional
    public MerchantPaymentOnboardingDto submitMine(Long userId, UpsertMerchantOnboardingRequest req) {
        if (req == null || req.merchantId() == null || req.merchantId().isBlank()
                || req.channel() == null || req.channel().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商户编号与渠道必填");
        }
        String mid = req.merchantId().trim();
        String channel = req.channel().trim().toUpperCase();
        if (!CHANNELS.contains(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel 仅支持 WECHAT/ALIPAY/PAYSCORE");
        }
        java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (allowed == null || !allowed.contains(mid)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该商户");
        }
        if (!PAYSCORE.equals(channel)
                && (req.externalMchId() == null || req.externalMchId().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "外部商户号必填（渠道进件后取得的商户号）");
        }
        UpsertMerchantOnboardingRequest forced = new UpsertMerchantOnboardingRequest(
                mid, channel, SUBMITTED, req.externalMchId(), req.externalRef(), req.note());
        return runWithOnboardingLock(mid, channel, () -> {
            Long existingId = onboardingMapper.findByMerchantAndChannelForUpdate(mid, channel)
                    .map(MerchantPaymentOnboarding::getOnboardingId).orElse(null);
            return doUpsert(userId, existingId, forced, mid, channel, true);
        });
    }

    @Transactional
    public MerchantPaymentOnboardingDto review(Long operatorId, long onboardingId, boolean approve, String remark) {
        return review(operatorId, onboardingId, approve, remark, false, null);
    }

    /** selfReview* 透传审批流单人模式自审通道：提交人兼唯一审批人时须二次确认+理由，否则本页死锁。 */
    @Transactional
    public MerchantPaymentOnboardingDto review(Long operatorId, long onboardingId, boolean approve, String remark,
                                               boolean selfReviewConfirmed, String selfReviewReason) {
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
            return doReview(operatorId, row, approve, remark, selfReviewConfirmed, selfReviewReason);
        });
    }

    private MerchantPaymentOnboardingDto doReview(Long operatorId, MerchantPaymentOnboarding row,
                                                  boolean approve, String remark,
                                                  boolean selfReviewConfirmed, String selfReviewReason) {
        if (!SUBMITTED.equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已提交进件可审批");
        }
        String bizId = String.valueOf(row.getOnboardingId());
        String instanceStatus = approvalWorkflowService.instanceStatus(BIZ_MERCHANT_ONBOARD, bizId)
                .orElse(null);
        if (instanceStatus == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流尚未发起，请编辑该进件重新提交");
        }
        // 审批中心先办结、进件行未同步的存量不一致：终态只允许同向同步，
        // 反向操作不得把已批准实例的行改成驳回（completeRejected 对终态是 no-op，
        // 旧代码却照样落 REJECTED，形成实例 APPROVED / 行 REJECTED 的分叉）。
        if ("APPROVED".equals(instanceStatus)) {
            if (!approve) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该进件审批已通过，不能驳回；换号请在已生效后重新提交审批");
            }
            return syncReviewedRow(operatorId, row, CabinetConstants.PROMOTION_STATUS_ACTIVE);
        }
        if (STATUS_REJECTED.equals(instanceStatus)) {
            if (approve) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该进件审批已驳回，不能通过；请先同步驳回后编辑重提");
            }
            return syncReviewedRow(operatorId, row, STATUS_REJECTED);
        }
        if (!"PENDING".equals(instanceStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例状态为 " + instanceStatus + "，请编辑该进件重新提交");
        }
        String reason = trim(selfReviewReason);
        if (!approve) {
            if (trim(remark) == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "驳回原因不能为空");
            }
            approvalWorkflowService.completeRejected(operatorId, BIZ_MERCHANT_ONBOARD, bizId,
                    trim(remark), selfReviewConfirmed, reason == null ? trim(remark) : reason);
            if (!STATUS_REJECTED.equals(
                    approvalWorkflowService.instanceStatus(BIZ_MERCHANT_ONBOARD, bizId).orElse(null))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "驳回未生效，请刷新后重试");
            }
            return syncReviewedRow(operatorId, row, STATUS_REJECTED);
        }
        approvalWorkflowService.completeApproved(operatorId, BIZ_MERCHANT_ONBOARD, bizId,
                trim(remark), selfReviewConfirmed, reason == null ? trim(remark) : reason);
        if (approvalWorkflowService.isInstanceApproved(BIZ_MERCHANT_ONBOARD, bizId)) {
            return syncReviewedRow(operatorId, row, CabinetConstants.PROMOTION_STATUS_ACTIVE);
        }
        // 多节点/会签未办结：行保持 SUBMITTED，DTO approvalStatus=PENDING，前端不得报「已通过」。
        auditService.appendLog(operatorId, MERCHANT_ONBOARD_REVIEW, MERCHANT,
                row.getMerchantId(), row.getChannel() + ":NODE_APPROVED");
        return toDto(row, merchantName(row.getMerchantId()));
    }

    private MerchantPaymentOnboardingDto syncReviewedRow(Long operatorId, MerchantPaymentOnboarding row,
                                                         String status) {
        row.setStatus(status);
        // 仅登记从未同步渠道：清掉历史假同步时间，DTO 亦恒返回 null。
        row.setLastSyncedAt(null);
        row.setUpdatedAt(Instant.now());
        onboardingMapper.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<MerchantPaymentOnboarding>lambdaUpdate()
                        .eq(MerchantPaymentOnboarding::getOnboardingId, row.getOnboardingId())
                        .set(MerchantPaymentOnboarding::getStatus, row.getStatus())
                        .set(MerchantPaymentOnboarding::getLastSyncedAt, null)
                        .set(MerchantPaymentOnboarding::getUpdatedAt, row.getUpdatedAt()));
        auditService.appendLog(operatorId, MERCHANT_ONBOARD_REVIEW, MERCHANT,
                row.getMerchantId(), row.getChannel() + ":" + status);
        return toDto(row, merchantName(row.getMerchantId()));
    }

    private MerchantPaymentOnboardingDto doUpsert(Long operatorId, Long onboardingId,
                                                  UpsertMerchantOnboardingRequest req,
                                                  String mid, String channel, boolean selfService) {
        // CONCURRENCY: 两入口（upsert/submitMine）均先 runWithOnboardingLock(merchantId,channel)
        // 再进本方法；行经 loadOrCreateOnboarding 的 findByIdForUpdate/
        // findByMerchantAndChannelForUpdate 行锁读改写，新建撞行由 uk_merchant_channel 唯一键兜底。
        if (selfService) {
            java.util.Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
            if (allowed == null || !allowed.contains(mid)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该商户");
            }
        } else {
            permissionService.requirePermission(operatorId, "ops:merchant:onboard:edit");
            merchantScopeService.requireMerchantAccess(operatorId, mid);
        }
        merchantMapper.findById(mid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "商户不存在：进件不新建商户，请先在「商户与分账」新建商户后填其编号"));
        if (!CHANNELS.contains(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channel 仅支持 WECHAT/ALIPAY/PAYSCORE");
        }
        String status = normalizeOnboardingStatus(req.status());
        MerchantPaymentOnboarding row = loadOrCreateOnboarding(onboardingId, mid, channel);
        String previousStatus = row.getOnboardingId() == null ? null : row.getStatus();
        boolean externalChanged = row.getOnboardingId() != null
                && (!java.util.Objects.equals(blankToNull(row.getExternalMchId()), blankToNull(req.externalMchId()))
                || !java.util.Objects.equals(blankToNull(row.getExternalRef()), blankToNull(req.externalRef())));
        String approvalStatus = row.getOnboardingId() == null ? null
                : approvalWorkflowService.instanceStatus(BIZ_MERCHANT_ONBOARD,
                        String.valueOf(row.getOnboardingId())).orElse(null);
        assertUpsertStatusTransition(previousStatus, status, row.getOnboardingId(), externalChanged,
                approvalStatus, selfService);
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
        auditService.appendLog(operatorId,
                selfService ? "MERCHANT_ONBOARD_SELF_SUBMIT" : "MERCHANT_ONBOARD_UPSERT", MERCHANT, mid,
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
        // 新建与编辑分开：每商户每渠道仅一条（uk_merchant_channel）。旧 upsert 语义下
        // 「新建」撞已有行会静默改掉旧行（含已生效行换号），操作者以为新建了一条。
        onboardingMapper.findByMerchantAndChannelForUpdate(mid, channel).ifPresent(existing -> {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该商户该渠道已有进件记录（ID " + existing.getOnboardingId()
                            + "），请在列表中编辑该条，不要重复新建");
        });
        MerchantPaymentOnboarding row = new MerchantPaymentOnboarding();
        row.setCreatedAt(Instant.now());
        return row;
    }

    private void assertUpsertStatusTransition(String previousStatus, String status, Long onboardingId,
                                              boolean externalChanged, String approvalStatus,
                                              boolean selfService) {
        boolean approvalEnabled = approvalWorkflowService.isDefinitionEnabled(BIZ_MERCHANT_ONBOARD);
        // 审批中冻结整行（含外部商户号/外部单号/备注）：审批人看到的快照不得被提交后改号掉包。
        // 行状态与实例不一致时（草稿行挂 PENDING 实例）同样冻结，防审批快照被掉包。
        if ("PENDING".equals(approvalStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "审批中的进件请通过审批操作处理");
        }
        if (SUBMITTED.equals(previousStatus)
                && approvalStatus != null && !"CANCELLED".equals(approvalStatus)) {
            // 实例已办结但行未同步：先走审批同步（通过→已登记生效 / 驳回→已驳回），
            // 不许借编辑把终态审批的结果改掉。实例缺失/已取消的孤儿行允许重新提交或退回草稿自愈。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该进件审批已办结但状态未同步，请先在列表执行同步后再编辑");
        }
        if (STATUS_REJECTED.equals(status) && !STATUS_REJECTED.equals(previousStatus)) {
            // 驳回只能由审批产生；借编辑接口直写 REJECTED 是无审批人的假驳回。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "已驳回状态只能由审批驳回产生，不能直接保存为已驳回");
        }
        if (SUBMITTED.equals(status) && !approvalEnabled) {
            // 审批流停用时提交审批会落成无实例的 SUBMITTED 孤儿（冻结且无人能批）。
            // 运营口径：停用时可保存草稿，或直接登记生效（仅登记，不开通渠道）。
            // 低危：商户自助只有强制 SUBMITTED 一条路，无草稿/生效入口，此前回
            // 运营文案成死路；自助改明示未保存+联系运营登记的可恢复路径。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    selfService
                            ? "进件审批暂未开通，自助提交暂不可用，本次填写未保存；请联系平台运营登记处理"
                            : "进件审批流未启用：请保存为草稿，或直接登记生效（仅登记）");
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
        // 仅登记从未向渠道同步：旧代码在提交/生效时写 lastSyncedAt=now，
        // 页面「最近同步」会误导为已同步到微信/支付宝。恒清为 null。
        row.setLastSyncedAt(null);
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
            if (!approvalWorkflowService.restartAfterApproved(
                    BIZ_MERCHANT_ONBOARD, bizId, operatorId, title)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批状态已变化，请刷新后重新提交");
            }
            return;
        }
        // startRequired：定义停用/无节点时 fail-closed 回滚整笔。旧 start() 静默返回，
        // 行落 SUBMITTED 却无审批实例，冻结且无人能批（孤儿单）。
        approvalWorkflowService.startRequired(BIZ_MERCHANT_ONBOARD, bizId, operatorId, title);
        if (approvalWorkflowService.instanceStatus(BIZ_MERCHANT_ONBOARD, bizId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流未能发起，请联系管理员检查进件审批配置后重新提交");
        }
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
                        ? "仅登记：进件状态与外部商户号只留痕，不调用微信/支付宝进件 OpenAPI；审批通过仅表示登记生效，不代表渠道已开通"
                        : "仅登记：可先登记外部商户号；真实微信/支付宝进件 OpenAPI 尚未挂接，审批通过不代表渠道已开通"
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
        String rejectReason = o.getOnboardingId() != null && STATUS_REJECTED.equals(o.getStatus())
                ? approvalWorkflowService.approvalRejectReason(BIZ_MERCHANT_ONBOARD,
                        String.valueOf(o.getOnboardingId())).orElse(null)
                : null;
        // lastSyncedAt 恒 null：仅登记模式从未同步渠道，历史假同步时间不回显。
        return new MerchantPaymentOnboardingDto(
                o.getOnboardingId(), o.getMerchantId(), merchantName, o.getChannel(), o.getStatus(),
                o.getExternalMchId(), o.getExternalRef(), o.getNote(), null,
                o.getCreatedAt(), o.getUpdatedAt(), live, approvalStatus, rejectReason);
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

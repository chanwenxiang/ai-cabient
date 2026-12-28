package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ProfitSharingStatusDto;
import com.aicabinet.common.dto.RevenueSplitDto;
import com.aicabinet.common.dto.SubmitProfitSharingRequest;
import com.aicabinet.common.dto.UpsertMerchantRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.RevenueSplitStatuses;
import com.aicabinet.trade.config.ProfitSharingProperties;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.common.util.SensitiveMask;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class MerchantService {
    private static final String PERM_OPS_MERCHANT_SPLIT = "ops:merchant:split";
    private static final String ORDERID = "orderId=";
    private static final String SPLIT = "SPLIT";


    private static final int EXPORT_LIMIT = 5000;

    private final MerchantMapper merchantRepository;
    private final DeviceInfoMapper deviceRepository;
    private final OrderRevenueSplitMapper splitRepository;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final MerchantScopeService merchantScopeService;
    private final WeChatProfitSharingService profitSharingService;
    private final RevenueSplitService revenueSplitService;
    private final ProfitSharingProperties profitSharingProperties;
    private final WeChatPayProperties weChatPayProperties;
    private final DistributedLockService distributedLockService;
    private final MerchantIdService merchantIdService;
    /** §04#1：自注入——确认仅记账的事务体经 Spring 代理生效（同 SiteRentBillService §10#70 范式）。 */
    private final MerchantService self;

    public MerchantService(MerchantMapper merchantRepository,
                           DeviceInfoMapper deviceRepository,
                           OrderRevenueSplitMapper splitRepository,
                           PermissionService permissionService,
                           AdminAuditService auditService,
                           MerchantScopeService merchantScopeService,
                           WeChatProfitSharingService profitSharingService,
                           RevenueSplitService revenueSplitService,
                           ProfitSharingProperties profitSharingProperties,
                           WeChatPayProperties weChatPayProperties,
                           DistributedLockService distributedLockService,
                           MerchantIdService merchantIdService,
                           @org.springframework.context.annotation.Lazy MerchantService self) {
        this.merchantRepository = merchantRepository;
        this.deviceRepository = deviceRepository;
        this.splitRepository = splitRepository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.merchantScopeService = merchantScopeService;
        this.profitSharingService = profitSharingService;
        this.revenueSplitService = revenueSplitService;
        this.profitSharingProperties = profitSharingProperties;
        this.weChatPayProperties = weChatPayProperties;
        this.distributedLockService = distributedLockService;
        this.merchantIdService = merchantIdService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public List<MerchantDto> listMerchants(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:merchant:list");
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        Set<String> allowedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        Map<String, Long> deviceCounts = deviceRepository.findAll().stream()
                .filter(d -> d.getMerchantId() != null)
                .filter(d -> allowed == null || allowed.contains(d.getMerchantId()))
                .filter(d -> allowedDevices == null || allowedDevices.contains(d.getDeviceId()))
                .collect(Collectors.groupingBy(
                        com.aicabinet.trade.domain.DeviceInfo::getMerchantId,
                        Collectors.counting()));
        return merchantRepository.findAll().stream()
                .filter(m -> allowed == null || allowed.contains(m.getMerchantId()))
                .map(m -> toDto(m, deviceCounts.getOrDefault(m.getMerchantId(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<MerchantDto> listMerchantsPage(Long operatorId, int page, int size, String keyword) {
        permissionService.requirePermission(operatorId, "ops:merchant:list");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        Collection<String> scopeFilter = allowed;
        Set<String> allowedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        Map<String, Long> deviceCounts = deviceRepository.findAll().stream()
                .filter(d -> d.getMerchantId() != null)
                .filter(d -> allowed == null || allowed.contains(d.getMerchantId()))
                .filter(d -> allowedDevices == null || allowedDevices.contains(d.getDeviceId()))
                .collect(Collectors.groupingBy(
                        com.aicabinet.trade.domain.DeviceInfo::getMerchantId,
                        Collectors.counting()));
        var result = merchantRepository.searchPage(scopeFilter, blankToNull(keyword), p, s);
        List<MerchantDto> items = result.getRecords().stream()
                .map(m -> toDto(m, deviceCounts.getOrDefault(m.getMerchantId(), 0L)))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    private static void rejectMasked(String value, String fieldLabel) {
        if (value != null && value.contains("***")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    fieldLabel + "为脱敏值不能保存，请打开商户详情后编辑");
        }
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    @Transactional
    public MerchantDto upsertMerchant(Long operatorId, UpsertMerchantRequest request) {
        String rawId = request.merchantId() != null ? request.merchantId().trim() : "";
        boolean exists = !rawId.isBlank() && merchantRepository.findById(rawId).isPresent();
        final String merchantId;
        if (exists) {
            merchantId = rawId;
        } else {
            // 新建：禁止手填（含历史风格 MCH-*）；空串由系统发 12 位号
            merchantId = merchantIdService.resolveForCreate(rawId.isBlank() ? null : rawId);
        }
        return runWithMerchantLock(merchantId, () -> doUpsertMerchant(operatorId, request, merchantId));
    }

    private MerchantDto doUpsertMerchant(Long operatorId, UpsertMerchantRequest request, String merchantId) {
        permissionService.requirePermission(operatorId, "ops:merchant:edit");
        merchantScopeService.requireMerchantAccess(operatorId, merchantId);
        // 安全路2：列表已脱敏，掩码值回写会把真实电话/receiverId/法人/执照覆盖成 ***——直接拒。
        rejectMasked(request.contactPhone(), "联系电话");
        rejectMasked(request.wechatReceiverId(), "微信 receiverId");
        rejectMasked(request.legalPerson(), "法人");
        rejectMasked(request.businessLicenseUrl(), "营业执照");
        Merchant merchant = merchantRepository.findByIdForUpdate(merchantId).orElse(new Merchant());
        boolean isNew = merchant.getMerchantId() == null;
        String prevStatus = merchant.getStatus();
        merchant.setMerchantId(merchantId);
        merchant.setMerchantName(request.merchantName().trim());
        // 部分更新口径（与 legalPerson 同）：null=不传保留现值，显式空串才清空。
        // 旧口径 null 一律清电话/receiver/备注、费率归 0、状态回 ACTIVE，开关类调用漏传字段即静默改资金口径。
        if (request.contactPhone() != null) {
            merchant.setContactPhone(blankToNull(request.contactPhone()));
        }
        // 新建未显式传费率 ⇒ 0（2026-10-17 拍板「平台分账先不收」）；编辑未传保留现值。
        int platformRateBps = request.platformRateBps() != null ? request.platformRateBps()
                : (isNew ? 0 : merchant.getPlatformRateBps());
        if (platformRateBps < 0 || platformRateBps > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "平台抽成比例仅支持 0-10000 bps（0-100%）");
        }
        merchant.setPlatformRateBps(platformRateBps);
        if (request.wechatReceiverId() != null) {
            merchant.setWechatReceiverId(blankToNull(request.wechatReceiverId()));
        }
        // MA-078：status 落白名单——垃圾值会静默从 ACTIVE 过滤面消失，超 16 字符是 PG 22001→500
        String status = request.status() == null || request.status().isBlank()
                ? (isNew ? "ACTIVE" : prevStatus) : request.status().trim().toUpperCase();
        if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE/INACTIVE");
        }
        // 退出清算冻结不得被普通编辑改回 ACTIVE 绕过（冻结时 status 已置 INACTIVE）。
        if (!isNew && "ACTIVE".equals(status) && !"ACTIVE".equals(prevStatus)
                && merchant.getExitStatus() != null && !"NONE".equals(merchant.getExitStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "商户处于退出清算（" + merchant.getExitStatus() + "），不能直接恢复营业状态");
        }
        merchant.setStatus(status);
        if (request.remark() != null) {
            merchant.setRemark(blankToNull(request.remark()));
        }
        if (request.allowMerchantPricingEdit() != null) {
            merchant.setAllowMerchantPricingEdit(request.allowMerchantPricingEdit());
        }
        if (request.packFieldEnabled() != null) {
            merchant.setPackFieldEnabled(request.packFieldEnabled());
        }
        if (request.packBizEnabled() != null) {
            merchant.setPackBizEnabled(request.packBizEnabled());
        }
        if (request.packTeamEnabled() != null) {
            merchant.setPackTeamEnabled(request.packTeamEnabled());
        }
        // MA-165：提现资质两字段此前全栈无写入路径（校验要求非空⇒首个真实商户提现必死锁）。
        // 空串归 null 与 contactPhone 同口径；不传（null）不清空既有值，便于部分更新。
        if (request.legalPerson() != null) {
            merchant.setLegalPerson(blankToNull(request.legalPerson()));
        }
        if (request.businessLicenseUrl() != null) {
            merchant.setBusinessLicenseUrl(blankToNull(request.businessLicenseUrl()));
        }
        String parentId = blankToNull(request.parentMerchantId());
        if (parentId != null) {
            if (parentId.equals(merchantId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级商户不能是自己");
            }
            Merchant parent = merchantRepository.findById(parentId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级商户不存在"));
            merchantScopeService.requireMerchantAccess(operatorId, parentId);
            // 禁止成环：parent 不能落在自己的下级树里
            Set<String> descendants = merchantScopeService.expandWithDescendants(Set.of(merchantId));
            if (descendants.contains(parentId)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上级商户不能落在本节点下级");
            }
            merchant.setParentMerchantId(parent.getMerchantId());
        } else if (request.parentMerchantId() != null) {
            // 显式传空串：清空上级（M01：updateById 忽略 null 列，须 wrapper 显式 set(null)）
            merchant.setParentMerchantId(null);
            merchantRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<Merchant>lambdaUpdate()
                    .eq(Merchant::getMerchantId, merchantId)
                    .set(Merchant::getParentMerchantId, null));
        }
        merchantRepository.save(merchant);
        auditService.appendLog(operatorId, isNew ? "MERCHANT_CREATE" : "MERCHANT_UPDATE",
                "MERCHANT", merchantId, merchant.getMerchantName()
                        + " rateBps=" + merchant.getPlatformRateBps()
                        + " status=" + merchant.getStatus()
                        + " parent=" + merchant.getParentMerchantId()
                        + " pricing=" + merchant.isAllowMerchantPricingEdit()
                        + " packs=" + merchant.isPackFieldEnabled() + "/"
                        + merchant.isPackBizEnabled() + "/" + merchant.isPackTeamEnabled());
        return toDetailDto(merchant, deviceRepository.countByMerchantId(merchantId));
    }

    @Transactional(readOnly = true)
    public PageResult<RevenueSplitDto> listSplits(Long operatorId, int page, int size,
                                                   String merchantKeyword, String status) {
        return listSplits(operatorId, page, size, merchantKeyword, status, null, null);
    }

    /**
     * merchantKeyword 按商户编号精确匹配或商户名称模糊匹配（页面只展示名称时也能查）；
     * deviceId/keyword 为工作台分账异常下钻过滤（keyword=orderId）；status=EXCEPTION 别名不变。
     */
    @Transactional(readOnly = true)
    public PageResult<RevenueSplitDto> listSplits(Long operatorId, int page, int size,
                                                   String merchantKeyword, String status,
                                                   String deviceId, String keyword) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_SPLIT);
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        // 域受限账号传范围外 deviceId 直接 403（同 pushdown 范式）；全局账号非法号返回空页。
        merchantScopeService.requireDeviceFilter(operatorId, deviceId);
        // 货柜级范围同样下推：只按商户范围查会让收窄到单柜的账号看到同商户其它柜的分账。
        Set<String> allowedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        List<String> statuses = resolveSplitStatuses(status);
        List<Merchant> merchants = merchantRepository.findAll();
        Set<String> merchantIds = resolveMerchantKeywordIds(merchants, allowed, merchantKeyword);
        Page<OrderRevenueSplit> result = ((allowed != null && allowed.isEmpty())
                || (merchantIds != null && merchantIds.isEmpty())
                || (allowedDevices != null && allowedDevices.isEmpty()))
                ? Page.empty(pageable)
                : splitRepository.searchOpsSplits(allowed, merchantIds, statuses, deviceId, keyword,
                        allowedDevices, pageable);
        Map<String, String> merchantNames = merchants.stream()
                .filter(m -> allowed == null || allowed.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        return new PageResult<>(
                result.getContent().stream()
                        .map(s -> toSplitDto(s, merchantNames.get(s.getMerchantId())))
                        .toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    @Transactional(readOnly = true)
    public byte[] exportSplitsCsv(Long operatorId, String merchantKeyword, String status) {
        return exportSplitsCsv(operatorId, merchantKeyword, status, null, null);
    }

    @Transactional(readOnly = true)
    public byte[] exportSplitsCsv(Long operatorId, String merchantKeyword, String status,
                                  String deviceId, String keyword) {
        permissionService.requirePermission(operatorId, "ops:merchant:export");
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_SPLIT);
        Pageable pageable = PageRequest.of(0, EXPORT_LIMIT);
        Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
        merchantScopeService.requireDeviceFilter(operatorId, deviceId);
        Set<String> allowedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        List<String> statuses = resolveSplitStatuses(status);
        List<Merchant> merchants = merchantRepository.findAll();
        Set<String> merchantIds = resolveMerchantKeywordIds(merchants, allowed, merchantKeyword);
        Page<OrderRevenueSplit> page = ((allowed != null && allowed.isEmpty())
                || (merchantIds != null && merchantIds.isEmpty())
                || (allowedDevices != null && allowedDevices.isEmpty()))
                ? Page.empty(pageable)
                : splitRepository.searchOpsSplits(allowed, merchantIds, statuses, deviceId, keyword,
                        allowedDevices, pageable);
        if (page.getTotalElements() > EXPORT_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "导出超过 " + EXPORT_LIMIT + " 条，请缩小筛选范围后重试（不静默截断）");
        }
        Map<String, String> merchantNames = merchants.stream()
                .filter(m -> allowed == null || allowed.contains(m.getMerchantId()))
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        StringBuilder sb = new StringBuilder("\uFEFF"
                + "splitId,orderId,merchantId,merchantName,deviceId,grossCents,platformCents,merchantCents,status,createdAt\n");
        for (OrderRevenueSplit s : page.getContent()) {
            sb.append(csv(s.getSplitId())).append(',')
                    .append(csv(s.getOrderId())).append(',')
                    .append(csv(s.getMerchantId())).append(',')
                    .append(csvText(merchantNames.get(s.getMerchantId()))).append(',')
                    .append(csv(s.getDeviceId())).append(',')
                    .append(s.getGrossCents()).append(',')
                    .append(s.getPlatformCents()).append(',')
                    .append(s.getMerchantCents()).append(',')
                    .append(csv(s.getStatus())).append(',')
                    .append(csv(s.getCreatedAt() == null ? "" : String.valueOf(s.getCreatedAt()))).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 审计 B2（2026-10-16）：本方法**不再开整体事务**——旧实现把微信分账 HTTP 包在
     * 事务里（DB 连接被网络 I/O 拖住）。跨阶段串行化由订单分账分布式锁承担
     * （runWithOrderSplitLock，Redisson 60s）；submitSplit 内部自管三段式短事务。
     */
    public RevenueSplitDto submitWeChatProfitSharing(Long operatorId, String splitId,
                                                     SubmitProfitSharingRequest request) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_SPLIT);
        OrderRevenueSplit split = splitRepository.findById(splitId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
        return runWithOrderSplitLock(split.getOrderId(), () -> {
            OrderRevenueSplit locked = splitRepository.findByOrderIdForUpdate(split.getOrderId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
            merchantScopeService.requireMerchantAccess(operatorId, locked.getMerchantId());
            Merchant merchant = merchantRepository.findById(locked.getMerchantId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
            String wxTxn = request != null ? request.wxTransactionId() : null;
            if (wxTxn == null || wxTxn.isBlank()) {
                wxTxn = locked.getWechatTransactionId();
            }
            if (wxTxn == null || wxTxn.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        ApiMessages.INVALID_REQUEST + "：需提供 wxTransactionId（购物订单当前为余额支付）");
            }
            if (!splitId.equals(locked.getSplitId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "分账记录已变更，请刷新后重试");
            }
            OrderRevenueSplit updated;
            try {
                updated = profitSharingService.submitSplit(locked, merchant, wxTxn);
            } catch (IllegalStateException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
            }
            auditService.appendLog(operatorId, "PROFIT_SHARING_SUBMIT", SPLIT, splitId,
                    ORDERID + locked.getOrderId() + " status=" + updated.getStatus());
            return toSplitDto(updated, merchant.getMerchantName());
        });
    }

    public RevenueSplitDto refreshWeChatProfitSharing(Long operatorId, String splitId) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_SPLIT);
        OrderRevenueSplit split = splitRepository.findById(splitId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
        return runWithOrderSplitLock(split.getOrderId(), () -> {
            OrderRevenueSplit locked = splitRepository.findByOrderIdForUpdate(split.getOrderId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
            merchantScopeService.requireMerchantAccess(operatorId, locked.getMerchantId());
            if (!splitId.equals(locked.getSplitId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "分账记录已变更，请刷新后重试");
            }
            OrderRevenueSplit updated;
            try {
                updated = profitSharingService.refreshSplitStatus(locked);
            } catch (IllegalStateException e) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
            }
            auditService.appendLog(operatorId, "PROFIT_SHARING_REFRESH", SPLIT, splitId,
                    ORDERID + locked.getOrderId() + " status=" + updated.getStatus());
            String merchantName = merchantRepository.findById(locked.getMerchantId())
                    .map(Merchant::getMerchantName)
                    .orElse(null);
            return toSplitDto(updated, merchantName);
        });
    }

    /**
     * 确认仅记账完结：无微信分账接收方时商户份额已入钱包，运营确认后不再占用「分账待跟进」。
     *
     * <p>§04#1（2026-12-06 / MA-276）：锁必须在事务之外——去 {@code @Transactional}，
     * {@code runWithOrderSplitLock} 最外层，事务体经 {@code self} 代理进
     * {@link #doConfirmLedgerOnlyTx}。内层 {@code revenueSplitService.confirmLedgerOnly}
     * 的订单分账锁在本锁（Redisson 可重入、同 key 同线程）内再入安全。
     */
    public RevenueSplitDto confirmLedgerOnly(Long operatorId, String splitId, String reason) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_SPLIT);
        OrderRevenueSplit split = splitRepository.findById(splitId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
        return runWithOrderSplitLock(split.getOrderId(),
                () -> self.doConfirmLedgerOnlyTx(operatorId, splitId, split.getOrderId(), reason));
    }

    /** §04#1：确认仅记账事务体。必须经 {@code self.} 调用才走代理。 */
    @Transactional
    public RevenueSplitDto doConfirmLedgerOnlyTx(Long operatorId, String splitId, String orderId, String reason) {
        OrderRevenueSplit locked = splitRepository.findByOrderIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
        merchantScopeService.requireMerchantAccess(operatorId, locked.getMerchantId());
        OrderRevenueSplit updated;
        try {
            updated = revenueSplitService.confirmLedgerOnly(locked);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
        String note = (reason == null || reason.isBlank()) ? "ledger-confirmed" : reason.trim();
        auditService.appendLog(operatorId, "SPLIT_LEDGER_CONFIRM", SPLIT, splitId,
                ORDERID + locked.getOrderId() + "; reason=" + note);
        String merchantName = merchantRepository.findById(locked.getMerchantId())
                .map(Merchant::getMerchantName)
                .orElse(null);
        return toSplitDto(updated, merchantName);
    }

    @Transactional(readOnly = true)
    public ProfitSharingStatusDto profitSharingStatus(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_MERCHANT_SPLIT);
        boolean enabled = profitSharingProperties.enabled();
        boolean apiReady = profitSharingService.isApiReady();
        boolean mock = profitSharingService.isMockMode();
        String note = profitSharingNote(enabled, mock, weChatPayProperties.isConfigured(), apiReady);
        return new ProfitSharingStatusDto(
                enabled,
                apiReady,
                profitSharingProperties.retryEnabled(),
                profitSharingProperties.retryBatchSize(),
                wechatConfigLabel(mock, weChatPayProperties.isConfigured()),
                note
        );
    }

    /**
     * 列表口径（安全路2）：与用户列表同口径脱敏——电话 PhoneMask、receiverId/法人/执照 URL
     * SensitiveMask。列表码（ops:merchant:list）只够看掩码；全量见 {@link #getMerchantDetail}
     * （ops:merchant:edit）。编辑表单必须先拉详情，禁止拿列表行回填保存（掩码回写会被拒）。
     */
    private MerchantDto toDto(Merchant m, long deviceCount) {
        return new MerchantDto(
                m.getMerchantId(), m.getMerchantName(), PhoneMask.mask(m.getContactPhone()),
                // 联系人姓名同法人脱敏：列表行可经前端 CSV 整表落盘，姓名明文此前漏掩
                SensitiveMask.name(m.getAlertContactName()), PhoneMask.mask(m.getAlertContactPhone()),
                m.getPlatformRateBps(), SensitiveMask.identifier(m.getWechatReceiverId()), m.getStatus(),
                m.getRemark(), deviceCount,
                m.isAllowMerchantPricingEdit(),
                m.isPackFieldEnabled(), m.isPackBizEnabled(), m.isPackTeamEnabled(),
                m.getParentMerchantId(),
                SensitiveMask.name(m.getLegalPerson()), SensitiveMask.url(m.getBusinessLicenseUrl()),
                m.getCreatedAt(), m.getUpdatedAt(),
                SensitiveMask.name(m.getContactName()));
    }

    /** 详情口径：全量字段，仅编辑权限 + 商户范围双过后返回。 */
    private MerchantDto toDetailDto(Merchant m, long deviceCount) {
        return new MerchantDto(
                m.getMerchantId(), m.getMerchantName(), m.getContactPhone(),
                m.getAlertContactName(), m.getAlertContactPhone(),
                m.getPlatformRateBps(), m.getWechatReceiverId(), m.getStatus(),
                m.getRemark(), deviceCount,
                m.isAllowMerchantPricingEdit(),
                m.isPackFieldEnabled(), m.isPackBizEnabled(), m.isPackTeamEnabled(),
                m.getParentMerchantId(),
                m.getLegalPerson(), m.getBusinessLicenseUrl(),
                m.getCreatedAt(), m.getUpdatedAt(),
                m.getContactName());
    }

    /** 商户详情（全量）：编辑页打开时拉取，权限 ops:merchant:edit + 商户数据范围。 */
    @Transactional(readOnly = true)
    public MerchantDto getMerchantDetail(Long operatorId, String merchantId) {
        permissionService.requirePermission(operatorId, "ops:merchant:edit");
        String id = merchantId == null ? "" : merchantId.trim();
        merchantScopeService.requireMerchantAccess(operatorId, id);
        Merchant merchant = merchantRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
        return toDetailDto(merchant, deviceRepository.countByMerchantId(id));
    }

    private RevenueSplitDto toSplitDto(OrderRevenueSplit s, String merchantName) {
        String deviceName = null;
        if (s.getDeviceId() != null && !s.getDeviceId().isBlank()) {
            deviceName = deviceRepository.findById(s.getDeviceId())
                    .map(DeviceInfo::getDeviceName)
                    .orElse(null);
        }
        return new RevenueSplitDto(
                s.getSplitId(), s.getOrderId(), s.getMerchantId(), merchantName,
                s.getDeviceId(), s.getGrossCents(), s.getPlatformCents(),
                s.getMerchantCents(), s.getStatus(), s.getWechatOutOrderNo(),
                s.getWechatTransactionId(), s.getFailureReason(), s.getCreatedAt(),
                s.getSettlementBatchNo(), s.getSettleAfter(), s.getSettledAt(),
                deviceName);
    }

    /**
     * 商户筛选词 → 商户编号集合：编号精确匹配或名称包含匹配（不区分大小写），
     * 且只在操作者可见范围内解析——范围外商户查不到，也不靠 403 泄露其存在。
     * 返回 null 表示未填筛选词（不限商户，仍受 allowed 范围约束）；空集表示无匹配。
     */
    static Set<String> resolveMerchantKeywordIds(Collection<Merchant> merchants,
                                                 Set<String> allowed, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String kw = keyword.trim();
        String kwLower = kw.toLowerCase(java.util.Locale.ROOT);
        return merchants.stream()
                .filter(m -> allowed == null || allowed.contains(m.getMerchantId()))
                .filter(m -> kw.equals(m.getMerchantId())
                        || (m.getMerchantName() != null
                                && m.getMerchantName().toLowerCase(java.util.Locale.ROOT).contains(kwLower)))
                .map(Merchant::getMerchantId)
                .collect(Collectors.toSet());
    }

    static List<String> resolveSplitStatuses(String status) {
        if (status == null || status.isBlank()) {
            return List.of();
        }
        String key = status.trim().toUpperCase();
        if ("EXCEPTION".equals(key)) {
            // 工作台「分账异常」下钻：与计数共用同一状态集（不含 ACCRUED，PENDING 口径更宽）。
            return OpsWorkbenchQueryService.SPLIT_EXCEPTION_STATUSES;
        }
        if ("PENDING".equals(key)) {
            return List.of("ACCRUED", "LEDGER_ONLY", "WECHAT_FAILED", "FAILED");
        }
        // 未知状态直接 400：旧口径原样下推查出空页，运营会把「参数写错」看成「没有分账」。
        if (!RevenueSplitStatuses.EARNED.contains(key)
                && !RevenueSplitStatuses.NOT_EARNED.contains(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知分账状态：" + status.trim());
        }
        return List.of(key);
    }

    private static String csv(String value) {
        // S3：统一走 CsvCells——补公式注入中和（=+-@ 前缀在 Excel 中可执行）
        return com.aicabinet.trade.support.CsvCells.escape(value);
    }

    /** 自由文本列（商户名）：嵌入 PII 脱敏后再转义。 */
    private static String csvText(String value) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(value);
    }

    static String merchantLockKey(String merchantId) {
        return "merchant:" + merchantId;
    }

    private <T> T runWithMerchantLock(String merchantId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(merchantLockKey(merchantId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "商户资料处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(merchantLockKey(merchantId));
        }
    }

    private <T> T runWithOrderSplitLock(String orderId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(RevenueSplitService.orderSplitLockKey(orderId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单分账处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(RevenueSplitService.orderSplitLockKey(orderId));
        }
    }

    /**
     * 分账状态横幅文案。开关关时不能只写「改环境变量开启」——真实分账还依赖服务商进件、
     * 商户接收方与微信交易号等联调，单开开关不等于能分账（且钱包已入账的单再分会双付）。
     */
    static String profitSharingNote(boolean enabled, boolean mock, boolean configured, boolean apiReady) {
        if (!enabled) {
            return "微信真实分账未启用，当前为仅记账模式：商户份额已入商户钱包，不调用微信分账。"
                    + "真实分账须待服务商进件、商户接收方与交易号联调完成后由运维开启，单改开关不能直接分账";
        }
        if (mock) {
            return "分账联调模拟已启用（不调用微信接口，不产生真实资金分账）";
        }
        if (!configured) {
            return "微信支付配置不完整，无法调用真实分账接口，当前分账不会提交到微信";
        }
        if (!apiReady) {
            return "真实分账接口未就绪，当前分账不会提交到微信";
        }
        return "真实分账接口就绪；仅记账订单仍只入商户钱包，不重复提交微信分账";
    }

    private static String wechatConfigLabel(boolean mock, boolean configured) {
        if (mock) {
            return "MOCK";
        }
        return configured ? "CONFIGURED" : "MISSING";
    }
}

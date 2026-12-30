package com.aicabinet.trade.service;
import com.aicabinet.trade.dto.JiangyiGatherDtos.MerchantGatherStatusDto;
import com.aicabinet.trade.domain.Merchant;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.*;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.DeviceNameSupport;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.storage.MinioVideoService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
public class MerchantPortalService {


    private final PermissionService permissionService;
    private final MerchantFinanceService merchantFinanceService;
    private final CompetitiveGapService competitiveGapService;
    private final MerchantScopeService merchantScopeService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final OpsUserMerchantMapper userMerchantRepository;
    private final OpsUserRoleMapper userRoleRepository;
    private final OpsRoleMapper roleRepository;
    private final OpsPermissionMapper permissionRepository;
    private final MerchantMapper merchantRepository;
    private final DeviceInfoMapper deviceRepository;
    private final CabinetOrderMapper orderRepository;
    private final OrderRevenueSplitMapper splitRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final ReplenishmentTaskMapper replenishmentTaskRepository;
    private final ReplenishmentTaskLineMapper replenishmentTaskLineRepository;
    private final ReplenishmentRouteMapper replenishmentRouteRepository;
    private final DisputeTicketMapper disputeRepository;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final PullOffTaskMapper pullOffTaskRepository;
    private final DeviceSlotService deviceSlotService;
    private final InventoryLotService inventoryLotService;
    private final AdminAuditService auditService;
    private final PasswordEncoder passwordEncoder;
    private final DeviceTemperatureReadingMapper temperatureReadingRepository;
    private final DeviceServiceClient deviceServiceClient;
    private final OperatorUserIdAllocator operatorUserIdAllocator;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final DistributedLockService distributedLockService;
    private final DisputeService disputeService;
    private final MerchantWorkbenchQueryService workbenchQueryService;
    private final MerchantDevicePortalService devicePortalService;
    /** CB-050 扩展：理货记录（补货/配货明细只读聚合） */
    private final TallyLedgerService tallyLedgerService;
    /** CB-050 扩展：柜机盘点凭证上传/回看 */
    private final FileAttachmentService fileAttachmentService;
    private final MerchantInventoryPortalService inventoryPortalService;
    private final MerchantTeamAdminService teamAdminService;
    private final SystemConfigService systemConfigService;
    private final MinioVideoService minioVideoService;
    private final JiangyiOrderVideoService jiangyiOrderVideoService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final MerchantPortalService self;

    public MerchantPortalService(MerchantFinanceService merchantFinanceService,
                                 @org.springframework.context.annotation.Lazy CompetitiveGapService competitiveGapService,
                                 PermissionService permissionService,
                                 MerchantScopeService merchantScopeService,
                                 MerchantPortalGuard merchantPortalGuard,
                                 UserInfoMapper userInfoRepository,
                                 UserAccountMapper userAccountRepository,
                                 OpsUserMerchantMapper userMerchantRepository,
                                 OpsUserRoleMapper userRoleRepository,
                                 OpsRoleMapper roleRepository,
                                 OpsPermissionMapper permissionRepository,
                                 MerchantMapper merchantRepository,
                                 DeviceInfoMapper deviceRepository,
                                 CabinetOrderMapper orderRepository,
                                 OrderRevenueSplitMapper splitRepository,
                                 ShoppingSessionMapper sessionRepository,
                                 ReplenishmentTaskMapper replenishmentTaskRepository,
                                 ReplenishmentTaskLineMapper replenishmentTaskLineRepository,
                                 ReplenishmentRouteMapper replenishmentRouteRepository,
                                 DisputeTicketMapper disputeRepository,
                                 DeviceSkuInventoryMapper inventoryRepository,
                                 PullOffTaskMapper pullOffTaskRepository,
                                 DeviceSlotService deviceSlotService,
                                 InventoryLotService inventoryLotService,
                                 AdminAuditService auditService,
                                 PasswordEncoder passwordEncoder,
                                 DeviceTemperatureReadingMapper temperatureReadingRepository,
                                 DeviceServiceClient deviceServiceClient,
                                 OperatorUserIdAllocator operatorUserIdAllocator,
                                 MerchantFeaturePackService merchantFeaturePackService,
                                 DistributedLockService distributedLockService,
                                 @Lazy DisputeService disputeService,
                                 MerchantWorkbenchQueryService workbenchQueryService,
                                 MerchantDevicePortalService devicePortalService,
                                 TallyLedgerService tallyLedgerService,
                                 FileAttachmentService fileAttachmentService,
                                 MerchantInventoryPortalService inventoryPortalService,
                                 MerchantTeamAdminService teamAdminService,
                                 SystemConfigService systemConfigService,
                                 MinioVideoService minioVideoService,
                                 JiangyiOrderVideoService jiangyiOrderVideoService,
                                 @Lazy MerchantPortalService self) {
        this.merchantFinanceService = merchantFinanceService;
        this.competitiveGapService = competitiveGapService;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.userMerchantRepository = userMerchantRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.permissionRepository = permissionRepository;
        this.merchantRepository = merchantRepository;
        this.deviceRepository = deviceRepository;
        this.orderRepository = orderRepository;
        this.splitRepository = splitRepository;
        this.sessionRepository = sessionRepository;
        this.replenishmentTaskRepository = replenishmentTaskRepository;
        this.replenishmentTaskLineRepository = replenishmentTaskLineRepository;
        this.replenishmentRouteRepository = replenishmentRouteRepository;
        this.disputeRepository = disputeRepository;
        this.inventoryRepository = inventoryRepository;
        this.pullOffTaskRepository = pullOffTaskRepository;
        this.deviceSlotService = deviceSlotService;
        this.inventoryLotService = inventoryLotService;
        this.auditService = auditService;
        this.passwordEncoder = passwordEncoder;
        this.temperatureReadingRepository = temperatureReadingRepository;
        this.deviceServiceClient = deviceServiceClient;
        this.operatorUserIdAllocator = operatorUserIdAllocator;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.distributedLockService = distributedLockService;
        this.disputeService = disputeService;
        this.workbenchQueryService = workbenchQueryService;
        this.devicePortalService = devicePortalService;
        this.tallyLedgerService = tallyLedgerService;
        this.fileAttachmentService = fileAttachmentService;
        this.inventoryPortalService = inventoryPortalService;
        this.teamAdminService = teamAdminService;
        this.systemConfigService = systemConfigService;
        this.minioVideoService = minioVideoService;
        this.jiangyiOrderVideoService = jiangyiOrderVideoService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public MerchantMeDto getMe(Long userId) {
        merchantPortalGuard.requireAccess(userId);
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
        Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        Map<String, Long> deviceCounts = deviceRepository.findByMerchantIdIn(allowed).stream()
                .collect(Collectors.groupingBy(DeviceInfo::getMerchantId, Collectors.counting()));
        // 中危：按范围 ID 批量查，不再 findAll 全量内存过滤（商户量增长后每请求全表）。
        List<MerchantDto> merchants = (allowed == null || allowed.isEmpty()
                ? List.<Merchant>of() : merchantRepository.selectBatchIds(allowed)).stream()
                .map(m -> toMerchantDto(m, deviceCounts.getOrDefault(m.getMerchantId(), 0L)))
                .toList();
        List<String> permissions = merchantFeaturePackService.filterPermissions(
                userId,
                permissionRepository.findPermCodesByUserId(userId).stream()
                        .filter(p -> p.startsWith("merchant:"))
                        .sorted()
                        .toList());
        boolean canEditPricing = merchants.stream().anyMatch(MerchantDto::allowMerchantPricingEdit);
        List<String> enabledPacks = merchantFeaturePackService.enabledPacksList(userId);
        boolean requireEvidence = systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_EVIDENCE, true);
        boolean requireDoor = systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_DOOR, true);
        boolean requireCheckInLocation = systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_CHECK_IN_REQUIRE_LOCATION, true);
        int checkInMaxDistanceM = systemConfigService.getInt(
                SystemConfigService.REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M, 500);
        return new MerchantMeDto(
                user.getUserId(), user.getPhoneNumber(), user.getName(),
                merchants, permissions, canEditPricing, enabledPacks,
                requireEvidence, requireDoor, requireCheckInLocation, checkInMaxDistanceM);
    }

    @Transactional(readOnly = true)
    public MerchantDashboardStatsDto getStats(Long userId) {
        return workbenchQueryService.getStats(userId);
    }

    /** 商户自助读取补货配置（默认取其绑定的第一个商户；多商户可显式传 merchantId）。 */
    @Transactional(readOnly = true)
    public MerchantOpsConfigDto getMyOpsConfig(Long userId, String merchantId) {
        merchantPortalGuard.requireAccess(userId);
        String target = resolveMyMerchant(userId, merchantId);
        return competitiveGapService.getOpsConfigInternal(target);
    }

    /**
     * 商户自助保存补货配置（仅能操作自己绑定的商户）。
     * 批次 Q 拍板保留的双门：控制器注解是 merchant:replenishment:view（商户端自助入口的粗门），
     * 服务层 merchant:replenishment:request 才是「能改补货相关配置」的细门。此前注释写的
     * 「list 由控制器校验」与两侧实现都不符（已订正）。把注解换成 request = 放进没有 view 的人，
     * 删掉任何一边都是改访问集合 ⇒ 勿顺手对齐。
     */
    @Transactional
    public MerchantOpsConfigDto saveMyOpsConfig(Long userId, String merchantId, MerchantOpsConfigDto body) {
        merchantPortalGuard.requireAccess(userId);
        permissionService.requirePermission(userId, "merchant:replenishment:request");
        String target = resolveMyMerchant(userId, merchantId);
        return competitiveGapService.saveOpsConfigInternal(userId, target, body);
    }

    private String resolveMyMerchant(Long userId, String merchantId) {
        Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (merchantId != null && !merchantId.isBlank()) {
            if (!allowed.contains(merchantId.trim())) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.FORBIDDEN, "无权操作该商户");
            }
            return merchantId.trim();
        }
        if (allowed.size() == 1) return allowed.iterator().next();
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "请选择商户");
    }

    @Transactional(readOnly = true)
    public MerchantTrendDto getTrend(Long userId, int days) {
        return workbenchQueryService.getTrend(userId, days);
    }

    @Transactional(readOnly = true)
    public MerchantWorkbenchDto getWorkbench(Long userId) {
        return workbenchQueryService.getWorkbench(userId);
    }

    /**
     * CB-050 扩展：可切换组织列表（绑定商户 + 下级商户树）。
     * 后端数据本就按 allowedMerchantIds 全树放行，切换为前端上下文过滤（存储所选 merchantId）。
     */
    @Transactional(readOnly = true)
    public List<MerchantOrgDto> orgs(Long userId) {
        merchantPortalGuard.requireAccess(userId);
        Set<String> ids = merchantScopeService.allowedMerchantIds(userId);
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Map<String, String> names = merchantRepository.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getMerchantId, m -> com.aicabinet.trade.support.MerchantNameSupport.resolve(
                                m.getMerchantId(), m.getMerchantName()),
                        (a, b) -> a, java.util.HashMap::new));
        return ids.stream()
                .map(id -> new MerchantOrgDto(id, names.getOrDefault(id, id)))
                .sorted(java.util.Comparator.comparing(MerchantOrgDto::merchantName))
                .toList();
    }

    /** CB-050 扩展：柜机盘点凭证上传（refType=DEVICE_STOCKTAKE，返回 url 回填 photoEvidenceUrl）。 */
    public FileAttachmentDto uploadStocktakeEvidence(Long userId, String deviceId,
                                                     org.springframework.web.multipart.MultipartFile file) {
        permissionService.requirePermission(userId, "merchant:slots:edit");
        merchantPortalGuard.requireAccess(userId);
        // MA-068：写侧必须与回看面（streamStocktakeEvidence）同闸——只按权限码放行会漏掉设备归属，
        // 商户 A 的凭证能挂到商户 B 的柜机上，盘点证据链跨租户污染。
        merchantScopeService.requireDeviceAccess(userId, deviceId);
        return fileAttachmentService.uploadDeviceStocktakeEvidence(userId, deviceId, file);
    }

    /** CB-050 扩展：柜机盘点凭证回看（流式）。 */
    public void streamStocktakeEvidence(Long userId, String deviceId, Long fileId,
                                        jakarta.servlet.http.HttpServletResponse response)
            throws java.io.IOException {
        permissionService.requirePermission(userId, "merchant:devices:detail");
        merchantScopeService.requireDeviceAccess(userId, deviceId);
        fileAttachmentService.stream(
                fileAttachmentService.requireDeviceStocktakeEvidence(deviceId, fileId), response);
    }

    /** 盘点开门（2026-10-28）：开门柜逐商品盘点前的开门动作，见 MerchantDevicePortalService。 */
    public SessionDto openStocktakeDoor(Long userId, String deviceId) {
        return devicePortalService.openStocktakeDoor(userId, deviceId);
    }

    /** 开门柜盘点提交（2026-10-28）：逐商品实盘覆盖式调账。 */
    public MerchantDoorStocktakeResult submitDoorStocktake(Long userId, String deviceId,
                                                           MerchantDoorStocktakeRequest request) {
        return devicePortalService.submitDoorStocktake(userId, deviceId, request);
    }

    /** CB-050 扩展：理货记录-配货（补货任务行粒度只读聚合，TallyLedgerService）。 */
    @Transactional(readOnly = true)
    public PageResult<TallyRecordRowDto> tallyRecords(Long userId, String deviceId,
                                                      int page, int size, int days) {
        permissionService.requirePermission(userId, "merchant:replenishment:view");
        merchantScopeService.requireDeviceAccess(userId, deviceId);
        // 商户端按单柜下钻（@PathVariable），范围已被 requireDeviceAccess 收敛 ⇒ 单元素下推
        return tallyLedgerService.ledger(page, size, List.of(deviceId.trim()), null, days, null);
    }

    /**
     * CB-050 扩展：理货记录-盘点（AISLE_AUDIT 运维事件，盘点时写入）。
     * 不加 readOnly：dev mock 允许列表为空时补演示事件（写库），readOnly 事务会炸 INSERT。
     */
    @Transactional
    public PageResult<DeviceOpsEventDto> stocktakeEvents(Long userId, String deviceId,
                                                         int page, int size) {
        permissionService.requirePermission(userId, "merchant:devices:detail");
        merchantScopeService.requireDeviceAccess(userId, deviceId);
        return competitiveGapService.listDeviceOpsEvents(userId, "AISLE_AUDIT", null, deviceId, page, size, false);
    }

    public List<MerchantDeviceDto> listDevices(Long userId) {
        return devicePortalService.listDevices(userId);
    }

    @Transactional(readOnly = true)
    public DeviceDetailDto getDeviceDetail(Long userId, String deviceId) {
        return devicePortalService.getDeviceDetail(userId, deviceId);
    }

    @Transactional(readOnly = true)
    public MerchantDeviceSettingsDto getDeviceSettings(Long userId, String deviceId) {
        return devicePortalService.getDeviceSettings(userId, deviceId);
    }

    @Transactional
    public MerchantDeviceSettingsDto updateDeviceSettings(Long userId, String deviceId,
                                                          UpdateMerchantDeviceSettingsRequest request) {
        return devicePortalService.updateDeviceSettings(userId, deviceId, request);
    }

    @Transactional(readOnly = true)
    public List<DeviceTemperatureReadingDto> getTemperatureHistory(Long userId, String deviceId, int hours) {
        return devicePortalService.getTemperatureHistory(userId, deviceId, hours);
    }

    @Transactional(readOnly = true)
    public List<MerchantDeviceReportDto> deviceReports(Long userId) {
        return devicePortalService.deviceReports(userId);
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long userId, int page, int size, String deviceId) {
        return listOrders(userId, page, size, deviceId, null);
    }

    /** CB-050 收尾：切换组织上下文——merchantId 非空时按该商户设备集收窄订单。 */
    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long userId, int page, int size, String deviceId,
                                                 String merchantId) {
        return listOrders(userId, page, size, deviceId, merchantId, null, null, null, null, false);
    }

    /**
     * AU-180（2026-10-18 批次 2）：全字段重载——status/from/to/keyword/excludeZero 此前被
     * 5 参版静默落 null/false（商户端四项筛选全部无效），现透传给 MerchantOrderListQuery。
     */
    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long userId, int page, int size, String deviceId,
                                                 String merchantId, String status, String fromDate,
                                                 String toDate, String keyword, boolean excludeZeroAmount) {
        java.util.Collection<String> restrictDeviceIds = null;
        if (merchantId != null && !merchantId.isBlank()) {
            restrictDeviceIds = deviceRepository.findByMerchantIdIn(java.util.List.of(merchantId.trim()))
                    .stream()
                    .map(DeviceInfo::getDeviceId)
                    .collect(Collectors.toSet());
        }
        return merchantFinanceService.listOrders(userId, new MerchantFinanceService.MerchantOrderListQuery(
                page, size, deviceId, blankToNull(status), blankToNull(fromDate), blankToNull(toDate),
                blankToNull(keyword), excludeZeroAmount, restrictDeviceIds));
    }

    @Transactional(readOnly = true)
    public OrderReadModel getOrder(Long userId, String orderId) {
        return merchantFinanceService.getOrder(userId, orderId);
    }

    @Transactional(readOnly = true)
    public PageResult<MerchantDisputeSummaryDto> listDisputes(Long userId, int page, int size,
                                                     String status, String deviceId) {
        permissionService.requirePermission(userId, "merchant:disputes:list");
        merchantPortalGuard.requireAccess(userId);
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        Collection<String> deviceScope = merchantFeaturePackService.intersectDeviceFilterForPack(
                userId, deviceId, MerchantFeaturePacks.BIZ);
        Page<DisputeTicket> result;
        if (deviceScope != null && deviceScope.isEmpty()) {
            result = Page.empty(pageable);
        } else if (deviceScope != null) {
            result = disputeRepository.searchByDeviceIds(
                    blankToNull(status), null, deviceScope, null, null, null, pageable);
        } else {
            result = disputeRepository.search(blankToNull(status), null, blankToNull(deviceId), null, null, null, pageable);
        }
        return new PageResult<>(
                result.getContent().stream().map(this::toMerchantDisputeSummary).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements()
        );
    }

    @Transactional(readOnly = true)
    public List<DeviceInventoryDto> listInventory(Long userId, String deviceId, boolean lowStockOnly) {
        return inventoryPortalService.listInventory(userId, deviceId, lowStockOnly);
    }

    @Transactional(readOnly = true)
    public List<PullOffTaskDto> listExpiryAlerts(Long userId) {
        return inventoryPortalService.listExpiryAlerts(userId);
    }

    @Transactional
    public List<MerchantDto> updateProfile(Long userId, UpdateMerchantProfileRequest request) {
        permissionService.requirePermission(userId, "merchant:profile:edit");
        merchantPortalGuard.requireAccess(userId);
        return runWithMerchantProfileLock(userId, () -> doUpdateProfile(userId, request));
    }

    private List<MerchantDto> doUpdateProfile(Long userId, UpdateMerchantProfileRequest request) {
        Set<String> allowed = merchantFeaturePackService.allowedMerchantIdsForPack(
                userId, MerchantFeaturePacks.TEAM);
        if (allowed == null || allowed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该商户未开通对应功能包");
        }
        // MA-R3-4：带 merchantId = 只改这一个商户（多商户账号不再一次覆盖全部绑定商户的联系方式）；
        // 不带仅单商户账号兼容（改其唯一商户），多商户账号不带须 400。前端「编辑资料」一律带 merchantId。
        String targetId = request.merchantId() == null ? null : request.merchantId().trim();
        List<Merchant> merchants;
        if (targetId != null && !targetId.isEmpty()) {
            if (!allowed.contains(targetId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该商户");
            }
            merchants = merchantRepository.findByIdForUpdate(targetId).map(List::of).orElseGet(List::of);
            if (merchants.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商户不存在");
            }
        } else if (allowed.size() == 1) {
            String onlyId = allowed.iterator().next();
            merchants = merchantRepository.findByIdForUpdate(onlyId).map(List::of).orElseGet(List::of);
            if (merchants.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商户不存在");
            }
        } else {
            // 中危：多商户账号不带 merchantId 不得一次改全部绑定商户资料，须明确指定。
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "多商户账号编辑资料须指定 merchantId");
        }
        for (Merchant m : merchants) {
            Merchant locked = merchantRepository.findByIdForUpdate(m.getMerchantId()).orElse(m);
            if (request.contactPhone() != null) {
                locked.setContactPhone(blankToNull(request.contactPhone()));
            }
            if (request.alertContactName() != null) {
                locked.setAlertContactName(blankToNull(request.alertContactName()));
            }
            if (request.alertContactPhone() != null) {
                locked.setAlertContactPhone(blankToNull(request.alertContactPhone()));
            }
            merchantRepository.save(locked);
            // R16-MA-175 家族：contactPhone/alertContactName/Phone 清空后 updateById 跳 null ⇒ 旧值残留。
            if (locked.getContactPhone() == null || locked.getAlertContactName() == null
                    || locked.getAlertContactPhone() == null) {
                merchantRepository.update(null, Wrappers.<Merchant>lambdaUpdate()
                        .eq(Merchant::getMerchantId, locked.getMerchantId())
                        .set(locked.getContactPhone() == null, Merchant::getContactPhone, null)
                        .set(locked.getAlertContactName() == null, Merchant::getAlertContactName, null)
                        .set(locked.getAlertContactPhone() == null, Merchant::getAlertContactPhone, null));
            }
        }
        auditService.appendLog(userId, "MERCHANT_PROFILE_UPDATE", "MERCHANT",
                targetId != null && !targetId.isEmpty() ? targetId : String.join(",", allowed),
                "profile updated");
        Map<String, Long> deviceCounts = deviceRepository.findByMerchantIdIn(allowed).stream()
                .collect(Collectors.groupingBy(DeviceInfo::getMerchantId, Collectors.counting()));
        return merchants.stream()
                .map(m -> toMerchantDto(m, deviceCounts.getOrDefault(m.getMerchantId(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public MerchantSettlementOverviewDto getSettlementOverview(Long userId) {
        return merchantFinanceService.getSettlementOverview(userId);
    }

    @Transactional(readOnly = true)
    public List<MerchantDailySettlementDto> listDailySettlements(Long userId, String fromDate, String toDate) {
        return merchantFinanceService.listDailySettlements(userId, fromDate, toDate);
    }

    @Transactional(readOnly = true)
    public List<MerchantSettlementBatchDto> listSettlementBatches(Long userId, String fromDate, String toDate) {
        return merchantFinanceService.listSettlementBatches(userId, fromDate, toDate);
    }

    @Transactional(readOnly = true)
    public List<RevenueSplitDto> getSettlementBatchDetail(Long userId, String batchNo) {
        return merchantFinanceService.getSettlementBatchDetail(userId, batchNo);
    }

    @Transactional(readOnly = true)
    public byte[] exportSettlementsCsv(Long userId, String fromDate, String toDate) {
        return merchantFinanceService.exportSettlementsCsv(userId, fromDate, toDate);
    }

    @Transactional(readOnly = true)
    public PageResult<RevenueSplitDto> listSplits(Long userId, int page, int size,
                                                 String status, String fromDate, String toDate) {
        return merchantFinanceService.listSplits(userId, page, size, status, fromDate, toDate);
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long userId, String deviceId) {
        return exportOrdersCsv(userId, deviceId, null);
    }

    /** M1：导出与列表同组织范围——merchantId 非空时按该商户设备集收窄（与 listOrders 同算式）。 */
    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long userId, String deviceId, String merchantId) {
        java.util.Collection<String> restrictDeviceIds = null;
        if (merchantId != null && !merchantId.isBlank()) {
            restrictDeviceIds = deviceRepository.findByMerchantIdIn(java.util.List.of(merchantId.trim()))
                    .stream()
                    .map(DeviceInfo::getDeviceId)
                    .collect(Collectors.toSet());
        }
        return merchantFinanceService.exportOrdersCsv(userId, deviceId, restrictDeviceIds);
    }

    @Transactional(readOnly = true)
    public byte[] exportSplitsCsv(Long userId, String status, String fromDate, String toDate) {
        return merchantFinanceService.exportSplitsCsv(userId, status, fromDate, toDate);
    }

    @Transactional(readOnly = true)
    public byte[] exportSplitsCsv(Long userId, String status, String fromDate, String toDate,
                                  String merchantId) {
        return merchantFinanceService.exportSplitsCsv(userId, status, fromDate, toDate, merchantId);
    }

    @Transactional(readOnly = true)
    public byte[] exportDeviceReportsCsv(Long userId) {
        return devicePortalService.exportDeviceReportsCsv(userId);
    }

    @Transactional(readOnly = true)
    public byte[] exportDeviceReportsCsv(Long userId, String merchantId) {
        return devicePortalService.exportDeviceReportsCsv(userId, merchantId);
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentTaskDto> listReplenishmentTasks(Long userId, String status, String deviceId) {
        return inventoryPortalService.listReplenishmentTasks(userId, status, deviceId);
    }

    public List<ReplenishmentTaskDto> listReplenishmentTasks(Long userId, String status, String deviceId,
                                                              int page, int size) {
        return inventoryPortalService.listReplenishmentTasks(userId, status, deviceId, page, size);
    }

    /** 首页「备货清单」（CB-072/CB-073）：按柜机分模块 + 组内 SKU 聚合 + 件装数换算 + 分仓库存提示。 */
    @Transactional(readOnly = true)
    public List<com.aicabinet.common.dto.MerchantPrepGroupDto> replenishmentPrepList(Long userId) {
        return inventoryPortalService.replenishmentPrepList(userId);
    }

    /** C-01 临时补货预检：柜机所属分仓 × 在架 SKU 的 FEFO 可领数量（详见库存门户服务）。 */
    @Transactional(readOnly = true)
    public List<com.aicabinet.common.dto.MerchantWarehouseStockDto> replenishmentWarehouseStock(
            Long userId, String deviceId) {
        return inventoryPortalService.replenishmentWarehouseStock(userId, deviceId);
    }

    /** 商户「缺货巡柜」聚合（货道级统一口径，2026-10-15）。 */
    @Transactional(readOnly = true)
    public List<com.aicabinet.common.dto.MerchantShortageSummaryDto> listShortageSummary(Long userId) {
        return inventoryPortalService.listShortageSummary(userId);
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentTaskLineDto> getReplenishmentTaskLines(Long userId, Long taskId) {
        return inventoryPortalService.getReplenishmentTaskLines(userId, taskId);
    }

    @Transactional(readOnly = true)
    public List<MerchantUserDto> listTeamUsers(Long userId) {
        return teamAdminService.listTeamUsers(userId);
    }

    @Transactional(readOnly = true)
    public List<MerchantTeamRoleDto> listTeamRoles(Long userId) {
        return teamAdminService.listTeamRoles(userId);
    }

    @Transactional
    public MerchantUserDto updateTeamUser(Long operatorId, Long targetUserId, UpdateMerchantUserRequest request) {
        return teamAdminService.updateTeamUser(operatorId, targetUserId, request);
    }

    @Transactional
    public MerchantUserDto disableTeamUser(Long operatorId, Long targetUserId) {
        return teamAdminService.disableTeamUser(operatorId, targetUserId);
    }

    @Transactional
    public MerchantUserDto enableTeamUser(Long operatorId, Long targetUserId) {
        return teamAdminService.enableTeamUser(operatorId, targetUserId);
    }

    @Transactional
    public MerchantUserDto resetTeamUserPassword(Long operatorId, Long targetUserId,
                                                 ResetMerchantUserPasswordRequest request) {
        return teamAdminService.resetTeamUserPassword(operatorId, targetUserId, request);
    }

    @Transactional
    public MerchantUserDto createTeamUser(Long userId, CreateMerchantUserRequest request) {
        return teamAdminService.createTeamUser(userId, request);
    }

    /** V605 owner 转让（管理员转给同商户在职成员，转让者降为店员，双方会话作废）。 */
    @Transactional
    public MerchantUserDto transferOwnership(Long operatorId, Long targetUserId) {
        return teamAdminService.transferOwnership(operatorId, targetUserId);
    }

    private MerchantDto toMerchantDto(Merchant m, long deviceCount) {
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
                m.getContactName()
        );
    }

    private MerchantDisputeSummaryDto toMerchantDisputeSummary(DisputeTicket ticket) {
        ShoppingSession session = sessionRepository.findById(ticket.getSessionId()).orElse(null);
        String deviceId = session != null ? session.getDeviceId() : null;
        String orderId = session != null ? session.getOrderId() : null;
        Integer billedAmountCents = orderRepository.findBySessionId(ticket.getSessionId())
                .map(disputeService::resolveBilledAmountCents)
                .orElse(null);
        Integer refundedAmountCents = orderRepository.findBySessionId(ticket.getSessionId())
                .map(disputeService::resolveRefundedAmountCents)
                .orElse(null);
        Integer claimedAmountCents = disputeService.resolveClaimedAmountCents(ticket);
        Instant now = Instant.now();
        boolean slaOverdue = "OPEN".equals(ticket.getStatus())
                && ticket.getSlaDueAt() != null
                && !ticket.getSlaDueAt().isAfter(now);
        Long slaHoursRemaining = null;
        if ("OPEN".equals(ticket.getStatus()) && ticket.getSlaDueAt() != null && !slaOverdue) {
            slaHoursRemaining = ChronoUnit.HOURS.between(now, ticket.getSlaDueAt());
        }
        return new MerchantDisputeSummaryDto(
                ticket.getTicketId(), ticket.getSessionId(), deviceId, ticket.getReason(),
                ticket.getStatus(), ticket.getCreatedAt(), ticket.getResolvedAt(),
                orderId, billedAmountCents,
                ticket.getSlaDueAt(), slaOverdue, slaHoursRemaining,
                ticket.getCategory(),
                refundedAmountCents,
                session != null ? session.getDeviceName() : null,
                claimedAmountCents,
                sessionHasPlayableVideo(session)
        );
    }

    /** 列表「有录像」判据：边缘链路对象真实存在，或将邑台账该订单有非空分片地址。 */
    private boolean sessionHasPlayableVideo(ShoppingSession session) {
        if (session == null) {
            return false;
        }
        String uri = session.getVideoUri();
        if (uri != null && !uri.isBlank() && minioVideoService != null
                && minioVideoService.objectExists(uri)) {
            return true;
        }
        // 将邑柜机不写 shopping_session.video_uri（CB-030）：改判 jiangyi_order_video 台账。
        // 只读库内 video_urls 是否非空，不做预签名（列表页不能有网络往返）。
        return jiangyiOrderVideoService.findByOrderNo(session.getSessionId()).stream()
                .anyMatch(r -> r.getVideoUrls() != null && !r.getVideoUrls().isBlank());
    }

    private String sessionDeviceId(String sessionId) {
        return sessionRepository.findById(sessionId).map(ShoppingSession::getDeviceId).orElse(null);
    }

    private static boolean inDeviceScope(Set<String> allowed, String deviceId) {
        if (deviceId == null) return false;
        return allowed == null || allowed.contains(deviceId);
    }

    private static String blankToNull(String s) {
        if (s == null || s.isBlank()) return null;
        return s.trim();
    }

    private static String csv(String value) {
        // S3/审计 P1-7：统一走 CsvCells——补 \t\r 前缀覆盖
        return com.aicabinet.trade.support.CsvCells.escape(value);
    }

    static String merchantProfileLockKey(long userId) {
        return "merchant:portal:profile:" + userId;
    }

    static String merchantTeamPhoneLockKey(String phone) {
        return MerchantTeamAdminService.merchantTeamPhoneLockKey(phone);
    }

    private <T> T runWithMerchantProfileLock(long userId, Supplier<T> action) {
        return runWithLock(merchantProfileLockKey(userId), "商户资料处理中，请稍后重试", action);
    }

    private <T> T runWithLock(String lockKey, String busyMessage, Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, busyMessage);
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    /** 将邑绑定态（开门柜判据），旧采集链退场后仅读绑定，见 MerchantDevicePortalService。 */
    public MerchantGatherStatusDto jiangyiBindingStatus(Long userId, String deviceId) {
        return devicePortalService.jiangyiBindingStatus(userId, deviceId);
    }

    /** M9：将邑采集归属门委托（须有 FIELD 范围内的将邑柜）。 */
    public void requireJiangyiCaptureAccess(Long userId) {
        devicePortalService.requireJiangyiCaptureAccess(userId);
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.*;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.AliyunCategoryMapping;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.domain.WarehouseInTransit;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.support.ApiMessages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@SuppressWarnings("java:S6539")
public class AdminDashboardService {
    /** 工作台「待支付」与订单页 overdue=1 对齐：超过该分钟仍 PENDING 计入。 */
    public static final int UNPAID_OPS_OVERDUE_MINUTES = OpsSessionOrderQueryService.UNPAID_OPS_OVERDUE_MINUTES;

    private final DeviceInfoMapper deviceRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final CabinetOrderLineMapper orderLineRepository;
    private final DisputeTicketMapper disputeRepository;
    private final SettlementService settlementService;
    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final AdminAuditService auditService;
    private final AdminAuditLogMapper auditLogRepository;
    private final PermissionService permissionService;
    private final PaymentService paymentService;
    private final RechargeOrderMapper rechargeOrderRepository;
    private final SlaMetricsService slaMetricsService;
    private final MerchantMapper merchantRepository;
    private final MerchantScopeService merchantScopeService;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final OrderRevenueSplitMapper splitRepository;
    private final DisputeSlaService disputeSlaService;
    private final InventoryLotService inventoryLotService;
    private final DeviceSlotService deviceSlotService;
    private final ReplenishmentTaskMapper replenishmentTaskRepository;
    private final PaymentReconciliationMapper reconciliationRepository;
    private final WarehouseInTransitMapper inTransitRepository;
    private final BalanceLedgerService balanceLedgerService;
    private final RefundPolicyService refundPolicyService;
    private final OpsExceptionMapper exceptionRepository;
    private final FileAttachmentService fileAttachmentService;
    private final MemberMapper memberRepository;
    private final UserBlacklistMapper blacklistRepository;
    private final DistributedLockService distributedLockService;
    private final AliyunCategoryMappingMapper aliyunCategoryMappingRepository;
    private final DeviceIdService deviceIdService;
    private final DeviceIdRenameService deviceIdRenameService;
    private final OpsAnalyticsQueryService analyticsQueryService;
    private final OpsAuditQueryService auditQueryService;
    private final OpsDeviceAdminService deviceAdminService;
    private final OpsCatalogAdminService catalogAdminService;
    private final OpsSessionOrderQueryService sessionOrderQueryService;
    private final OpsWorkbenchQueryService workbenchQueryService;
    private final OpsMemberFinanceAdminService memberFinanceAdminService;
    private final SkuSceneLimitService skuSceneLimitService;
    /** 2026-12-23 混合模式：后台正向调库走盘盈调整单 + 审批。 */
    private final InventoryAdjustmentService inventoryAdjustmentService;

    public AdminDashboardService(DeviceInfoMapper deviceRepository,
                                 ShoppingSessionMapper sessionRepository,
                                 CabinetOrderMapper orderRepository,
                                 CabinetOrderLineMapper orderLineRepository,
                                 DisputeTicketMapper disputeRepository,
                                 SettlementService settlementService,
                                 UserInfoMapper userInfoRepository,
                                 UserAccountMapper userAccountRepository,
                                 SkuCatalogMapper skuCatalogRepository,
                                 AdminAuditService auditService,
                                 AdminAuditLogMapper auditLogRepository,
                                 PermissionService permissionService,
                                 PaymentService paymentService,
                                 RechargeOrderMapper rechargeOrderRepository,
                                 SlaMetricsService slaMetricsService,
                                 MerchantMapper merchantRepository,
                                 MerchantScopeService merchantScopeService,
                                 DeviceSkuInventoryMapper inventoryRepository,
                                 OrderRevenueSplitMapper splitRepository,
                                 DisputeSlaService disputeSlaService,
                                 InventoryLotService inventoryLotService,
                                 DeviceSlotService deviceSlotService,
                                 ReplenishmentTaskMapper replenishmentTaskRepository,
                                 PaymentReconciliationMapper reconciliationRepository,
                                 WarehouseInTransitMapper inTransitRepository,
                                 BalanceLedgerService balanceLedgerService,
                                 RefundPolicyService refundPolicyService,
                                 OpsExceptionMapper exceptionRepository,
                                 FileAttachmentService fileAttachmentService,
                                 MemberMapper memberRepository,
                                 UserBlacklistMapper blacklistRepository,
                                 DistributedLockService distributedLockService,
                                 AliyunCategoryMappingMapper aliyunCategoryMappingRepository,
                                 DeviceIdService deviceIdService,
                                 DeviceIdRenameService deviceIdRenameService,
                                 OpsAnalyticsQueryService analyticsQueryService,
                                 OpsAuditQueryService auditQueryService,
                                 OpsDeviceAdminService deviceAdminService,
                                 OpsCatalogAdminService catalogAdminService,
                                 OpsSessionOrderQueryService sessionOrderQueryService,
                                 OpsWorkbenchQueryService workbenchQueryService,
                                 OpsMemberFinanceAdminService memberFinanceAdminService,
                                 SkuSceneLimitService skuSceneLimitService,
                                 InventoryAdjustmentService inventoryAdjustmentService) {
        this.deviceRepository = deviceRepository;
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.orderLineRepository = orderLineRepository;
        this.disputeRepository = disputeRepository;
        this.settlementService = settlementService;
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.auditService = auditService;
        this.auditLogRepository = auditLogRepository;
        this.permissionService = permissionService;
        this.paymentService = paymentService;
        this.rechargeOrderRepository = rechargeOrderRepository;
        this.slaMetricsService = slaMetricsService;
        this.merchantRepository = merchantRepository;
        this.merchantScopeService = merchantScopeService;
        this.inventoryRepository = inventoryRepository;
        this.splitRepository = splitRepository;
        this.disputeSlaService = disputeSlaService;
        this.inventoryLotService = inventoryLotService;
        this.deviceSlotService = deviceSlotService;
        this.replenishmentTaskRepository = replenishmentTaskRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.inTransitRepository = inTransitRepository;
        this.balanceLedgerService = balanceLedgerService;
        this.refundPolicyService = refundPolicyService;
        this.exceptionRepository = exceptionRepository;
        this.fileAttachmentService = fileAttachmentService;
        this.memberRepository = memberRepository;
        this.blacklistRepository = blacklistRepository;
        this.distributedLockService = distributedLockService;
        this.aliyunCategoryMappingRepository = aliyunCategoryMappingRepository;
        this.deviceIdService = deviceIdService;
        this.deviceIdRenameService = deviceIdRenameService;
        this.analyticsQueryService = analyticsQueryService;
        this.auditQueryService = auditQueryService;
        this.deviceAdminService = deviceAdminService;
        this.catalogAdminService = catalogAdminService;
        this.sessionOrderQueryService = sessionOrderQueryService;
        this.workbenchQueryService = workbenchQueryService;
        this.memberFinanceAdminService = memberFinanceAdminService;
        this.skuSceneLimitService = skuSceneLimitService;
        this.inventoryAdjustmentService = inventoryAdjustmentService;
    }

    @Transactional(readOnly = true)
    public List<DeviceRefDto> listDeviceRefs(Long operatorId) {
        return deviceAdminService.listDeviceRefs(operatorId);
    }

    @Transactional(readOnly = true)
    public OpsDashboardBundleDto dashboardBundle(Long operatorId) {
        return workbenchQueryService.dashboardBundle(operatorId);
    }

    public AdminStatsDto stats(Long operatorId) {
        return workbenchQueryService.stats(operatorId);
    }

    @Transactional(readOnly = true)
    public OpsWorkbenchDto workbench(Long operatorId) {
        return workbenchQueryService.workbench(operatorId);
    }

    /** 在途超时告警聚合（表征测试 / 门面兼容入口）。 */
    public static List<OpsActionItemDto> aggregateInTransitOverdueActionItems(
            List<WarehouseInTransit> overdueLines) {
        return OpsWorkbenchQueryService.aggregateInTransitOverdueActionItems(overdueLines);
    }

    public List<AdminDeviceDto> listDevices(Long operatorId) {
        return deviceAdminService.listDevices(operatorId);
    }

    @Transactional(readOnly = true)
    public AdminDeviceDto getDevice(Long operatorId, String deviceId) {
        return deviceAdminService.getDevice(operatorId, deviceId);
    }

    public PageResult<AdminDeviceDto> listDevicesPaged(Long operatorId, int page, int size,
                                                         String q, String online) {
        return deviceAdminService.listDevicesPaged(operatorId, page, size, q, online);
    }

    public PageResult<AdminDeviceDto> listDevicesPaged(Long operatorId, int page, int size,
                                                         String q, String online, Boolean salesLocked) {
        return deviceAdminService.listDevicesPaged(operatorId, page, size, q, online, salesLocked);
    }

    public PageResult<AdminDeviceDto> listDevicesPaged(Long operatorId, OpsDeviceAdminService.DeviceListQuery query) {
        return deviceAdminService.listDevicesPaged(operatorId, query);
    }

    public PageResult<AdminSessionDto> listSessions(Long operatorId, int page, int size,
                                                      String deviceId, SessionState state) {
        return sessionOrderQueryService.listSessions(operatorId, page, size, deviceId, state);
    }

    public PageResult<AdminSessionDto> listSessions(Long operatorId, OpsSessionOrderQueryService.SessionListQuery query) {
        return sessionOrderQueryService.listSessions(operatorId, query);
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long operatorId, int page, int size, String deviceId) {
        return sessionOrderQueryService.listOrders(operatorId, page, size, deviceId);
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(
            Long operatorId, int page, int size, String deviceId, String status) {
        return sessionOrderQueryService.listOrders(operatorId, page, size, deviceId, status);
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(
            Long operatorId, int page, int size, String deviceId, String status, boolean overdueOnly) {
        return sessionOrderQueryService.listOrders(operatorId, page, size, deviceId, status, overdueOnly);
    }

    @Transactional(readOnly = true)
    public PageResult<OrderReadModel> listOrders(Long operatorId, OpsSessionOrderQueryService.OrderListQuery query) {
        return sessionOrderQueryService.listOrders(operatorId, query);
    }

    @Transactional(readOnly = true)
    public OrderReadModel getOrder(Long operatorId, String orderId) {
        return sessionOrderQueryService.getOrder(operatorId, orderId);
    }

    @Transactional
    public AdminSessionDto cancelSession(Long operatorId, String sessionId) {
        return sessionOrderQueryService.cancelSession(operatorId, sessionId);
    }

    @Transactional(readOnly = true)
    public List<com.aicabinet.common.dto.DeviceMapPointDto> listDeviceMapPoints(
            Long operatorId, String lifecycleStatus, String routeCode, String online) {
        return deviceAdminService.listDeviceMapPoints(operatorId, lifecycleStatus, routeCode, online);
    }

    public PageResult<AdminDeviceReportDto> deviceReports(
            Long operatorId,
            int page,
            int size,
            String keyword,
            String online,
            String deviceId) {
        return deviceAdminService.deviceReports(operatorId, page, size, keyword, online, deviceId);
    }

    public PageResult<AdminDeviceReportDto> deviceReports(
            Long operatorId,
            int page,
            int size,
            String keyword,
            String online,
            String deviceId,
            String sortDir) {
        return deviceAdminService.deviceReports(operatorId, page, size, keyword, online, deviceId, sortDir);
    }

    /** CB-018①：柜机×日营收序列（设备报表趋势图数据源）。 */
    public List<com.aicabinet.common.dto.AdminDeviceDailyRevenueDto> deviceDailyRevenue(
            Long operatorId, String deviceId, int days) {
        return deviceAdminService.deviceDailyRevenue(operatorId, deviceId, days);
    }


    public PageResult<AdminAuditLogDto> listAuditLogs(Long operatorId, int page, int size, boolean logIdAsc) {
        return auditQueryService.listAuditLogs(operatorId, page, size, logIdAsc);
    }

    public PageResult<AdminAuditLogDto> listAuditLogs(
            Long operatorId,
            int page,
            int size,
            boolean logIdAsc,
            String action,
            String targetType,
            boolean mineOnly) {
        return auditQueryService.listAuditLogs(operatorId, page, size, logIdAsc, action, targetType, mineOnly);
    }

    public PageResult<AdminAuditLogDto> listAuditLogs(
            Long operatorId,
            int page,
            int size,
            boolean logIdAsc,
            String action,
            String targetType,
            boolean mineOnly,
            Long operatorFilterId,
            String keyword,
            Instant from,
            Instant to) {
        return auditQueryService.listAuditLogs(operatorId, page, size, logIdAsc, action, targetType,
                mineOnly, operatorFilterId, keyword, from, to);
    }

    public List<AdminAuditLogDto> listRecentAuditLogs(Long operatorId, int size, boolean mineOnly) {
        return auditQueryService.listRecentAuditLogs(operatorId, size, mineOnly);
    }

    /** CB-021④ 敏感操作汇总报表（近 N 天按 action 聚合）。 */
    public List<AdminAuditSensitiveSummaryDto> sensitiveAuditSummary(Long operatorId, int days) {
        return auditQueryService.sensitiveSummary(operatorId, days);
    }

    public PageResult<AdminUserDto> listUsers(Long operatorId, int page, int size, Long userId,
                                              String phone, String name, String role, Boolean verified) {
        return memberFinanceAdminService.listUsers(operatorId, page, size, userId, phone, name, role, verified);
    }

    public List<SkuCatalogDto> listSkus(Long operatorId) {
        return catalogAdminService.listSkus(operatorId);
    }

    @Transactional(readOnly = true)
    public List<SkuCatalogDto> listSkus(Long operatorId, String q, String status, String category) {
        return catalogAdminService.listSkus(operatorId, q, status, category);
    }

    @Transactional(readOnly = true)
    public PageResult<SkuCatalogDto> listSkusPage(
            Long operatorId, String q, String status, String category, String categoryLabel,
            String operationScope, int page, int size, String sortDir) {
        return catalogAdminService.listSkusPage(
                operatorId, q, status, category, categoryLabel, operationScope, page, size, sortDir);
    }

    @Transactional
    public SkuCatalogDto createSku(Long operatorId, UpsertSkuRequest request) {
        return catalogAdminService.createSku(operatorId, request);
    }

    @Transactional
    public SkuCatalogDto updateSku(Long operatorId, String skuId, UpsertSkuRequest request) {
        return catalogAdminService.updateSku(operatorId, skuId, request);
    }

    @Transactional
    public int recallSku(Long operatorId, String skuId, String reason) {
        return catalogAdminService.recallSku(operatorId, skuId, reason);
    }

    @Transactional
    public AdminDeviceDto createDevice(Long operatorId, UpsertDeviceRequest request) {
        return deviceAdminService.createDevice(operatorId, request);
    }

    @Transactional
    public AdminDeviceDto resetHardwareBinding(Long operatorId, String deviceId) {
        return deviceAdminService.resetHardwareBinding(operatorId, deviceId);
    }

    @Transactional
    public AdminDeviceDto regenerateDeviceId(Long operatorId, String oldDeviceId) {
        return deviceAdminService.regenerateDeviceId(operatorId, oldDeviceId);
    }

    @Transactional
    public AdminDeviceDto updateDevice(Long operatorId, String deviceId, UpdateDeviceRequest request) {
        return deviceAdminService.updateDevice(operatorId, deviceId, request);
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long operatorId, String deviceId) {
        return sessionOrderQueryService.exportOrdersCsv(operatorId, deviceId);
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long operatorId, String deviceId, String status, String mode) {
        return sessionOrderQueryService.exportOrdersCsv(operatorId, deviceId, status, mode);
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersCsv(Long operatorId, OpsSessionOrderQueryService.OrderExportQuery query) {
        return sessionOrderQueryService.exportOrdersCsv(operatorId, query);
    }

    public byte[] exportSessionsCsv(Long operatorId, String deviceId, SessionState state) {
        return sessionOrderQueryService.exportSessionsCsv(operatorId, deviceId, state);
    }

    public byte[] exportSessionsCsv(Long operatorId, OpsSessionOrderQueryService.SessionExportQuery query) {
        return sessionOrderQueryService.exportSessionsCsv(operatorId, query);
    }

    public AdminTrendDto orderTrend(Long operatorId) {
        return analyticsQueryService.orderTrend(operatorId);
    }

    public AdminTrendDto orderTrend(Long operatorId, int days) {
        return analyticsQueryService.orderTrend(operatorId, days);
    }

    public AdminChannelBreakdownDto channelBreakdown(Long operatorId, int days) {
        return analyticsQueryService.channelBreakdown(operatorId, days);
    }

    public AdminOpsTrendDto opsTrend(Long operatorId) {
        return analyticsQueryService.opsTrend(operatorId);
    }

    public AdminOpsTrendDto opsTrend(Long operatorId, int days) {
        return analyticsQueryService.opsTrend(operatorId, days);
    }

    @Transactional
    public AdminUserDto adjustBalance(Long operatorId, Long userId, AdjustBalanceRequest request) {
        return memberFinanceAdminService.adjustBalance(operatorId, userId, request);
    }

    /** 消费者余额锁 key（门面兼容入口）。 */
    public static String userBalanceLockKey(long userId) {
        return OpsMemberFinanceAdminService.userBalanceLockKey(userId);
    }

    @Transactional
    public AdminUserDto setUserVerified(Long operatorId, Long userId, VerifyUserRequest request) {
        return memberFinanceAdminService.setUserVerified(operatorId, userId, request);
    }

    @Transactional(readOnly = true)
    public PageResult<RechargeOrderDto> listRecharges(Long operatorId, int page, int size,
                                                      String status, Long userId) {
        return memberFinanceAdminService.listRecharges(operatorId, page, size, status, userId);
    }

    public PageResult<RechargeOrderDto> listRecharges(Long operatorId, int page, int size,
                                                      String status, Long userId, String keyword) {
        return memberFinanceAdminService.listRecharges(operatorId, page, size, status, userId, keyword);
    }

    // 无 @Transactional：渠道退款 HTTP 必须在事务外（见 OpsMemberFinanceAdminService.refundRecharge）
    public RechargeOrderDto refundRecharge(Long operatorId, String orderId, String reason) {
        return memberFinanceAdminService.refundRecharge(operatorId, orderId, reason);
    }

    /**
     * CB-051：开门柜按商品管理库存——SKU 级 upsert（柜×商品行，无则建、有则只改传入字段）。
     * 开门视觉柜无实体货道，运营侧库存口径以 device_sku_inventory 为准；
     * slot 记账仅保留给补货分配/盘点的后端语义。
     */
    @Transactional
    public DeviceInventoryDto upsertDeviceSkuInventory(Long operatorId, String deviceId,
                                                       UpsertDeviceSkuInventoryRequest body) {
        // 数据范围与 removeDeviceSkuInventory 同口径：此前编辑缺范围闸，
        // 域受限运营可改任意商户柜机的库存/容量。
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        body.validate(); 
        DeviceInfo device = deviceRepository.selectById(deviceId);
        if (device == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "柜机不存在");
        }
        if (skuCatalogRepository.selectById(body.skuId()) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "商品不存在：" + body.skuId());
        }
        // 编辑容量须受商品在该投放场景的限额约束（此前绕过了场景限额——2026-10-22 用户反馈：
        // 限额 4 配置后编辑容量仍可填 12/8）。未配置该场景条目 = 不限制。
        if (body.capacity() != null) {
            skuSceneLimitService.assertCapacityWithinSceneLimit(
                    device.getSceneType(), body.skuId(), body.capacity());
        }
        // 复合主键实体无 @TableId，selectById/updateById 不可用（Invalid bound statement）——走 wrapper
        // CONCURRENCY: 正向盘盈只落调整单（审批侧条件终态写入），负向走盘亏治理（设备批次锁 + 审批/报损台账）；
        // 库存行按 device+sku 定位后由账本同步回写，不直改数量。
        // 2026-12-23 混合模式：正向差额/负向差额/持平的统一判定收敛到 applyManualTargetQuantity（m-1），
        // 后台手工调库不再各自实现一份。
        // 2026-12-31 盘点闭环补充：运营纠错调账——数量变化必填原因；调减必须显式责任方并落库
        // （此前前端透传 responsibleParty 被服务端丢弃、统一硬编码 UNDETERMINED）。
        String adjustReason = body.reason() == null ? null : body.reason().trim();
        String adjustParty = null;
        if (body.quantity() != null) {
            int currentQty = inventoryLotService.hasLotForSku(deviceId, body.skuId())
                    ? inventoryLotService.sellableQuantity(deviceId, body.skuId())
                    : inventoryRepository.findById(
                            new com.aicabinet.trade.domain.DeviceSkuInventoryId(deviceId, body.skuId()))
                            .map(DeviceSkuInventory::getQuantity).orElse(0);
            if (body.quantity() != currentQty) {
                if (adjustReason == null || adjustReason.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "运营纠错调账必须填写原因（说明为何修正库存）");
                }
                if (body.quantity() < currentQty) {
                    adjustParty = InventoryAdjustmentService.requireResponsibleParty(
                            body.responsibleParty());
                }
            }
        }
        InventoryAdjustmentService.ManualTargetResult target =
                InventoryAdjustmentService.applyManualTargetQuantity(
                        deviceId, body.skuId(), body.quantity(),
                        InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY, operatorId,
                        "ADMIN-INV-ADJ-", inventoryAdjustmentService, inventoryLotService, inventoryRepository,
                        adjustParty, adjustReason);
        DeviceSkuInventory inv = target.inventory();
        String pendingApprovalDocNo = target.pendingApprovalDocNo();
        boolean isNew = inv == null;
        if (isNew) {
            inv = new DeviceSkuInventory();
            inv.setDeviceId(deviceId);
            inv.setSkuId(body.skuId());
            inv.setQuantity(0);
            inv.setCapacity(0);
            inv.setLowThreshold(2);
        }
        if (body.capacity() != null) {
            inv.setCapacity(body.capacity());
        }
        if (body.lowThreshold() != null) {
            inv.setLowThreshold(body.lowThreshold());
        }
        inv.setUpdatedAt(Instant.now());
        if (isNew) {
            inventoryRepository.insert(inv);
        } else {
            // 2026-12-23 审查：只更新容量/阈值/时间元数据，绝不用旧快照回写 quantity/version——
            // 正向盘盈已走调整单不落库存，若此处整实体 update 会把并发销售/补货后的 quantity 盖回旧值。
            // 2026-12-24 审查 M-9：带 version CAS（WHERE version=当前读到的版本），并发变更时 0 行 ⇒ 409，
            // 与 ReplenishmentService.upsertInventory 的乐观锁口径一致，不再用旧快照覆盖元数据。
            int updatedRows = inventoryRepository.update(
                    null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<DeviceSkuInventory>()
                            .eq("device_id", deviceId)
                            .eq("sku_id", body.skuId())
                            .eq("version", inv.getVersion())
                            .set("capacity", inv.getCapacity())
                            .set("low_threshold", inv.getLowThreshold())
                            .set("updated_at", inv.getUpdatedAt())
                            .setSql("version = version + 1"));
            if (updatedRows == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "库存已被并发修改，请刷新后重试");
            }
            inv.setVersion(inv.getVersion() + 1);
        }
        auditService.appendLog(operatorId, isNew ? "DEVICE_SKU_INVENTORY_CREATE" : "DEVICE_SKU_INVENTORY_UPDATE",
                "DEVICE", deviceId, "skuId=" + body.skuId() + ",qty=" + inv.getQuantity()
                        + ",cap=" + inv.getCapacity() + ",low=" + inv.getLowThreshold()
                        + (adjustReason != null && !adjustReason.isEmpty()
                                ? ",reason=" + adjustReason : "")
                        + (adjustParty != null ? ",responsibleParty=" + adjustParty : "")
                        + (pendingApprovalDocNo != null
                                ? ",pendingApprovalDocNo=" + pendingApprovalDocNo : ""));
        return new DeviceInventoryDto(deviceId, body.skuId(), inv.getQuantity(), inv.getCapacity(),
                inv.getLowThreshold(), inv.getUpdatedAt(), inv.getVersion(), inv.getLastRestockQty(),
                null, null, null, pendingApprovalDocNo != null, pendingApprovalDocNo);
    }
    /** CB-051：下架=删除柜×商品库存行（补货/盘点历史不受影响）。在柜数量或批次剩余 >0 时拒绝：
     *  直接删行会让实物货无账、批次成本悬空；须先编辑库存清零（责任方/审批）或下架回收处置。 */
    @Transactional
    public void removeDeviceSkuInventory(Long operatorId, String deviceId, String skuId) {
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        inventoryAdjustmentService.requireNoPendingGain(deviceId, skuId);
        if (deviceRepository.selectById(deviceId) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "柜机不存在");
        }
        DeviceSkuInventory inv = inventoryRepository
                .findById(new DeviceSkuInventoryId(deviceId, skuId)).orElse(null);
        int quantity = inv == null ? 0 : Math.max(0, inv.getQuantity());
        int lotRemaining = inventoryLotService.remainingLotQuantity(deviceId, skuId);
        if (quantity > 0 || lotRemaining > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该商品本柜仍有库存（账面 " + quantity + " 件、批次剩余 " + lotRemaining
                            + " 件），不能直接下架删台账；请先编辑库存清零（选责任方，超阈值走审批）"
                            + "或完成下架回收后再清除");
        }
        // 条件删除 quantity=0：检查与删除之间并发补货/销售回库时 0 行，不删有货的台账
        int removed = inventoryRepository.delete(
                Wrappers.<DeviceSkuInventory>lambdaQuery()
                        .eq(DeviceSkuInventory::getDeviceId, deviceId)
                        .eq(DeviceSkuInventory::getSkuId, skuId)
                        .eq(DeviceSkuInventory::getQuantity, 0));
        if (inv != null && removed == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "库存已被并发修改，请刷新后重试");
        }
        if (removed > 0) {
            auditService.appendLog(operatorId, "DEVICE_SKU_INVENTORY_REMOVE", "DEVICE", deviceId,
                    "skuId=" + skuId);
        }
    }
}

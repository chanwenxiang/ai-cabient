package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.AdminStatsDto;
import com.aicabinet.common.dto.OpsActionItemDto;
import com.aicabinet.common.dto.OpsDashboardBundleDto;
import com.aicabinet.common.dto.OpsWorkbenchDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.RepairTicket;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.WarehouseInTransit;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PaymentReconciliationMapper;
import com.aicabinet.trade.mapper.RepairTicketMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseInTransitMapper;
import com.aicabinet.trade.support.CustomerServicePolicy;
import com.aicabinet.trade.support.SkuDisplayNames;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运营工作台 / 看板统计（原 AdminDashboardService workbench/stats 簇）。
 * Pass 3F PR-E：从神类拆出，门面仍可委托本类。
 */
@Service
public class OpsWorkbenchQueryService {

    private static final String PERM_OPS_DASHBOARD_VIEW = "ops:dashboard:view";
    private static final String PERM_OPS_ANALYTICS_VIEW = "ops:analytics:view";
    private static final String WECHAT_FAILED = "WECHAT_FAILED";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String LEDGER_ONLY = "LEDGER_ONLY";
    private static final String IN_TRANSIT = "IN_TRANSIT";
    private static final String CRITICAL = "CRITICAL";
    private static final String STATUS_PENDING = "PENDING";
    private static final String MEDIUM = "MEDIUM";

    /** 工作台「待支付」与订单页 overdue=1 对齐：超过该分钟仍 PENDING 计入。 */
    public static final int UNPAID_OPS_OVERDUE_MINUTES = OpsSessionOrderQueryService.UNPAID_OPS_OVERDUE_MINUTES;

    private static final List<SessionState> ACTIVE_STATES = List.of(
            SessionState.CREATED, SessionState.OPENING, SessionState.SHOPPING,
            SessionState.RECOGNIZING, SessionState.WAITING_UPLOAD, SessionState.SETTLING
    );

    /** 运营侧「待分账/异常分账」口径（与商户 PENDING_SPLIT 不同，见 G1）。 */
    public static final List<String> PENDING_SPLIT_STATUSES = List.of(
            "ACCRUED", LEDGER_ONLY, CabinetConstants.ORDER_STATUS_FAILED, WECHAT_FAILED
    );
    /** 分账异常口径单源：工作台计数与分账列表 status=EXCEPTION 筛选共用，勿各写一份。 */
    public static final List<String> SPLIT_EXCEPTION_STATUSES = List.of(
            CabinetConstants.ORDER_STATUS_FAILED, WECHAT_FAILED, LEDGER_ONLY);
    private static final long STALE_SESSION_MINUTES = 30;
    private static final long IN_TRANSIT_OVERDUE_HOURS = 24;
    /** 工作台待办每类最多展示条数，避免全表加载。 */
    private static final int WORKBENCH_ITEM_CAP = 20;

    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final DeviceInfoMapper deviceRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final CabinetOrderMapper orderRepository;
    private final DisputeTicketMapper disputeRepository;
    private final DisputeSlaService disputeSlaService;
    private final SlaMetricsService slaMetricsService;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final OrderRevenueSplitMapper splitRepository;
    private final InventoryLotService inventoryLotService;
    private final ReplenishmentTaskMapper replenishmentTaskRepository;
    private final PaymentReconciliationMapper reconciliationRepository;
    private final WarehouseInTransitMapper inTransitRepository;
    private final OpsExceptionMapper exceptionRepository;
    private final OpsSessionOrderQueryService sessionOrderQueryService;
    private final SkuCatalogMapper skuCatalogRepository;

    public OpsWorkbenchQueryService(PermissionService permissionService,
                                    MerchantScopeService merchantScopeService,
                                    DeviceInfoMapper deviceRepository,
                                    ShoppingSessionMapper sessionRepository,
                                    CabinetOrderMapper orderRepository,
                                    DisputeTicketMapper disputeRepository,
                                    DisputeSlaService disputeSlaService,
                                    SlaMetricsService slaMetricsService,
                                    DeviceSkuInventoryMapper inventoryRepository,
                                    OrderRevenueSplitMapper splitRepository,
                                    InventoryLotService inventoryLotService,
                                    ReplenishmentTaskMapper replenishmentTaskRepository,
                                    PaymentReconciliationMapper reconciliationRepository,
                                    WarehouseInTransitMapper inTransitRepository,
                                    OpsExceptionMapper exceptionRepository,
                                    OpsSessionOrderQueryService sessionOrderQueryService,
                                    SkuCatalogMapper skuCatalogRepository) {
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.deviceRepository = deviceRepository;
        this.sessionRepository = sessionRepository;
        this.orderRepository = orderRepository;
        this.disputeRepository = disputeRepository;
        this.disputeSlaService = disputeSlaService;
        this.slaMetricsService = slaMetricsService;
        this.inventoryRepository = inventoryRepository;
        this.splitRepository = splitRepository;
        this.inventoryLotService = inventoryLotService;
        this.replenishmentTaskRepository = replenishmentTaskRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.inTransitRepository = inTransitRepository;
        this.exceptionRepository = exceptionRepository;
        this.sessionOrderQueryService = sessionOrderQueryService;
        this.skuCatalogRepository = skuCatalogRepository;
    }

    /** 商户维修申请计数；setter 可选注入（存量构造器/单测不变，未注入时回 null 未统计）。 */
    private RepairTicketMapper repairTicketRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRepairTicketRepository(RepairTicketMapper repairTicketRepository) {
        this.repairTicketRepository = repairTicketRepository;
    }

    @Transactional(readOnly = true)
    public OpsDashboardBundleDto dashboardBundle(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DASHBOARD_VIEW);
        AdminStatsDto stats = stats(operatorId);
        OpsWorkbenchDto wb = workbench(operatorId);
        // 第15轮：异常计数带设备范围——此前域受限账号看到全平台 OPEN 数，
        // 与同屏已下推的 stats/workbench 口径混排。
        // 口径=未关闭（OPEN+PROCESSING）：只算 OPEN 时全被领取后工作台报 0/运行正常，
        // 已领取未解决（含已超时）从待办总数里消失。
        // 无异常中心权限不下发计数（回 null 未统计）：前端虽隐藏磁贴，API 直查仍会泄漏全量待办数
        Long open = permissionService.hasPermission(operatorId, "ops:exception:list")
                ? exceptionRepository.countByStatusesAndDeviceIds(
                        List.of("OPEN", "PROCESSING"),
                        merchantScopeService.allowedDeviceIds(operatorId))
                : null;
        return new OpsDashboardBundleDto(stats, wb, open);
    }

    /**
     * 7-1 口径：revenueToday/Total 为毛额 GMV（sumTotalAmount*，不过滤状态、不扣退款，
     * 见 CabinetOrderMapper.xml 文件头声明）；趋势/财务为净额。前端展示必须标毛/净，
     * 不得拿本 KPI 与净额趋势对平，也不得把毛额复制成对账口径。
     */
    public AdminStatsDto stats(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_DASHBOARD_VIEW, PERM_OPS_ANALYTICS_VIEW);
        // 第14轮：自然日窗口统一 MetricsDictionary.ZONE（Asia/Shanghai），
        // 禁 systemDefault——服务器 TZ=UTC 时「今日」会整体偏 8 小时，与趋势/财务对不上。
        Instant todayStart = LocalDate.now(com.aicabinet.trade.service.support.MetricsDictionary.ZONE)
                .atStartOfDay(com.aicabinet.trade.service.support.MetricsDictionary.ZONE).toInstant();
        Instant since24h = Instant.now().minus(24, ChronoUnit.HOURS);
        Set<String> scopedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return emptyStats();
        }
        if (scopedDevices == null) {
            return globalStats(todayStart, since24h, operatorId);
        }
        List<DeviceInfo> devices = merchantScopeService.allowedDevices(operatorId).stream()
                .filter(OpsWorkbenchQueryService::isDeployedDevice)
                .toList();
        long deviceTotal = devices.size();
        long deviceOnline = devices.stream()
                .filter(d -> CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(d.getOnlineStatus()))
                .count();
        long completed24h = sessionRepository.countByDeviceIdInAndStateAndUpdatedAtAfter(
                scopedDevices, SessionState.COMPLETED, since24h);
        long disputed24h = sessionRepository.countByDeviceIdInAndStateAndUpdatedAtAfter(
                scopedDevices, SessionState.DISPUTED, since24h);
        long closed24h = completed24h + disputed24h;
        Double recognitionAutoRate = closed24h > 0 ? (double) completed24h / closed24h : null;
        Double disputeRate = closed24h > 0 ? (double) disputed24h / closed24h : null;
        var slaRealtime = slaMetricsService.realtimeMetrics(operatorId);
        long sessionActive = sessionRepository.countByDeviceIdInAndStateIn(scopedDevices, ACTIVE_STATES);
        long deviceOccupied = countOccupiedDevices(scopedDevices);
        return new AdminStatsDto(
                deviceTotal,
                deviceOnline,
                sessionActive,
                deviceOccupied,
                sessionRepository.countByDeviceIdInAndCreatedAtAfter(scopedDevices, todayStart),
                orderRepository.countByDeviceIdInAndCreatedAtAfter(scopedDevices, todayStart),
                orderRepository.sumTotalAmountByDeviceIdInSince(scopedDevices, todayStart),
                orderRepository.countByDeviceIdIn(scopedDevices),
                orderRepository.sumTotalAmountByDeviceIdIn(scopedDevices),
                disputeRepository.countOpenByDeviceIds(scopedDevices),
                // 第15轮：补齐第14轮残留——SLA 超时/临期与临期/过期/下架计数此前无范围版，
                // 域受限分支混入全平台数；现走范围下推计数，与同卡其余 KPI 同口径。
                disputeSlaService.countOverdue(scopedDevices),
                disputeSlaService.countNearSla(scopedDevices),
                slaRealtime.doorSuccessRate24h(),
                disputeRate,
                recognitionAutoRate,
                countLowStock(scopedDevices),
                splitRepository.countByStatusInAndDeviceIdIn(PENDING_SPLIT_STATUSES, scopedDevices),
                inventoryLotService.countNearExpiryLots(scopedDevices),
                inventoryLotService.countExpiredLotsWithStock(scopedDevices),
                inventoryLotService.countOpenPullOffTasks(scopedDevices)
        );
    }

    @Transactional(readOnly = true)
    public OpsWorkbenchDto workbench(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DASHBOARD_VIEW);
        Set<String> scopedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            // 空范围（一台柜都看不见）直接回零待办：与 stats() 同守卫。旧写法继续往下走，
            // countLowStockByDeviceIds 等 XML 的 IN () 会拼出语法错误整页 500，
            // 其余计数则靠各 mapper 各自的空集守卫勉强归零——守卫必须收在入口一处。
            return emptyWorkbench(operatorId);
        }
        List<OpsActionItemDto> items = new java.util.ArrayList<>();
        collectDisputeActionItems(scopedDevices, items);
        collectOfflineDeviceItems(scopedDevices, items);
        collectLowStockItems(scopedDevices, items);
        collectReplenishmentActionItems(scopedDevices, items);
        collectStaleSessionItems(scopedDevices, items);
        collectReconMismatchItems(scopedDevices, items);
        collectSplitExceptionItems(scopedDevices, items);
        collectInTransitOverdueItems(scopedDevices, items);

        items.sort(java.util.Comparator
                .comparingInt((OpsActionItemDto item) -> severityRank(item.severity()))
                .thenComparing(item -> item.dueAt() != null ? item.dueAt() : Instant.MAX));

        return buildWorkbenchDto(operatorId, scopedDevices, items);
    }

    // 以下 collect* / count* 为包内可见：供同包测试直接验「设备范围是否下推」，
    // 不必构造整条 workbench（同 collectLowStockItems 先例）。
    void collectDisputeActionItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        // 设备范围下推进 SQL（与 countOpenDisputes 同一判据）。旧写法「取 CAP(20) 条 OPEN 再
        // filter(session→device)」的窗口全局按 createdAt 取，域受限账号的工单会被别家的挤出窗口
        // —— 面板显示「没有待办」而工单还挂着，且争议是含资金待办（B13 同族）。
        disputeRepository.findByStatusAndDeviceIdsOrderByCreatedAtDesc("OPEN", scopedDevices, WORKBENCH_ITEM_CAP)
                .forEach(d -> items.add(new OpsActionItemDto(
                        "DISPUTE",
                        disputeSeverity(d),
                        "待审核争议",
                        formatDisputeReasonText(d.getReason()),
                        d.getSessionDeviceId(),
                        d.getSessionId(),
                        d.getTicketId(),
                        null,
                        null,
                        d.getCreatedAt(),
                        d.getSlaDueAt()
                )));
    }

    void collectOfflineDeviceItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        // 「设备范围」与「投放柜口径」两维一起下推（lifecycle 判据见 mapper 注释：null 归 DEPLOYED）。
        // 旧写法只把范围留在内存过滤、lifecycle 也在内存过滤 —— 窗口会被 INBOUND/退役柜占满，
        // 真正离线的投放柜反而挤不进来，等于没修（B13 同族）。
        deviceRepository.findDeployedByDeviceIdInAndOnlineStatusNotOrderByUpdatedAtAsc(
                        scopedDevices, CabinetConstants.DEVICE_ONLINE, WORKBENCH_ITEM_CAP)
                .forEach(d -> items.add(new OpsActionItemDto(
                        "DEVICE_OFFLINE",
                        offlineSeverity(d),
                        "设备离线",
                        d.getDeviceName() != null && !d.getDeviceName().isBlank()
                                ? d.getDeviceName() : d.getDeviceId(),
                        d.getDeviceId(),
                        null,
                        null,
                        null,
                        null,
                        d.getUpdatedAt(),
                        null
                )));
    }

    // 包内可见：供同包测试直接验证低库存口径（台账阈值；与商户端 MerchantWorkbenchQueryService 同规则）
    void collectLowStockItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        // 台账口径 quantity <= low_threshold（后台阈值），与同页 lowStock 指标（countLowStock）同源。
        // 批 3b 第二十刀：货道柜分支整体退场，不再按柜型分流。
        if (scopedDevices == null) {
            // 全量账号走 LIMIT 查询（判据同 countLowStock 的 deployedDeviceOnly），
            // 勿把全表设备 ID 拼进 IN (...) 再取 500 行截断展示上限。
            collectLedgerLowStockItems(inventoryRepository.findLowStockLimit(WORKBENCH_ITEM_CAP), items);
            return;
        }
        if (scopedDevices.isEmpty()) {
            return;
        }
        collectLedgerLowStockItems(
                inventoryRepository.findLowStockByDeviceIds(new ArrayList<>(scopedDevices)), items);
    }

    private void collectLedgerLowStockItems(List<DeviceSkuInventory> rows, List<OpsActionItemDto> items) {
        // 上限按本类计数：此前用 items 总数判，争议/离线先填满 20 条时低库存明细整类消失，
        // 与上方「缺货柜/SKU」计数对不上（有数无明细）。
        int added = 0;
        if (rows.isEmpty()) {
            return;
        }
        Map<String, String> nameBySku = new LinkedHashMap<>();
        List<String> skuIds = rows.stream().map(DeviceSkuInventory::getSkuId).distinct().toList();
        for (var sku : skuCatalogRepository.findBySkuIds(skuIds)) {
            nameBySku.put(sku.getSkuId(), SkuDisplayNames.of(sku));
        }
        for (DeviceSkuInventory row : rows) {
            if (added >= WORKBENCH_ITEM_CAP) {
                return;
            }
            added++;
            String name = nameBySku.getOrDefault(row.getSkuId(), row.getSkuId());
            items.add(new OpsActionItemDto(
                    "LOW_STOCK",
                    MEDIUM,
                    "库存偏低",
                    name + " 当前 " + row.getQuantity() + " / 上限 " + row.getCapacity()
                            + "（阈值 " + row.getLowThreshold() + " 件）",
                    row.getDeviceId(),
                    null,
                    null,
                    row.getSkuId(),
                    null,
                    null,
                    null
            ));
        }
    }


    private void collectReplenishmentActionItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        // 设备范围下推进 SQL：旧写法「取 CAP(20) 条再 filter(inDeviceScope)」的窗口是全局按 createdAt 取的，
        // 域受限账号自己的任务排在窗口之外就一条都看不到（B13 同族）。
        replenishmentTaskRepository.findWorkbenchTasks(
                        ReplenishmentTaskMapper.OPEN_STATUSES, scopedDevices, WORKBENCH_ITEM_CAP)
                .forEach(t -> items.add(new OpsActionItemDto(
                        "REPLENISHMENT",
                        MEDIUM,
                        "补货任务待处理",
                        "状态：" + replenishStatusLabel(t.getStatus()),
                        t.getDeviceId(),
                        null,
                        null,
                        null,
                        t.getTaskId(),
                        t.getCreatedAt(),
                        null
                )));
    }

    private void collectStaleSessionItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        findStaleSessions(scopedDevices).forEach(s -> items.add(new OpsActionItemDto(
                "SESSION_STALE",
                staleSessionSeverity(s),
                "购物会话可能超时",
                "状态 " + s.getState(),
                s.getDeviceId(),
                s.getSessionId(),
                null,
                null,
                null,
                s.getCreatedAt(),
                // updated_at 允许为 null（超时判据里「updated_at IS NULL 且 created_at < cutoff」算超时），
                // 直接 .plus() 会 NPE —— 兜底用 createdAt，与判据同源。
                (s.getUpdatedAt() != null ? s.getUpdatedAt() : s.getCreatedAt())
                        .plus(STALE_SESSION_MINUTES, ChronoUnit.MINUTES)
        )));
    }

    // 包内可见供单测验深链字段（reconDate/channel）组装。
    void collectReconMismatchItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        // 第15轮：支付对账按渠道/日聚合、无设备归属，无法下推范围；域受限账号整段不下发
        // （同第14轮渠道充值口径），否则别家渠道差额/未匹配数直接进本域待办。
        if (scopedDevices != null) {
            return;
        }
        reconciliationRepository.findTop10ByStatusOrderByCompletedAtDesc("MISMATCH")
                .forEach(r -> items.add(new OpsActionItemDto(
                        "RECON_MISMATCH",
                        Math.abs(r.getDiffCents()) > 0 ? "HIGH" : MEDIUM,
                        "对账存在差异",
                        "日期 " + r.getReconDate() + " · 渠道 " + payChannelLabel(r.getChannel())
                                + " · 差额 ¥" + String.format("%.2f", r.getDiffCents() / 100.0)
                                + " · 未匹配 " + r.getUnmatchedCount() + " 笔",
                        null,
                        null,
                        null,
                        null,
                        null,
                        r.getCompletedAt() != null ? r.getCompletedAt() : r.getCreatedAt(),
                        null,
                        null,
                        r.getReconDate() != null ? r.getReconDate().toString() : null,
                        r.getChannel(),
                        null
                )));
    }

    void collectSplitExceptionItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        // 设备范围下推进 SQL，保留「每状态 Top-N 再按展示上限截断」的形状。
        // 旧写法 findTop20(status) 的窗口是全局最早的 20 条，域受限账号自己的失败分账排在外面
        // 就一条都不显示 —— 分账失败要主动跟进才回款，漏看比离线柜更贵（B13 同族）。
        SPLIT_EXCEPTION_STATUSES.forEach(status ->
                splitRepository.findTopNByStatusAndDeviceIdInOrderByCreatedAtAsc(status, scopedDevices, 20).stream()
                        .limit(5)
                        .forEach(s -> items.add(new OpsActionItemDto(
                                "SPLIT_EXCEPTION",
                                CabinetConstants.ORDER_STATUS_FAILED.equalsIgnoreCase(s.getStatus())
                                        || WECHAT_FAILED.equalsIgnoreCase(s.getStatus())
                                        ? "HIGH" : MEDIUM,
                                "分账待跟进",
                                "订单 " + s.getOrderId() + " · 状态 " + splitStatusLabel(s.getStatus())
                                        + (s.getFailureReason() != null && !s.getFailureReason().isBlank()
                                        ? " · 原因 " + s.getFailureReason() : ""),
                                s.getDeviceId(),
                                null,
                                null,
                                null,
                                null,
                                s.getCreatedAt(),
                                s.getSettleAfter() != null
                                        ? s.getSettleAfter().atStartOfDay(
                                                com.aicabinet.trade.service.support.MetricsDictionary.ZONE).toInstant()
                                        : null,
                                s.getOrderId(),
                                null,
                                null,
                                null
                        )))
        );
    }

    void collectInTransitOverdueItems(Set<String> scopedDevices, List<OpsActionItemDto> items) {
        Instant transitCutoff = Instant.now().minus(IN_TRANSIT_OVERDUE_HOURS, ChronoUnit.HOURS);
        // 取数上限仍是 500 **行**：下面按出库单聚合，行数≠告警条数，不能压到展示上限 20。
        List<WarehouseInTransit> overdueLines = inTransitRepository
                .findByStatusAndCreatedAtBeforeAndDeviceIdInOrderByCreatedAtAsc(
                        IN_TRANSIT, transitCutoff, scopedDevices, 500);
        items.addAll(aggregateInTransitOverdueActionItems(overdueLines));
    }

    /**
     * 将超时在途行按出库单聚合为工作台告警；无出库单号的行仍逐条保留。
     * package-visible 便于单测。
     */
    public static List<OpsActionItemDto> aggregateInTransitOverdueActionItems(List<WarehouseInTransit> overdueLines) {
        if (overdueLines == null || overdueLines.isEmpty()) {
            return List.of();
        }
        Map<Long, List<WarehouseInTransit>> byOutbound = new java.util.LinkedHashMap<>();
        List<WarehouseInTransit> orphans = new java.util.ArrayList<>();
        for (WarehouseInTransit line : overdueLines) {
            if (line.getOutboundId() == null) {
                orphans.add(line);
                continue;
            }
            byOutbound.computeIfAbsent(line.getOutboundId(), key -> new java.util.ArrayList<>()).add(line);
        }
        List<OpsActionItemDto> aggregated = new java.util.ArrayList<>();
        for (Map.Entry<Long, List<WarehouseInTransit>> entry : byOutbound.entrySet()) {
            if (aggregated.size() >= WORKBENCH_ITEM_CAP) {
                break;
            }
            List<WarehouseInTransit> lines = entry.getValue();
            WarehouseInTransit first = lines.get(0);
            Instant oldestCreated = lines.stream()
                    .map(WarehouseInTransit::getCreatedAt)
                    .filter(java.util.Objects::nonNull)
                    .min(Instant::compareTo)
                    .orElse(first.getCreatedAt());
            long skuCount = lines.stream()
                    .map(WarehouseInTransit::getSkuId)
                    .filter(sku -> sku != null && !sku.isBlank())
                    .distinct()
                    .count();
            int quantitySum = lines.stream().mapToInt(WarehouseInTransit::getQuantity).sum();
            aggregated.add(new OpsActionItemDto(
                    "IN_TRANSIT_OVERDUE",
                    "HIGH",
                    "补货未上柜超时",
                    "出库单 " + entry.getKey()
                            + " · " + skuCount + " 个 SKU"
                            + " · 共 " + quantitySum + " 件",
                    first.getDeviceId(),
                    null,
                    null,
                    null,
                    entry.getKey(),
                    oldestCreated,
                    oldestCreated != null
                            ? oldestCreated.plus(IN_TRANSIT_OVERDUE_HOURS, ChronoUnit.HOURS)
                            : null,
                    null,
                    null,
                    null,
                    entry.getKey()
            ));
        }
        for (WarehouseInTransit orphan : orphans) {
            if (aggregated.size() >= WORKBENCH_ITEM_CAP) {
                break;
            }
            aggregated.add(new OpsActionItemDto(
                    "IN_TRANSIT_OVERDUE",
                    "HIGH",
                    "补货未上柜超时",
                    "商品 " + orphan.getSkuId()
                            + " · 批次 " + orphan.getBatchNo()
                            + " · 数量 " + orphan.getQuantity(),
                    orphan.getDeviceId(),
                    null,
                    null,
                    orphan.getSkuId(),
                    orphan.getTransitId(),
                    orphan.getCreatedAt(),
                    orphan.getCreatedAt() != null
                            ? orphan.getCreatedAt().plus(IN_TRANSIT_OVERDUE_HOURS, ChronoUnit.HOURS)
                            : null
            ));
        }
        return aggregated;
    }

    long countInTransitOverdue(Set<String> scopedDevices) {
        Instant cutoff = Instant.now().minus(IN_TRANSIT_OVERDUE_HOURS, ChronoUnit.HOURS);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return 0;
        }
        // 与告警明细一致：按出库单去重（无出库单号时按在途行），设备范围下推进 SQL。
        // 旧写法取 500 行样本在内存里去重计数 —— 超时行超过 500 时数字封顶（与明细同时失真）。
        return inTransitRepository.countDistinctOutboundOverdue(IN_TRANSIT, cutoff, scopedDevices);
    }

    /**
     * 空设备范围的工作台：范围内计数真 0、对账 null（域受限未统计）；商户维修
     * 计数仍走权限口径（无维修查看权限回 null 未统计，此前写死 0L 冒充已统计）。
     */
    private OpsWorkbenchDto emptyWorkbench(Long operatorId) {
        return new OpsWorkbenchDto(0, 0, 0, 0, 0, 0, null, 0, 0, List.of(), 0, 0, 0,
                countPendingMerchantRepairRequests(operatorId, Set.of()));
    }

    /**
     * 在售/停售只认投放柜（与同页在线率、离线、缺货口径一致）：在库/退役柜未锁机
     * 不是「在售」，退役柜锁机也不是停售待办。返回 [在售, 停售]。
     */
    static long[] deployedSalesCounts(List<DeviceInfo> devices) {
        long onSale = 0;
        long locked = 0;
        for (DeviceInfo device : devices) {
            if (!isDeployedDevice(device)) {
                continue;
            }
            if (device.salesLockedEnabled()) {
                locked++;
            } else {
                onSale++;
            }
        }
        return new long[] {onSale, locked};
    }

    private OpsWorkbenchDto buildWorkbenchDto(
            Long operatorId, Set<String> scopedDevices, List<OpsActionItemDto> items) {
        List<DeviceInfo> scopedDeviceList = merchantScopeService.allowedDevices(operatorId);
        long[] salesCounts = deployedSalesCounts(scopedDeviceList);
        return new OpsWorkbenchDto(
                countOpenDisputes(scopedDevices),
                disputeSlaService.countOverdue(scopedDevices),
                countOfflineDevices(scopedDevices),
                countLowStock(scopedDevices),
                countPendingReplenishments(scopedDevices),
                countStaleSessions(scopedDevices),
                // 对账无设备归属：域受限时整段不下发，计数回 null（未统计）而非假 0——
                // 回 0 时前端 chip 被滤掉、总数不含对账却报「运行正常」，与对账页全量数对不上。
                scopedDevices == null
                        ? reconciliationRepository.countByStatus("MISMATCH") : null,
                countSplitExceptions(scopedDevices),
                countInTransitOverdue(scopedDevices),
                items.stream().limit(100).toList(),
                salesCounts[0],
                salesCounts[1],
                countOverdueUnpaidOrders(operatorId),
                countPendingMerchantRepairRequests(operatorId, scopedDevices)
        );
    }

    /**
     * 待处理商户维修申请：source=MERCHANT 且 status IN (OPEN, IN_PROGRESS)
     * （低危：此前只算 OPEN，运营一领取转 IN_PROGRESS 计数即消失冒充已处理完），
     * 设备范围下推；下钻列表须同口径带未完结状态（前端 status 筛选残留见汇报）。
     * 无维修工单查看权限（ops:repair:list / ops:device:list，与列表接口同门）回 null
     * 未统计，不泄漏全量待办数（同 dashboardBundle 异常计数口径）。
     */
    Long countPendingMerchantRepairRequests(Long operatorId, Set<String> scopedDevices) {
        if (repairTicketRepository == null
                || (!permissionService.hasPermission(operatorId, "ops:repair:list")
                        && !permissionService.hasPermission(operatorId, "ops:device:list"))) {
            return null;
        }
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return 0L;
        }
        var q = com.baomidou.mybatisplus.core.toolkit.Wrappers.<RepairTicket>lambdaQuery()
                .eq(RepairTicket::getSource, RepairTicketService.SOURCE_MERCHANT)
                .in(RepairTicket::getStatus, List.of("OPEN", "IN_PROGRESS"));
        if (scopedDevices != null) {
            q.in(RepairTicket::getDeviceId, scopedDevices);
        }
        Long count = repairTicketRepository.selectCount(q);
        return count == null ? 0L : count;
    }

    private long countOverdueUnpaidOrders(Long operatorId) {
        return sessionOrderQueryService.countOverdueUnpaidOrders(operatorId);
    }

    private AdminStatsDto globalStats(Instant todayStart, Instant since24h, Long operatorId) {
        long completed24h = sessionRepository.countByStateAndUpdatedAtAfter(SessionState.COMPLETED, since24h);
        long disputed24h = sessionRepository.countByStateAndUpdatedAtAfter(SessionState.DISPUTED, since24h);
        long closed24h = completed24h + disputed24h;
        Double recognitionAutoRate = closed24h > 0 ? (double) completed24h / closed24h : null;
        Double disputeRate = closed24h > 0 ? (double) disputed24h / closed24h : null;
        var slaRealtime = slaMetricsService.realtimeMetrics(operatorId);
        long sessionActive = sessionRepository.countByStateIn(ACTIVE_STATES);
        long deviceOccupied = countOccupiedDevices(null);
        // 在线率分子/分母仅投放柜（与离线待办 #193、库存健康默认 DEPLOYED 对齐）
        List<DeviceInfo> deployedDevices = deviceRepository.findAllOrderByDeviceIdAsc().stream()
                .filter(OpsWorkbenchQueryService::isDeployedDevice)
                .toList();
        long deviceTotal = deployedDevices.size();
        long deviceOnline = deployedDevices.stream()
                .filter(d -> CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(d.getOnlineStatus()))
                .count();
        return new AdminStatsDto(
                deviceTotal,
                deviceOnline,
                sessionActive,
                deviceOccupied,
                sessionRepository.countByCreatedAtAfter(todayStart),
                orderRepository.countByCreatedAtAfter(todayStart),
                orderRepository.sumTotalAmountSince(todayStart),
                orderRepository.count(),
                orderRepository.sumTotalAmount(),
                disputeRepository.countByStatus("OPEN"),
                disputeSlaService.countOverdue(),
                disputeSlaService.countNearSla(),
                slaRealtime.doorSuccessRate24h(),
                disputeRate,
                recognitionAutoRate,
                inventoryRepository.countLowStock(),
                splitRepository.countByStatusIn(PENDING_SPLIT_STATUSES),
                inventoryLotService.countNearExpiryLots(),
                inventoryLotService.countExpiredLotsWithStock(),
                inventoryLotService.countOpenPullOffTasks()
        );
    }

    private static AdminStatsDto emptyStats() {
        // 设备范围为空时 24h 无任何会话/开门尝试，rate 返回 null 而非伪 1.0/0.0；
        // 前端以 null 渲染为占位符「—」，避免零数据日被虚报成 100% 识别率或 0% 开门成功率。
        return new AdminStatsDto(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null, null, null, 0, 0, 0, 0, 0);
    }

    // 包内可见：供同包测试直接验证「占柜」口径（与 isRestockingNow 同源），不必走整条 getWorkbench
    long countOccupiedDevices(Set<String> scopedDevices) {
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return 0;
        }
        Set<String> occupied = new HashSet<>();
        long sessionDevices = scopedDevices == null
                ? sessionRepository.countDistinctDeviceIdByStateIn(ACTIVE_STATES)
                : sessionRepository.countDistinctDeviceIdByDeviceIdInAndStateIn(scopedDevices, ACTIVE_STATES);
        // 补货占柜：只算**已签到**的 IN_PROGRESS（判据与 isRestockingNow 同源）。
        // 出库明细生成即置 IN_PROGRESS 的行人还没到店，把它算成「占柜」会让运营看到虚高的占用数，
        // 也和「挡开门」的口径对不上（那边逐柜查的就是 isRestockingNow）。
        // 设备范围下推 + 不设窗口：旧写法「取 500 条再按范围过滤」在域受限账号下会把自己的任务挤掉（B13 同族）。
        occupied.addAll(replenishmentTaskRepository.findRestockingNowDeviceIds(scopedDevices));
        // 无法无会话设备列表精确并集时：取「会话占柜」与「补货占柜」的上界近似
        // （补货设备通常也有补货会话；若仅有任务无会话，用 max 会略低估，可接受）
        return Math.max(sessionDevices, occupied.size());
    }

    long countOpenDisputes(Set<String> scopedDevices) {
        if (scopedDevices == null) {
            return disputeRepository.countByStatus("OPEN");
        }
        if (scopedDevices.isEmpty()) {
            return 0;
        }
        // 计数也必须下推：旧写法「取 500 条 OPEN 样本再内存过滤」在 OPEN 工单超过 500 条时
        // 数字直接封顶 500 —— 面板上的数字本身是失真的，比列表少几条更误导。
        return disputeRepository.countOpenByDeviceIds(scopedDevices);
    }

    long countOfflineDevices(Set<String> scopedDevices) {
        // 与告警明细同一谓词（设备范围 + 投放柜 + 离线），全部下推；
        // 旧写法是「全表拉回内存 filter count」——行数随设备总量线性涨，且与下推后的列表判据容易走偏。
        return deviceRepository.countDeployedByDeviceIdInAndOnlineStatusNot(
                scopedDevices, CabinetConstants.DEVICE_ONLINE);
    }

    /** 运营工作台设备类待办只认投放柜（与库存健康默认 lifecycle=DEPLOYED 对齐）。 */
    static boolean isDeployedDevice(DeviceInfo device) {
        return "DEPLOYED".equals(DeviceAssetService.normalizeLifecycle(
                device == null ? null : device.getLifecycleStatus()));
    }

    private long countLowStock(Set<String> scopedDevices) {
        if (scopedDevices == null) {
            return inventoryRepository.countLowStock();
        }
        return inventoryRepository.countLowStockByDeviceIds(scopedDevices);
    }

    // 包内可见供单测；状态集与履约列表 status=OPEN 共用 ReplenishmentTaskMapper.OPEN_STATUSES 单源。
    long countPendingReplenishments(Set<String> scopedDevices) {
        List<String> statuses = ReplenishmentTaskMapper.OPEN_STATUSES;
        if (scopedDevices == null) {
            return replenishmentTaskRepository.countByStatusIn(statuses);
        }
        return replenishmentTaskRepository.countByStatusInAndDeviceIdIn(statuses, scopedDevices);
    }

    private List<ShoppingSession> findStaleSessions(Set<String> scopedDevices) {
        Instant cutoff = Instant.now().minus(STALE_SESSION_MINUTES, ChronoUnit.MINUTES);
        // 设备范围下推进 SQL，超时判据与 countStaleSessions 逐字一致（含 updated_at IS NULL 分支）。
        // 旧写法「取全局最早 CAP(20) 条再内存过滤」会把域受限账号的超时会话挤出窗口（B13 同族）。
        return sessionRepository.findByStateInAndDeviceIdInAndUpdatedAtBefore(
                ACTIVE_STATES, scopedDevices, cutoff, WORKBENCH_ITEM_CAP);
    }

    private long countStaleSessions(Set<String> scopedDevices) {
        Instant cutoff = Instant.now().minus(STALE_SESSION_MINUTES, ChronoUnit.MINUTES);
        if (scopedDevices == null) {
            return sessionRepository.countByStateInAndUpdatedAtBefore(ACTIVE_STATES, cutoff);
        }
        return sessionRepository.countByDeviceIdInAndStateInAndUpdatedAtBefore(
                scopedDevices, ACTIVE_STATES, cutoff);
    }

    private long countSplitExceptions(Set<String> scopedDevices) {
        if (scopedDevices == null) {
            return splitRepository.countByStatusIn(SPLIT_EXCEPTION_STATUSES);
        }
        return splitRepository.countByStatusInAndDeviceIdIn(SPLIT_EXCEPTION_STATUSES, scopedDevices);
    }

    private static String staleSessionSeverity(ShoppingSession session) {
        if (session.getState() == SessionState.WAITING_UPLOAD) {
            return "HIGH";
        }
        if (session.getState() == SessionState.OPENING || session.getState() == SessionState.SETTLING) {
            return "HIGH";
        }
        return MEDIUM;
    }

    // 包内可见供单测：优先级归一走 CustomerServicePolicy 单源（P0/URGENT→CRITICAL、
    // P1/HIGH→HIGH），旧写法只认 URGENT/HIGH，V625 落库的 P0/P1 全被压成 MEDIUM。
    static String disputeSeverity(DisputeTicket ticket) {
        if (ticket.getSlaDueAt() != null && !ticket.getSlaDueAt().isAfter(Instant.now())) {
            return CRITICAL;
        }
        return switch (CustomerServicePolicy.normalizePriority(ticket.getPriority())) {
            case "P0" -> CRITICAL;
            case "P1" -> "HIGH";
            default -> MEDIUM;
        };
    }

    private static String offlineSeverity(DeviceInfo device) {
        Instant updated = device.getUpdatedAt();
        return updated != null && updated.isBefore(Instant.now().minus(2, ChronoUnit.HOURS))
                ? "HIGH" : MEDIUM;
    }

    private static int severityRank(String severity) {
        return switch (String.valueOf(severity).toUpperCase()) {
            case CRITICAL -> 0;
            case "HIGH" -> 1;
            case MEDIUM -> 2;
            default -> 3;
        };
    }

    private static String formatDisputeReasonText(String reason) {
        if (reason == null || reason.isBlank()) {
            return "识别结果需人工审核";
        }
        String trimmed = reason.trim();
        if (trimmed.chars().anyMatch(c -> c >= 0x4E00 && c <= 0x9FFF)) {
            return trimmed;
        }
        String lower = trimmed.toLowerCase();
        if (lower.contains("recognition needs manual review") || lower.contains("manual review")) {
            return "识别结果需人工审核";
        }
        if (lower.contains("no items") || lower.contains("not recognized")) {
            return "未识别到商品，需人工审核";
        }
        return trimmed;
    }

    private static String replenishStatusLabel(String status) {
        if (status == null || status.isBlank()) {
            return "未知";
        }
        return switch (status.toUpperCase()) {
            case STATUS_PENDING -> "待处理";
            case STATUS_IN_PROGRESS -> "进行中";
            case "COMPLETED" -> "已完成";
            case "CANCELLED" -> "已取消";
            default -> status;
        };
    }

    private static String payChannelLabel(String channel) {
        if (channel == null || channel.isBlank()) {
            return "未知";
        }
        return switch (channel.toUpperCase()) {
            case "WECHAT" -> "微信";
            case "ALIPAY" -> "支付宝";
            case "BALANCE" -> "余额";
            case "MOCK" -> "其他";
            case "UNKNOWN" -> "未知";
            default -> channel;
        };
    }

    private static String splitStatusLabel(String status) {
        if (status == null || status.isBlank()) {
            return "未知";
        }
        return switch (status.toUpperCase()) {
            case STATUS_PENDING -> "待分账";
            case "SETTLED" -> "已分账";
            case "VOIDED", "REVERSED" -> "已冲正";
            case CabinetConstants.ORDER_STATUS_FAILED, WECHAT_FAILED -> "分账失败";
            case LEDGER_ONLY -> "仅记账";
            default -> status;
        };
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.support.SkuOnShelf;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 商户端经营分析（销售额 / 毛利 / 动销 / 畅销榜）。
 *
 * <p><b>口径声明（V620 路B 指标字典统一）：</b>本服务的 revenue/todaySales/monthSales 为
 * <b>营收净额</b>（{@link com.aicabinet.trade.service.support.MetricsDictionary}）：可计状态
 * （{@code CommissionBaseCalc.COUNTABLE_STATUSES}）订单 Σmax(冻结实付−refunded,0)，
 * 全额退款单不计、部分退款按净额计、退款按订单 created_at 归期；margin = 营收净额 − 同状态集 COGS；
 * 客单价分子=营收净额、分母=同窗口可计订单数（同源）。与 FinanceReportService / FundBillService
 * 净额对账口径同源，不再是此前行金额毛额、不对账的口径。SKU 榜单行金额仍为成交行展示口径。</p>
 */
@Service
public class MerchantAnalyticsService {
    private static final String BEST_SELLER = "BEST_SELLER";


    private static final ZoneId ZONE =
            com.aicabinet.trade.service.support.MetricsDictionary.ZONE;

    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final CabinetOrderLineMapper lineRepository;
    private final CabinetOrderMapper orderRepository;
    private final InventoryWriteOffMapper writeOffRepository;
    private final PullOffTaskMapper pullOffTaskRepository;
    private final SalesVelocityService salesVelocityService;
    private final SkuCatalogMapper skuCatalogRepository;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final DeviceSlotMapper slotRepository;
    private final InventoryLotService inventoryLotService;
    private final CompetitiveGapService competitiveGapService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final MerchantAnalyticsService self;

    public MerchantAnalyticsService(PermissionService permissionService,
                                    MerchantPortalGuard merchantPortalGuard,
                                    MerchantFeaturePackService merchantFeaturePackService,
                                    CabinetOrderLineMapper lineRepository,
                                    CabinetOrderMapper orderRepository,
                                    InventoryWriteOffMapper writeOffRepository,
                                    PullOffTaskMapper pullOffTaskRepository,
                                    SalesVelocityService salesVelocityService,
                                    SkuCatalogMapper skuCatalogRepository,
                                    DeviceSkuInventoryMapper inventoryRepository,
                                    DeviceSlotMapper slotRepository,
                                    InventoryLotService inventoryLotService,
                                    CompetitiveGapService competitiveGapService, @Lazy MerchantAnalyticsService self) {
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.lineRepository = lineRepository;
        this.orderRepository = orderRepository;
        this.writeOffRepository = writeOffRepository;
        this.pullOffTaskRepository = pullOffTaskRepository;
        this.salesVelocityService = salesVelocityService;
        this.skuCatalogRepository = skuCatalogRepository;
        this.inventoryRepository = inventoryRepository;
        this.slotRepository = slotRepository;
        this.inventoryLotService = inventoryLotService;
        this.competitiveGapService = competitiveGapService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public MerchantAnalyticsOverviewDto overview(Long userId, int days) {
        return overview(userId, days, null);
    }

    /**
     * 柜机详情 KPI 汇总（CB-050，2026-10-16）：今日销售额/今日订单量/本月销售额。
     * 销售额=成交行收入口径（与 overview 同源）；自然日/自然月按 Asia/Shanghai。
     */
    @Transactional(readOnly = true)
    public MerchantDeviceSalesSummaryDto deviceSalesSummary(Long userId, String deviceId) {
        requireAnalytics(userId);
        Set<String> deviceIds = resolveDeviceFilter(userId, deviceId);
        if (deviceIds.isEmpty()) {
            return new MerchantDeviceSalesSummaryDto(0, 0, 0);
        }
        LocalDate today = LocalDate.now(ZONE);
        Instant todayStart = today.atStartOfDay(ZONE).toInstant();
        Instant monthStart = today.withDayOfMonth(1).atStartOfDay(ZONE).toInstant();
        Instant now = Instant.now().plusSeconds(1);
        long todaySales = orderRepository.sumNetRevenue(
                deviceIds, todayStart, null, CommissionBaseCalc.COUNTABLE_STATUSES);
        long todayOrders = orderRepository.countCountable(
                deviceIds, todayStart, now, CommissionBaseCalc.COUNTABLE_STATUSES);
        long monthSales = orderRepository.sumNetRevenue(
                deviceIds, monthStart, null, CommissionBaseCalc.COUNTABLE_STATUSES);
        return new MerchantDeviceSalesSummaryDto(todaySales, todayOrders, monthSales);
    }

    @Transactional(readOnly = true)
    public MerchantAnalyticsOverviewDto overview(Long userId, int days, String deviceId) {
        requireAnalytics(userId);
        int window = clampDays(days);
        Set<String> deviceIds = resolveDeviceFilter(userId, deviceId);
        if (deviceIds.isEmpty()) {
            return emptyOverview(window);
        }
        Instant since = windowStart(window);
        Instant prevStart = LocalDate.now(ZONE).minusDays(2L * window - 1).atStartOfDay(ZONE).toInstant();

        // V620 指标字典：营收净额/COGS/客单价分子分母同源（可计状态集，退款按订单日归期）。
        long revenue = orderRepository.sumNetRevenue(
                deviceIds, since, null, CommissionBaseCalc.COUNTABLE_STATUSES);
        long cogs = lineRepository.sumCogsCountable(
                deviceIds, since, null, CommissionBaseCalc.COUNTABLE_STATUSES);
        long writeOff = writeOffRepository.sumCostCentsByDeviceIdsSince(deviceIds, since);
        long margin = revenue - cogs;

        long prevRevenue = orderRepository.sumNetRevenue(
                deviceIds, prevStart, since, CommissionBaseCalc.COUNTABLE_STATUSES);
        long prevCogs = lineRepository.sumCogsCountable(
                deviceIds, prevStart, since, CommissionBaseCalc.COUNTABLE_STATUSES);
        long prevMargin = prevRevenue - prevCogs;

        long orderCount = orderRepository.countCountable(
                deviceIds, since, Instant.now().plusSeconds(1),
                CommissionBaseCalc.COUNTABLE_STATUSES);
        long avgOrder = com.aicabinet.trade.service.support.MetricsDictionary
                .avgOrderCents(revenue, orderCount);

        List<Object[]> skuRows = lineRepository.skuBreakdownByDevicesSince(deviceIds, since);
        long itemQty = 0;
        for (Object[] row : skuRows) {
            itemQty += toLong(row[2]);
        }
        long avgUnit = itemQty > 0 ? revenue / itemQty : 0;

        StockoutEstimate stockout = estimateStockoutLoss(deviceIds, skuRows, window);
        // 热销榜看全量成交：下架品只要卖过就该看得见，商户才可能据此决定重新上架（2026-10-30 拍板）。
        List<MerchantSkuSalesDto> soldSkus = mapSkuSales(skuRows, 50);
        Map<String, String> catalogNames = catalogDisplayNames(
                soldSkus.stream().map(MerchantSkuSalesDto::skuId).collect(Collectors.toSet()));
        List<MerchantSkuSalesDto> topSkus = soldSkus.stream()
                .map(s -> overlaySkuName(s, catalogNames))
                .limit(20)
                .toList();

        return new MerchantAnalyticsOverviewDto(
                window,
                revenue,
                cogs,
                margin,
                writeOff,
                topSkus,
                orderCount,
                avgOrder,
                itemQty,
                avgUnit,
                prevRevenue,
                prevMargin,
                changePct(revenue, prevRevenue),
                changePct(margin, prevMargin),
                stockout.skuCount(),
                stockout.lossCents()
        );
    }

    @Transactional(readOnly = true)
    public List<MerchantSkuSalesDto> skuSales(Long userId, int days, String deviceId) {
        requireAnalytics(userId);
        int window = clampDays(days);
        Set<String> deviceIds = resolveDeviceFilter(userId, deviceId);
        if (deviceIds.isEmpty()) {
            return List.of();
        }
        return mapSkuSales(lineRepository.skuBreakdownByDevicesSince(deviceIds, windowStart(window)), 50);
    }

    @Transactional(readOnly = true)
    public List<MerchantSkuVelocityDto> velocity(Long userId, String deviceId) {
        requireAnalytics(userId);
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.BIZ);
        Map<String, SalesVelocityService.SkuVelocity> velocities = salesVelocityService.velocityBySku(deviceId);
        if (velocities.isEmpty()) {
            return List.of();
        }
        Map<String, String> skuNames = skuCatalogRepository.findAllById(velocities.keySet()).stream()
                .collect(HashMap::new, (m, s) -> m.put(s.getSkuId(), s.getSkuName()), HashMap::putAll);
        return velocities.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue().soldQty7d(), a.getValue().soldQty7d()))
                .map(e -> {
                    SalesVelocityService.SkuVelocity v = e.getValue();
                    return new MerchantSkuVelocityDto(
                            e.getKey(),
                            skuNames.getOrDefault(e.getKey(), e.getKey()),
                            v.soldQty7d(),
                            v.soldQty14d(),
                            v.avgDailySales(),
                            v.ropPoint());
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public MerchantExpirySummaryDto expirySummary(Long userId) {
        requireAnalytics(userId);
        Set<String> deviceIds = requireScopedDevices(userId);
        if (deviceIds.isEmpty()) {
            return new MerchantExpirySummaryDto(0, 0, 0);
        }
        Instant since30 = LocalDate.now(ZONE).minusDays(29).atStartOfDay(ZONE).toInstant();
        return new MerchantExpirySummaryDto(
                pullOffTaskRepository.countByStatusAndDeviceIdIn("OPEN", deviceIds),
                writeOffRepository.sumQuantityByDeviceIdsSince(deviceIds, since30),
                writeOffRepository.sumCostCentsByDeviceIdsSince(deviceIds, since30));
    }

    /**
     * 柜间对比（第六轮路A）：商户范围内每柜一行，收入/毛利/订单/动销/覆盖同窗对比。
     *
     * <p>范围 = BIZ 功能包柜集（与 overview 同源，越界柜不出现）；口径同 overview
     * （营收净额 − 同状态集 COGS，整数分）。sort ∈ revenue|margin|orders|
     * sellThrough|cover（默认 revenue，均降序；cover 降序=压仓最重在前，
     * 零销量 cover 为 null 排最前）。柜数上限 100，超限截断。</p>
     */
    @Transactional(readOnly = true)
    public List<MerchantDeviceCompareDto> deviceCompare(Long userId, int days, String sort) {
        requireAnalytics(userId);
        int window = clampDays(days);
        var devices = merchantFeaturePackService.allowedDevicesForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (devices == null || devices.isEmpty()) {
            return List.of();
        }
        Instant since = windowStart(window);
        Instant now = Instant.now().plusSeconds(1);
        List<MerchantDeviceCompareDto> rows = new ArrayList<>();
        for (var device : devices.stream().limit(100).toList()) {
            String deviceId = device.getDeviceId();
            Set<String> single = Set.of(deviceId);
            long revenue = orderRepository.sumNetRevenue(
                    single, since, null, CommissionBaseCalc.COUNTABLE_STATUSES);
            long cogs = lineRepository.sumCogsCountable(
                    single, since, null, CommissionBaseCalc.COUNTABLE_STATUSES);
            long orderCount = orderRepository.countCountable(
                    single, since, now, CommissionBaseCalc.COUNTABLE_STATUSES);
            long itemQty = 0;
            Set<String> soldSkuIds = new HashSet<>();
            for (Object[] row : lineRepository.skuBreakdownByDevicesSince(single, since)) {
                long qty = toLong(row[2]);
                itemQty += qty;
                if (qty > 0 && row[0] != null) {
                    soldSkuIds.add(String.valueOf(row[0]));
                }
            }
            Set<String> cabinetSkuIds = currentCabinetSkuIds(single);
            Set<String> onShelf = new HashSet<>();
            if (!cabinetSkuIds.isEmpty()) {
                skuCatalogRepository.findAllById(cabinetSkuIds).forEach(s -> {
                    if (SkuOnShelf.isOnShelf(s)) {
                        onShelf.add(s.getSkuId());
                    }
                });
            }
            int soldOnShelf = (int) soldSkuIds.stream().filter(onShelf::contains).count();
            long stockQty = stockQtyOf(deviceId);
            Double coverDays = itemQty > 0 ? stockQty / (itemQty / (double) window) : null;
            rows.add(new MerchantDeviceCompareDto(
                    deviceId,
                    device.getDeviceName() != null ? device.getDeviceName() : deviceId,
                    device.getOnlineStatus(),
                    device.salesLockedEnabled(),
                    window, revenue, cogs, revenue - cogs,
                    revenue > 0 ? (double) (revenue - cogs) / revenue : null,
                    orderCount,
                    com.aicabinet.trade.service.support.MetricsDictionary
                            .avgOrderCents(revenue, orderCount),
                    itemQty, onShelf.size(), soldOnShelf,
                    onShelf.isEmpty() ? null : (double) soldOnShelf / onShelf.size(),
                    stockQty, coverDays));
        }
        Comparator<MerchantDeviceCompareDto> comparator = switch (
                sort == null ? "revenue" : sort.trim().toLowerCase()) {
            case "margin" -> Comparator.comparingLong(
                    MerchantDeviceCompareDto::grossMarginCents).reversed();
            case "orders" -> Comparator.comparingLong(
                    MerchantDeviceCompareDto::orderCount).reversed();
            case "sellthrough" -> Comparator.comparing(
                    MerchantDeviceCompareDto::sellThroughRate,
                    Comparator.nullsLast(Comparator.reverseOrder()));
            case "cover" -> Comparator.comparing(
                    MerchantDeviceCompareDto::coverDays,
                    Comparator.nullsFirst(Comparator.reverseOrder()));
            default -> Comparator.comparingLong(
                    MerchantDeviceCompareDto::revenueCents).reversed();
        };
        rows.sort(comparator.thenComparing(MerchantDeviceCompareDto::deviceId));
        return rows;
    }

    /**
     * M4（外部82条）：库存口径必须**按 SKU** 判台账，不能按柜一刀切。柜内任一 SKU
     * 有批次行时旧判据把全柜切到可售批次口径，未入批次账的 SKU（汇总台账有量）
     * 被读成 0，柜间对比/商品表现/缺货估损整柜少报。与定价面同判据：SKU 在
     * {@code lotLedgerSkuIds} 内走可售批次，否则走汇总台账 quantity。
     */
    private int effectiveStockQty(String deviceId, String skuId, int bookQty,
                                  Map<String, Set<String>> lotSkusByDevice,
                                  Map<String, Map<String, Integer>> sellableByDevice) {
        Set<String> lotSkus = lotSkusByDevice.computeIfAbsent(
                deviceId, inventoryLotService::lotLedgerSkuIds);
        if (!lotSkus.contains(skuId)) {
            return bookQty;
        }
        return sellableByDevice.computeIfAbsent(deviceId, inventoryLotService::sellableQtyBySku)
                .getOrDefault(skuId, 0);
    }

    /** 单柜当前可售库存总量（按 SKU 判台账，与 skuPerformance 同源）。 */
    private long stockQtyOf(String deviceId) {
        Map<String, Set<String>> lotSkusByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        long total = 0;
        for (var inv : inventoryRepository.findByIdDeviceIdIn(Set.of(deviceId))) {
            int qty = effectiveStockQty(deviceId, inv.getId().getSkuId(), inv.getQuantity(),
                    lotSkusByDevice, sellableByDevice);
            if (qty > 0) {
                total += qty;
            }
        }
        return total;
    }

    /** 销售四表商户子集：商品 / 货柜 / 毛利。 */
    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReports(Long userId, String dim, String fromDate, String toDate) {
        return salesReports(userId, dim, fromDate, toDate, null);
    }

    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReports(Long userId, String dim, String fromDate, String toDate,
                                               String deviceId) {
        return salesReports(userId, dim, fromDate, toDate, deviceId, null);
    }

    @Transactional(readOnly = true)
    public List<SalesReportRowDto> salesReports(Long userId, String dim, String fromDate, String toDate,
                                               String deviceId, String merchantId) {
        requireAnalytics(userId);
        Set<String> deviceIds = resolveDeviceFilter(userId, deviceId, merchantId);
        return competitiveGapService.salesReportForDevices(deviceIds, dim, fromDate, toDate);
    }

    @Transactional(readOnly = true)
    public String salesReportsCsv(Long userId, String dim, String fromDate, String toDate) {
        return salesReportsCsv(userId, dim, fromDate, toDate, null);
    }

    /**
     * 2026-12-09：导出支持按货柜过滤——此前页面显示单柜、导出却是全部柜，
     * 商户对账时数字对不上。deviceId 为空=全部（兼容旧行为）。
     */
    public String salesReportsCsv(Long userId, String dim, String fromDate, String toDate, String deviceId) {
        return salesReportsCsv(userId, dim, fromDate, toDate, deviceId, null);
    }

    @Transactional(readOnly = true)
    public String salesReportsCsv(Long userId, String dim, String fromDate, String toDate, String deviceId,
                                  String merchantId) {
        return competitiveGapService.salesReportCsv(
                self.salesReports(userId, dim, fromDate, toDate, deviceId, merchantId));
    }

    @Transactional(readOnly = true)
    public List<MerchantSkuPerformanceDto> skuPerformance(Long userId, int days) {
        return skuPerformance(userId, days, null);
    }

    @Transactional(readOnly = true)
    public List<MerchantSkuPerformanceDto> skuPerformance(Long userId, int days, String deviceId) {
        requireAnalytics(userId);
        int window = clampDays(days);
        Set<String> deviceIds = resolveDeviceFilter(userId, deviceId);
        if (deviceIds.isEmpty()) {
            return List.of();
        }
        Map<String, long[]> sales = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (Object[] row : lineRepository.skuBreakdownByDevicesSince(deviceIds, windowStart(window))) {
            String skuId = String.valueOf(row[0]);
            names.put(skuId, row[1] != null ? String.valueOf(row[1]) : skuId);
            sales.put(skuId, new long[]{toLong(row[2]), toLong(row[3]), toLong(row[4])});
        }
        Map<String, Long> stock = new HashMap<>();
        Map<String, Set<String>> lotSkusByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        for (var inv : inventoryRepository.findByIdDeviceIdIn(deviceIds)) {
            String invDeviceId = inv.getId().getDeviceId();
            String skuId = inv.getId().getSkuId();
            int qty = effectiveStockQty(invDeviceId, skuId, inv.getQuantity(),
                    lotSkusByDevice, sellableByDevice);
            stock.merge(skuId, (long) qty, Long::sum);
        }
        Set<String> skuIds = currentCabinetSkuIds(deviceIds);
        if (skuIds.isEmpty()) {
            return List.of();
        }
        Set<String> onSale = new HashSet<>();
        skuCatalogRepository.findAllById(skuIds).forEach(s -> {
            names.put(s.getSkuId(), skuDisplayName(s));
            if (SkuOnShelf.isOnShelf(s)) {
                onSale.add(s.getSkuId());
            }
        });
        // 下架不清账面库存，故在架态须单独判：否则下架品会永久挂着「无销量 · 可考虑下架」自相矛盾。
        // 判据与 DeviceAssetService 的缺货/低库存面同一条。
        skuIds.retainAll(onSale);
        if (skuIds.isEmpty()) {
            return List.of();
        }

        List<Long> positiveSales = skuIds.stream()
                .map(id -> sales.getOrDefault(id, new long[3])[0])
                .filter(v -> v > 0)
                .sorted()
                .toList();
        long median = positiveSales.isEmpty() ? 0 : positiveSales.get(positiveSales.size() / 2);
        return skuIds.stream().map(skuId -> {
                    long[] value = sales.getOrDefault(skuId, new long[3]);
                    long qty = value[0];
                    long revenue = value[1];
                    long margin = revenue - value[2];
                    long currentStock = stock.getOrDefault(skuId, 0L);
                    double daily = (double) qty / window;
                    String level = performanceLevel(qty, median);
                    Double cover = daily > 0 ? currentStock / daily : null;
                    return new MerchantSkuPerformanceDto(
                            skuId, names.getOrDefault(skuId, skuId), qty, revenue, margin,
                            revenue > 0 ? (double) margin / revenue : 0.0,
                            currentStock, daily, cover, level, recommendation(level, cover));
                })
                .sorted(Comparator.comparingLong(MerchantSkuPerformanceDto::qtySold).reversed())
                .toList();
    }

    private void requireAnalytics(Long userId) {
        permissionService.requirePermission(userId, "merchant:analytics:view");
        merchantPortalGuard.requireAccess(userId);
    }

    private Set<String> requireScopedDevices(Long userId) {
        Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (allowed == null) {
            return merchantFeaturePackService.allowedDevicesForPack(userId, MerchantFeaturePacks.BIZ).stream()
                    .map(d -> d.getDeviceId())
                    .collect(Collectors.toSet());
        }
        return allowed;
    }

    private Set<String> resolveDeviceFilter(Long userId, String deviceId) {
        return resolveDeviceFilter(userId, deviceId, null);
    }

    /** 组织上下文收窄：merchantId 非空时设备集与该商户设备取交集（越界得空集）。 */
    private Set<String> resolveDeviceFilter(Long userId, String deviceId, String merchantId) {
        Set<String> scoped;
        if (deviceId != null && !deviceId.isBlank()) {
            String dev = deviceId.trim();
            merchantFeaturePackService.requireDevicePack(userId, dev, MerchantFeaturePacks.BIZ);
            scoped = Set.of(dev);
        } else {
            scoped = requireScopedDevices(userId);
        }
        if (merchantId == null || merchantId.isBlank()) {
            return scoped;
        }
        String wanted = merchantId.trim();
        Set<String> merchantDevices = merchantFeaturePackService
                .allowedDevicesForPack(userId, MerchantFeaturePacks.BIZ).stream()
                .filter(d -> wanted.equals(d.getMerchantId()))
                .map(d -> d.getDeviceId())
                .collect(Collectors.toSet());
        return scoped.stream().filter(merchantDevices::contains).collect(Collectors.toSet());
    }

    /**
     * 柜内候选商品：账面库存&gt;0 或已绑启用货道。注意这是账面态，不含上架判定
     * （{@code sku_catalog.status}）——下架不会清零账面库存，需要「在架」语义的调用方自己再过滤。
     */
    Set<String> currentCabinetSkuIds(Set<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return Set.of();
        }
        Set<String> skuIds = new HashSet<>();
        Map<String, Set<String>> lotSkusByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        for (var inv : inventoryRepository.findByIdDeviceIdIn(deviceIds)) {
            if (inv.getId() == null || inv.getId().getSkuId() == null) {
                continue;
            }
            String invDeviceId = inv.getId().getDeviceId();
            String skuId = inv.getId().getSkuId();
            int qty = effectiveStockQty(invDeviceId, skuId, inv.getQuantity(),
                    lotSkusByDevice, sellableByDevice);
            if (qty > 0) {
                skuIds.add(skuId);
            }
        }
        for (var slot : slotRepository.listByDeviceIds(deviceIds)) {
            if (!slot.isEnabled()) {
                continue;
            }
            String skuId = slot.getAssignedSkuId();
            if (skuId != null && !skuId.isBlank()) {
                skuIds.add(skuId.trim());
            }
        }
        return skuIds;
    }

    private Map<String, String> catalogDisplayNames(Set<String> skuIds) {
        if (skuIds == null || skuIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, String> names = new HashMap<>();
        skuCatalogRepository.findAllById(skuIds).forEach(s -> names.put(s.getSkuId(), skuDisplayName(s)));
        return names;
    }

    static String skuDisplayName(SkuCatalog sku) {
        if (sku == null) {
            return "";
        }
        String name = sku.getSkuName() == null ? "" : sku.getSkuName().trim();
        String spec = sku.getSpec() == null ? "" : sku.getSpec().trim();
        if (name.isEmpty()) {
            return spec.isEmpty() ? String.valueOf(sku.getSkuId()) : spec;
        }
        if (spec.isEmpty() || name.contains(spec)) {
            return name;
        }
        return name + " " + spec;
    }

    private static MerchantSkuSalesDto overlaySkuName(MerchantSkuSalesDto row, Map<String, String> catalogNames) {
        String name = catalogNames.get(row.skuId());
        if (name == null || name.isBlank()) {
            return row;
        }
        return new MerchantSkuSalesDto(
                row.skuId(), name, row.qtySold(), row.revenueCents(), row.cogsCents(), row.grossMarginCents());
    }

    private static int clampDays(int days) {
        return Math.min(Math.max(days, 1), 90);
    }

    private static Instant windowStart(int days) {
        return LocalDate.now(ZONE).minusDays(days - 1L).atStartOfDay(ZONE).toInstant();
    }

    private static MerchantAnalyticsOverviewDto emptyOverview(int window) {
        return new MerchantAnalyticsOverviewDto(
                window, 0, 0, 0, 0, List.of(),
                0, 0, 0, 0, 0, 0, null, null, 0, 0);
    }

    private StockoutEstimate estimateStockoutLoss(
            Set<String> deviceIds, List<Object[]> skuRows, int window) {
        Map<String, long[]> sales = new HashMap<>();
        for (Object[] row : skuRows) {
            String skuId = String.valueOf(row[0]);
            sales.put(skuId, new long[]{toLong(row[2]), toLong(row[3]), toLong(row[4])});
        }
        Map<String, Long> stock = new HashMap<>();
        Map<String, Set<String>> lotSkusByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        for (var inv : inventoryRepository.findByIdDeviceIdIn(deviceIds)) {
            String deviceId = inv.getId().getDeviceId();
            String skuId = inv.getId().getSkuId();
            int qty = effectiveStockQty(deviceId, skuId, inv.getQuantity(),
                    lotSkusByDevice, sellableByDevice);
            stock.merge(skuId, (long) qty, Long::sum);
        }
        int oosCount = 0;
        long loss = 0;
        Set<String> onShelf = new HashSet<>();
        skuCatalogRepository.findAllById(stock.keySet())
                .forEach(s -> {
                    if (SkuOnShelf.isOnShelf(s)) {
                        onShelf.add(s.getSkuId());
                    }
                });
        for (Map.Entry<String, Long> e : stock.entrySet()) {
            // 缺货面只算在架 SKU（2026-10-30 拍板，与 skuPerformance / 低库存面同一条判据）：
            // 下架品清零后账面 0，窗口内又卖过，否则会被读成「缺货 N 种 · 估损」。
            if (!onShelf.contains(e.getKey())) {
                continue;
            }
            if (e.getValue() <= 0) {
                long[] v = sales.get(e.getKey());
                if (v != null && v[0] > 0) {
                    oosCount++;
                    // 按日均销量 × 件均毛利 × min(窗口,7) 估算近期缺货损失
                    long unitMargin = Math.max(0, (v[1] - v[2]) / Math.max(1, v[0]));
                    double daily = (double) v[0] / Math.max(1, window);
                    loss += Math.round(daily * unitMargin * Math.min(window, 7));
                }
            }
        }
        return new StockoutEstimate(oosCount, loss);
    }

    private record StockoutEstimate(int skuCount, long lossCents) {}

    private static Double changePct(long current, long previous) {
        if (previous == 0) {
            return current == 0 ? 0.0 : null;
        }
        return ((double) (current - previous) / previous) * 100.0;
    }

    private static List<MerchantSkuSalesDto> mapSkuSales(List<Object[]> rows, int limit) {
        return rows.stream()
                .limit(limit)
                .map(row -> {
                    long qty = ((Number) row[2]).longValue();
                    long revenue = ((Number) row[3]).longValue();
                    long cogs = ((Number) row[4]).longValue();
                    return new MerchantSkuSalesDto(
                            (String) row[0],
                            row[1] != null ? (String) row[1] : (String) row[0],
                            qty,
                            revenue,
                            cogs,
                            revenue - cogs);
                })
                .toList();
    }

    private static long toLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static String performanceLevel(long qty, long median) {
        if (qty == 0) return "NO_SALES";
        if (median > 0 && qty >= median * 2) return BEST_SELLER;
        if (median > 0 && qty * 2 < median) return "SLOW_MOVER";
        return "NORMAL";
    }

    private static String recommendation(String level, Double daysOfCover) {
        if ("NO_SALES".equals(level)) return "检查陈列与定价，连续无销量可考虑下架";
        if ("SLOW_MOVER".equals(level)) return "减少补货，尝试促销或替换商品";
        if (BEST_SELLER.equals(level) && daysOfCover != null && daysOfCover < 3) return "畅销且库存不足，建议立即补货";
        if (BEST_SELLER.equals(level)) return "保持陈列，避免缺货并测试关联销售";
        if (daysOfCover != null && daysOfCover > 30) return "库存覆盖过高，建议降低补货量";
        return "保持当前策略并持续观察";
    }
}

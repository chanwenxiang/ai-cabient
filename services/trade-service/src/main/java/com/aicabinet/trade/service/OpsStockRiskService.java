package com.aicabinet.trade.service;

import com.aicabinet.common.dto.RiskCabinetPageDto;
import com.aicabinet.common.dto.RiskCabinetRowDto;
import com.aicabinet.common.dto.SlowMoverConfigDto;
import com.aicabinet.common.dto.SlowMoverConfigUpdateRequest;
import com.aicabinet.common.dto.SlowMoverPageDto;
import com.aicabinet.common.dto.SlowMoverRowDto;
import com.aicabinet.common.dto.UpsertSystemConfigRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.support.SkuDisplayNames;
import com.aicabinet.trade.support.SkuOnShelf;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 运营后台滞销/风险货柜视图（CB-110）。
 *
 * <p>滞销口径（可配置，默认值写在 {@link #DEFAULT_WINDOW_DAYS}/{@link #DEFAULT_COVER_DAYS}/
 * {@link #DEFAULT_MAX_SOLD_QTY} 与 V680 种子）：在架且库存 &gt; 0 的「柜 × SKU」，
 * 窗口内销量 ≤ max_sold_qty 或 覆盖天数 &gt; cover_days_threshold 即判滞销；
 * 覆盖天数 = 库存 / (窗口内销量 / 窗口天数)，窗口内零销量视为无穷大。
 * 阈值越界/非法一律回落默认。</p>
 *
 * <p>风险货柜：按柜聚合离线 / 异常（停售锁或禁售）/ 临期 / 滞销四类信号，可下钻到单柜。</p>
 */
@Service
public class OpsStockRiskService {

    public static final int DEFAULT_WINDOW_DAYS = 14;
    public static final int DEFAULT_COVER_DAYS = 30;
    public static final int DEFAULT_MAX_SOLD_QTY = 0;
    public static final String LEVEL_EXPIRY_RISK = "EXPIRY_RISK";
    public static final String LEVEL_SLOW = "SLOW";
    public static final String FLAG_OFFLINE = "OFFLINE";
    public static final String FLAG_ABNORMAL = "ABNORMAL";
    public static final String FLAG_NEAR_EXPIRY = "NEAR_EXPIRY";
    public static final String FLAG_SLOW = "SLOW";
    private static final Set<String> FLAGS = Set.of(FLAG_OFFLINE, FLAG_ABNORMAL, FLAG_NEAR_EXPIRY, FLAG_SLOW);
    private static final int MAX_PAGE_SIZE = 100;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final DeviceInfoMapper deviceInfoMapper;
    private final DeviceSkuInventoryMapper inventoryMapper;
    private final DeviceSkuLotMapper lotMapper;
    private final SkuCatalogMapper skuCatalogMapper;
    private final MerchantMapper merchantMapper;
    private final CabinetOrderLineMapper lineMapper;
    private final InventoryLotService inventoryLotService;
    private final SystemConfigService systemConfigService;
    private final AdminAuditService auditService;

    public OpsStockRiskService(PermissionService permissionService,
                               MerchantScopeService merchantScopeService,
                               DeviceInfoMapper deviceInfoMapper,
                               DeviceSkuInventoryMapper inventoryMapper,
                               DeviceSkuLotMapper lotMapper,
                               SkuCatalogMapper skuCatalogMapper,
                               MerchantMapper merchantMapper,
                               CabinetOrderLineMapper lineMapper,
                               InventoryLotService inventoryLotService,
                               SystemConfigService systemConfigService,
                               AdminAuditService auditService) {
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.deviceInfoMapper = deviceInfoMapper;
        this.inventoryMapper = inventoryMapper;
        this.lotMapper = lotMapper;
        this.skuCatalogMapper = skuCatalogMapper;
        this.merchantMapper = merchantMapper;
        this.lineMapper = lineMapper;
        this.inventoryLotService = inventoryLotService;
        this.systemConfigService = systemConfigService;
        this.auditService = auditService;
    }

    // ── 配置 ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SlowMoverConfigDto slowMoverConfig() {
        int windowRaw = systemConfigService.getInt(
                SystemConfigService.SLOW_MOVER_WINDOW_DAYS, DEFAULT_WINDOW_DAYS);
        int window = windowRaw >= 1 && windowRaw <= 90 ? windowRaw : DEFAULT_WINDOW_DAYS;
        int cover = resolveCoverDaysThreshold();
        int soldRaw = systemConfigService.getInt(
                SystemConfigService.SLOW_MOVER_MAX_SOLD_QTY, DEFAULT_MAX_SOLD_QTY);
        int maxSold = soldRaw >= -1 && soldRaw <= 10000 ? soldRaw : DEFAULT_MAX_SOLD_QTY;
        return new SlowMoverConfigDto(window, cover, maxSold,
                DEFAULT_WINDOW_DAYS, DEFAULT_COVER_DAYS, DEFAULT_MAX_SOLD_QTY,
                "配置键 slow_mover.window_days / slow_mover.cover_days_threshold / "
                        + "slow_mover.max_sold_qty；覆盖天数新键缺行/非法时回落既有商户键 "
                        + "merchant.slow_mover.cover_days_threshold 现值再回落 30，其余非法/越界回落默认");
    }

    /**
     * 覆盖天数阈值解析（防新键影子覆盖旧键）：
     * 新键 slow_mover.cover_days_threshold 有效（0~3650）→ 用新键；
     * 新键缺行/空白/非法/越界 → 回落既有商户键 merchant.slow_mover.cover_days_threshold 现值；
     * 旧键也缺失/非法 → 回落默认 30。
     */
    private int resolveCoverDaysThreshold() {
        int raw = systemConfigService.getInt(
                SystemConfigService.SLOW_MOVER_COVER_DAYS, Integer.MIN_VALUE);
        if (raw >= 0 && raw <= 3650) {
            return raw;
        }
        int legacy = systemConfigService.getInt(
                SystemConfigService.MERCHANT_SLOW_MOVER_COVER_DAYS, Integer.MIN_VALUE);
        if (legacy >= 0 && legacy <= 3650) {
            return legacy;
        }
        return DEFAULT_COVER_DAYS;
    }

    @Transactional
    public SlowMoverConfigDto updateSlowMoverConfig(Long operatorId,
                                                    SlowMoverConfigUpdateRequest req) {
        permissionService.requirePermission(operatorId, "ops:config:edit");
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求不能为空");
        }
        SlowMoverConfigDto current = slowMoverConfig();
        int window = req.windowDays() == null ? current.windowDays() : req.windowDays();
        int cover = req.coverDaysThreshold() == null ? current.coverDaysThreshold()
                : req.coverDaysThreshold();
        int maxSold = req.maxSoldQty() == null ? current.maxSoldQty() : req.maxSoldQty();
        if (window < 1 || window > 90) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "观察窗口天数须在 1~90 天之间");
        }
        if (cover < 0 || cover > 3650) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "覆盖天数阈值须在 0~3650 天之间（0=关闭覆盖天数腿）");
        }
        if (maxSold < -1 || maxSold > 10000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "窗口内销量阈值须在 -1~10000 之间（-1=关闭销量腿）");
        }
        systemConfigService.upsert(new UpsertSystemConfigRequest(
                SystemConfigService.SLOW_MOVER_WINDOW_DAYS, String.valueOf(window),
                "滞销观察窗口天数（默认14，含今日；1-90，越界回落默认）"), operatorId);
        systemConfigService.upsert(new UpsertSystemConfigRequest(
                SystemConfigService.SLOW_MOVER_COVER_DAYS, String.valueOf(cover),
                "滞销覆盖天数阈值（默认30天；0=关闭覆盖天数腿，仍按销量阈值判定）"), operatorId);
        systemConfigService.upsert(new UpsertSystemConfigRequest(
                SystemConfigService.SLOW_MOVER_MAX_SOLD_QTY, String.valueOf(maxSold),
                "滞销窗口内销量阈值（默认0：窗口内零销量即判滞销；-1=关闭销量腿，0-10000）"), operatorId);
        auditService.appendLog(operatorId, "SLOW_MOVER_CONFIG_UPDATE", "SYSTEM_CONFIG",
                "slow_mover", "windowDays=" + window + ";coverDays=" + cover + ";maxSoldQty=" + maxSold);
        return slowMoverConfig();
    }

    // ── 滞销商品 ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SlowMoverPageDto slowMovers(Long operatorId, String keyword, String deviceId,
                                       String merchantId, int page, int size) {
        permissionService.requirePermission(operatorId, "ops:stock-health:list");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        SlowMoverConfigDto cfg = slowMoverConfig();
        Collection<String> scope = merchantScopeService.pushdownDeviceIds(operatorId, deviceId);
        if (scope != null && scope.isEmpty()) {
            return new SlowMoverPageDto(List.of(), p, s, 0, cfg, Instant.now());
        }
        Map<String, DeviceInfo> devices = loadDevices(scope, deviceId, merchantId);
        if (devices.isEmpty()) {
            return new SlowMoverPageDto(List.of(), p, s, 0, cfg, Instant.now());
        }
        Map<String, String> merchantNames = loadMerchantNames(devices.values());
        List<SlowMoverRowDto> rows = computeSlowMovers(devices, cfg, merchantNames);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().toLowerCase(Locale.ROOT);
            rows = rows.stream().filter(r -> matchesSlowKeyword(r, kw)).toList();
        }
        long total = rows.size();
        int from = Math.min(p * s, rows.size());
        int to = Math.min(from + s, rows.size());
        return new SlowMoverPageDto(rows.subList(from, to), p, s, total, cfg, Instant.now());
    }

    private List<SlowMoverRowDto> computeSlowMovers(Map<String, DeviceInfo> devices,
                                                    SlowMoverConfigDto cfg,
                                                    Map<String, String> merchantNames) {
        if (devices.isEmpty()) {
            return List.of();
        }
        Set<String> deviceIds = devices.keySet();
        Map<String, Map<String, Long>> stockByDeviceSku = new HashMap<>();
        Map<String, Boolean> ledgerByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        for (DeviceSkuInventory inv : inventoryMapper.findByIdDeviceIdIn(deviceIds)) {
            // V677 口径对齐 MerchantSlowMoverService：下架行不产生滞销假判定（off-shelf-shortage-guard）
            if (inv.getDeviceId() == null || inv.getSkuId() == null || inv.isOffShelf()) {
                continue;
            }
            boolean ledger = ledgerByDevice.computeIfAbsent(
                    inv.getDeviceId(), inventoryLotService::deviceUsesLotLedger);
            int qty = ledger
                    ? sellableByDevice.computeIfAbsent(
                            inv.getDeviceId(), inventoryLotService::sellableQtyBySku)
                            .getOrDefault(inv.getSkuId(), 0)
                    : inv.getQuantity();
            if (qty > 0) {
                stockByDeviceSku.computeIfAbsent(inv.getDeviceId(), k -> new HashMap<>())
                        .merge(inv.getSkuId(), (long) qty, Long::sum);
            }
        }
        if (stockByDeviceSku.isEmpty()) {
            return List.of();
        }
        Set<String> skuIds = new HashSet<>();
        stockByDeviceSku.values().forEach(m -> skuIds.addAll(m.keySet()));
        Map<String, SkuCatalog> catalog = new HashMap<>();
        for (SkuCatalog sku : skuCatalogMapper.selectBatchIds(skuIds)) {
            catalog.put(sku.getSkuId(), sku);
        }
        LocalDate today = LocalDate.now(ZONE);
        Instant since = today.minusDays(cfg.windowDays() - 1L).atStartOfDay(ZONE).toInstant();
        Map<String, Map<String, Integer>> soldByDeviceSku = new HashMap<>();
        for (Object[] row : lineMapper.sumSoldQtyByDeviceSkuSince(
                deviceIds, since, CommissionBaseCalc.COUNTABLE_STATUSES)) {
            String dev = (String) row[0];
            String sku = (String) row[1];
            int qty = row[2] instanceof Number n ? n.intValue() : 0;
            soldByDeviceSku.computeIfAbsent(dev, k -> new HashMap<>()).put(sku, qty);
        }
        Map<String, Map<String, Long>> remainingByDeviceSku = remainingShelfDays(deviceIds, today);
        List<SlowMoverRowDto> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, Long>> deviceEntry : stockByDeviceSku.entrySet()) {
            String deviceId = deviceEntry.getKey();
            DeviceInfo device = devices.get(deviceId);
            if (device == null) {
                continue;
            }
            Map<String, Integer> soldMap = soldByDeviceSku.getOrDefault(deviceId, Map.of());
            Map<String, Long> remainingMap = remainingByDeviceSku.getOrDefault(deviceId, Map.of());
            for (Map.Entry<String, Long> skuEntry : deviceEntry.getValue().entrySet()) {
                String skuId = skuEntry.getKey();
                SkuCatalog sku = catalog.get(skuId);
                if (sku == null || !SkuOnShelf.isOnShelf(sku)) {
                    continue;
                }
                long stock = skuEntry.getValue();
                int sold = soldMap.getOrDefault(skuId, 0);
                Long remaining = remainingMap.get(skuId);
                String level = classify(stock, sold, cfg.windowDays(), remaining,
                        cfg.coverDaysThreshold(), cfg.maxSoldQty());
                if (level == null) {
                    continue;
                }
                Double cover = coverDays(stock, sold, cfg.windowDays());
                String merchantId = device.getMerchantId();
                out.add(new SlowMoverRowDto(
                        deviceId,
                        device.getDeviceName() == null || device.getDeviceName().isBlank()
                                ? deviceId : device.getDeviceName(),
                        merchantId,
                        merchantNameFor(merchantNames, merchantId),
                        skuId, SkuDisplayNames.of(sku), stock, sold, cover, remaining, level,
                        detail(stock, sold, cover, remaining, level, cfg.windowDays())));
            }
        }
        out.sort(Comparator
                .comparing((SlowMoverRowDto r) -> LEVEL_EXPIRY_RISK.equals(r.level()) ? 0 : 1)
                .thenComparing(r -> r.coverDays() == null ? Double.MAX_VALUE : r.coverDays(),
                        Comparator.reverseOrder())
                .thenComparing(SlowMoverRowDto::deviceId)
                .thenComparing(SlowMoverRowDto::skuId));
        return out;
    }

    /** 覆盖天数：零销量返回 null（无穷大），库存 ≤ 0 返回 0。 */
    static Double coverDays(long stockQty, int soldQtyWindow, int windowDays) {
        if (stockQty <= 0) {
            return 0.0;
        }
        if (soldQtyWindow <= 0) {
            return null;
        }
        int window = Math.max(1, windowDays);
        return stockQty / (soldQtyWindow / (double) window);
    }

    /**
     * 滞销/临期风险判定：效期腿优先；maxSoldQty >= 0 时窗口内销量 ≤ 阈值命中销量腿；
     * coverDaysThreshold > 0 时覆盖天数超阈命中覆盖腿。两腿都关且无临期风险返回 null。
     */
    static String classify(long stockQty, int soldQtyWindow, int windowDays, Long remainingShelfDays,
                           int coverDaysThreshold, int maxSoldQty) {
        if (stockQty <= 0) {
            return null;
        }
        Double cover = coverDays(stockQty, soldQtyWindow, windowDays);
        if (remainingShelfDays != null && (cover == null || cover > remainingShelfDays)) {
            return LEVEL_EXPIRY_RISK;
        }
        boolean lowSales = maxSoldQty >= 0 && soldQtyWindow <= maxSoldQty;
        boolean coverHit = coverDaysThreshold > 0 && (cover == null || cover > coverDaysThreshold);
        if (lowSales || coverHit) {
            return LEVEL_SLOW;
        }
        return null;
    }

    private Map<String, Map<String, Long>> remainingShelfDays(Set<String> deviceIds, LocalDate today) {
        Map<String, Map<String, Long>> out = new HashMap<>();
        if (deviceIds.isEmpty()) {
            return out;
        }
        List<DeviceSkuLot> lots = lotMapper.selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .in(DeviceSkuLot::getDeviceId, deviceIds)
                .isNotNull(DeviceSkuLot::getExpiryDate)
                .gt(DeviceSkuLot::getQuantity, 0));
        for (DeviceSkuLot lot : lots) {
            if (lot.getDeviceId() == null || lot.getSkuId() == null || lot.getExpiryDate() == null) {
                continue;
            }
            long days = ChronoUnit.DAYS.between(today, lot.getExpiryDate());
            out.computeIfAbsent(lot.getDeviceId(), k -> new HashMap<>())
                    .merge(lot.getSkuId(), days, Math::min);
        }
        return out;
    }

    private static String detail(long stock, int sold, Double cover, Long remaining,
                                 String level, int windowDays) {
        String coverText = cover == null
                ? "近" + windowDays + "天零销量"
                : "覆盖约" + Math.round(cover) + "天";
        String base = "库存" + stock + "件 · " + coverText + "（" + windowDays + "天售" + sold + "件）";
        if (LEVEL_EXPIRY_RISK.equals(level) && remaining != null) {
            return base + " · 剩余保质期" + remaining + "天，按当前速度卖不完将过期，建议促销/调拨/退仓";
        }
        return base + " · 建议促销/调拨/退仓";
    }

    private static boolean matchesSlowKeyword(SlowMoverRowDto r, String kwLower) {
        return contains(r.deviceId(), kwLower) || contains(r.deviceName(), kwLower)
                || contains(r.merchantId(), kwLower) || contains(r.merchantName(), kwLower)
                || contains(r.skuId(), kwLower) || contains(r.skuName(), kwLower);
    }

    // ── 风险货柜 ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public RiskCabinetPageDto riskCabinets(Long operatorId, String flag, String keyword,
                                           String merchantId, String deviceId, int page, int size) {
        permissionService.requirePermission(operatorId, "ops:stock-health:list");
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        String fl = normalizeFlag(flag);
        SlowMoverConfigDto cfg = slowMoverConfig();
        Collection<String> scope = merchantScopeService.pushdownDeviceIds(operatorId, deviceId);
        if (scope != null && scope.isEmpty()) {
            return new RiskCabinetPageDto(List.of(), p, s, 0, cfg, Instant.now());
        }
        Map<String, DeviceInfo> devices = loadDevices(scope, deviceId, merchantId);
        if (devices.isEmpty()) {
            return new RiskCabinetPageDto(List.of(), p, s, 0, cfg, Instant.now());
        }
        Map<String, String> merchantNames = loadMerchantNames(devices.values());
        Map<String, Integer> slowCountByDevice = new HashMap<>();
        for (SlowMoverRowDto row : computeSlowMovers(devices, cfg, merchantNames)) {
            slowCountByDevice.merge(row.deviceId(), 1, Integer::sum);
        }
        Map<String, Integer> nearExpiryCountByDevice = nearExpirySkuCounts(devices.keySet());
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<RiskCabinetRowDto> rows = new ArrayList<>();
        for (DeviceInfo device : devices.values()) {
            String deviceIdValue = device.getDeviceId();
            List<String> flags = new ArrayList<>();
            boolean offline = device.getOnlineStatus() == null
                    || !CabinetConstants.DEVICE_ONLINE.equalsIgnoreCase(device.getOnlineStatus().trim());
            boolean abnormal = Boolean.TRUE.equals(device.getSalesLocked())
                    || Boolean.TRUE.equals(device.getSaleForbidden());
            int nearCount = nearExpiryCountByDevice.getOrDefault(deviceIdValue, 0);
            int slowCount = slowCountByDevice.getOrDefault(deviceIdValue, 0);
            if (offline) {
                flags.add(FLAG_OFFLINE);
            }
            if (abnormal) {
                flags.add(FLAG_ABNORMAL);
            }
            if (nearCount > 0) {
                flags.add(FLAG_NEAR_EXPIRY);
            }
            if (slowCount > 0) {
                flags.add(FLAG_SLOW);
            }
            if (flags.isEmpty()) {
                continue;
            }
            if (fl != null && !flags.contains(fl)) {
                continue;
            }
            String deviceName = device.getDeviceName() == null || device.getDeviceName().isBlank()
                    ? deviceIdValue : device.getDeviceName();
            String merchantName = merchantNameFor(merchantNames, device.getMerchantId());
            if (kw != null && !(contains(deviceIdValue, kw) || contains(deviceName, kw)
                    || contains(device.getMerchantId(), kw) || contains(merchantName, kw))) {
                continue;
            }
            String riskLevel = (offline || abnormal
                    || (flags.contains(FLAG_NEAR_EXPIRY) && flags.contains(FLAG_SLOW)))
                    ? "HIGH" : "MEDIUM";
            rows.add(new RiskCabinetRowDto(
                    deviceIdValue, deviceName, device.getMerchantId(), merchantName,
                    device.getOnlineStatus(), device.getLifecycleStatus(),
                    Boolean.TRUE.equals(device.getSalesLocked()),
                    Boolean.TRUE.equals(device.getSaleForbidden()),
                    List.copyOf(flags), slowCount, nearCount, riskLevel,
                    device.getLastHeartbeatAt()));
        }
        rows.sort(Comparator
                .comparing((RiskCabinetRowDto r) -> "HIGH".equals(r.riskLevel()) ? 0 : 1)
                .thenComparing(r -> -r.flags().size())
                .thenComparing(RiskCabinetRowDto::deviceId));
        long total = rows.size();
        int from = Math.min(p * s, rows.size());
        int to = Math.min(from + s, rows.size());
        return new RiskCabinetPageDto(rows.subList(from, to), p, s, total, cfg, Instant.now());
    }

    /** 每柜有临期（含已过期）批次的 SKU 数（按 SKU 去重）。 */
    private Map<String, Integer> nearExpirySkuCounts(Set<String> deviceIds) {
        Map<String, Integer> out = new HashMap<>();
        if (deviceIds.isEmpty()) {
            return out;
        }
        List<DeviceSkuLot> lots = lotMapper.selectList(Wrappers.<DeviceSkuLot>lambdaQuery()
                .in(DeviceSkuLot::getDeviceId, deviceIds)
                .isNotNull(DeviceSkuLot::getExpiryDate)
                .gt(DeviceSkuLot::getQuantity, 0));
        if (lots.isEmpty()) {
            return out;
        }
        Set<String> skuIds = new HashSet<>();
        for (DeviceSkuLot lot : lots) {
            if (lot.getSkuId() != null) {
                skuIds.add(lot.getSkuId());
            }
        }
        Map<String, Integer> nearDaysBySku = new HashMap<>();
        if (!skuIds.isEmpty()) {
            for (SkuCatalog sku : skuCatalogMapper.selectBatchIds(skuIds)) {
                nearDaysBySku.put(sku.getSkuId(), Math.max(sku.getNearExpiryDays(), 0));
            }
        }
        LocalDate today = LocalDate.now(ZONE);
        Map<String, Set<String>> skusByDevice = new HashMap<>();
        for (DeviceSkuLot lot : lots) {
            if (lot.getDeviceId() == null || lot.getSkuId() == null || lot.getExpiryDate() == null) {
                continue;
            }
            int nearDays = nearDaysBySku.getOrDefault(lot.getSkuId(), 7);
            long daysLeft = ChronoUnit.DAYS.between(today, lot.getExpiryDate());
            if (daysLeft <= nearDays) {
                skusByDevice.computeIfAbsent(lot.getDeviceId(), k -> new HashSet<>()).add(lot.getSkuId());
            }
        }
        skusByDevice.forEach((dev, skus) -> out.put(dev, skus.size()));
        return out;
    }

    static String normalizeFlag(String flag) {
        if (flag == null || flag.isBlank() || "ALL".equalsIgnoreCase(flag.trim())) {
            return null;
        }
        String fl = flag.trim().toUpperCase(Locale.ROOT);
        if (!FLAGS.contains(fl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "flag 仅支持 ALL/OFFLINE/ABNORMAL/NEAR_EXPIRY/SLOW");
        }
        return fl;
    }

    // ── 公共 ────────────────────────────────────────────────────────────────

    private Map<String, DeviceInfo> loadDevices(Collection<String> scope, String deviceId,
                                                String merchantId) {
        String devFilter = deviceId == null ? "" : deviceId.trim();
        Map<String, DeviceInfo> out = new HashMap<>();
        for (DeviceInfo d : deviceInfoMapper.findAll()) {
            if (d == null || d.getDeviceId() == null) {
                continue;
            }
            if (scope != null && !scope.contains(d.getDeviceId())) {
                continue;
            }
            if (!devFilter.isEmpty() && !devFilter.equalsIgnoreCase(d.getDeviceId())) {
                continue;
            }
            if (merchantId != null && !merchantId.isBlank()
                    && !merchantId.trim().equalsIgnoreCase(String.valueOf(d.getMerchantId()))) {
                continue;
            }
            out.put(d.getDeviceId(), d);
        }
        return out;
    }

    private Map<String, String> loadMerchantNames(Collection<DeviceInfo> devices) {
        Set<String> ids = new HashSet<>();
        for (DeviceInfo d : devices) {
            if (d.getMerchantId() != null && !d.getMerchantId().isBlank()) {
                ids.add(d.getMerchantId());
            }
        }
        Map<String, String> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        for (Merchant m : merchantMapper.selectBatchIds(ids)) {
            if (m.getMerchantName() != null && !m.getMerchantName().isBlank()) {
                out.put(m.getMerchantId(), m.getMerchantName());
            }
        }
        return out;
    }

    private static String merchantNameFor(Map<String, String> names, String merchantId) {
        if (names == null || merchantId == null || merchantId.isBlank()) {
            return null;
        }
        String name = names.get(merchantId);
        return name == null || name.isBlank() ? null : name;
    }

    private static boolean contains(String value, String kwLower) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(kwLower);
    }
}

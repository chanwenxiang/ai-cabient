package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.SkuDisplayNames;
import com.aicabinet.trade.support.SkuOnShelf;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 滞销待办（第六轮路A）：按<b>柜 × SKU</b> 粒度算覆盖天数，绝不跨柜聚合
 * （A 柜畅销会掩盖 B 柜压仓，货属商户、调拨成本在商户侧）。
 *
 * <p>覆盖天数 = 当前可售库存 / 日历日均销量（近 14 自然日销量 / 14）。
 * 刻意不用 {@link SalesVelocityService} 的活跃天分母——那是补货 ROP 口径，
 * 剔除零销天会高估日均、低估覆盖，滞销恰恰要把零销天算进去。</p>
 *
 * <p>两条触发腿：① <b>效期腿</b>：覆盖天数 &gt; 剩余保质期（批次最早效期），
 * 即按当前速度卖不完就会过期，提前预警（HIGH）；14 天零销量且有效期批次
 * 同属此腿。② <b>阈值腿</b>：覆盖天数超配置阈值（默认 30 天，0=关此腿）。
 * 只看在架且未商户下架的 SKU（档案非 ACTIVE 或柜×SKU off_shelf_at 非空均不催，账面不清）。</p>
 */
@Service
public class MerchantSlowMoverService {

    public static final String LEVEL_EXPIRY_RISK = "EXPIRY_RISK";
    public static final String LEVEL_SLOW = "SLOW";
    static final int WINDOW_DAYS = 14;
    static final int MAX_ITEMS = 50;
    static final int DEFAULT_COVER_DAYS_THRESHOLD = 30;

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final DeviceSkuInventoryMapper inventoryRepository;
    private final DeviceSkuLotMapper lotRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final SalesVelocityService salesVelocityService;
    private final InventoryLotService inventoryLotService;
    private final SystemConfigService systemConfigService;

    public MerchantSlowMoverService(DeviceSkuInventoryMapper inventoryRepository,
                                    DeviceSkuLotMapper lotRepository,
                                    SkuCatalogMapper skuCatalogRepository,
                                    SalesVelocityService salesVelocityService,
                                    InventoryLotService inventoryLotService,
                                    SystemConfigService systemConfigService) {
        this.inventoryRepository = inventoryRepository;
        this.lotRepository = lotRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.salesVelocityService = salesVelocityService;
        this.inventoryLotService = inventoryLotService;
        this.systemConfigService = systemConfigService;
    }

    /** 滞销条目：coverDays 为 null = 近 14 天零销量（覆盖无穷大）。 */
    public record SlowMoverItem(String deviceId, String skuId, String skuName,
                                long stockQty, int soldQty14d, Double coverDays,
                                Long remainingShelfDays, String level, String detail) {}

    /** 覆盖天数：零销量返回 null（无穷大），库存为 0 返回 0。 */
    static Double coverDays(long stockQty, int soldQty14d) {
        if (stockQty <= 0) {
            return 0.0;
        }
        if (soldQty14d <= 0) {
            return null;
        }
        return stockQty / (soldQty14d / (double) WINDOW_DAYS);
    }

    /**
     * 触发判定：效期腿优先。remainingShelfDays 为 null（无批次效期）只走阈值腿；
     * thresholdDays &lt;= 0 关闭阈值腿（效期腿不受影响）。
     */
    static String classify(long stockQty, int soldQty14d, Long remainingShelfDays,
                           int thresholdDays) {
        if (stockQty <= 0) {
            return null;
        }
        Double cover = coverDays(stockQty, soldQty14d);
        if (remainingShelfDays != null && (cover == null || cover > remainingShelfDays)) {
            return LEVEL_EXPIRY_RISK;
        }
        if (thresholdDays > 0 && (cover == null || cover > thresholdDays)) {
            return LEVEL_SLOW;
        }
        return null;
    }

    @Transactional(readOnly = true)
    public List<SlowMoverItem> slowMovers(Set<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return List.of();
        }
        int threshold = systemConfigService.getInt(
                SystemConfigService.MERCHANT_SLOW_MOVER_COVER_DAYS,
                DEFAULT_COVER_DAYS_THRESHOLD);
        LocalDate today = LocalDate.now(ZONE);

        Map<String, Map<String, Long>> stockByDeviceSku = new HashMap<>();
        Map<String, Boolean> ledgerByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        for (DeviceSkuInventory inv : inventoryRepository.findByIdDeviceIdIn(deviceIds)) {
            // V677：商户端已下架（off_shelf_at 非空）行不进滞销/覆盖天数待办与订阅推送（只跳过取数，账面不动）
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

        Set<String> skuIds = new java.util.HashSet<>();
        stockByDeviceSku.values().forEach(m -> skuIds.addAll(m.keySet()));
        Map<String, SkuCatalog> catalog = new HashMap<>();
        skuCatalogRepository.findAllById(skuIds).forEach(s -> catalog.put(s.getSkuId(), s));

        List<SlowMoverItem> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, Long>> deviceEntry : stockByDeviceSku.entrySet()) {
            String deviceId = deviceEntry.getKey();
            Map<String, SalesVelocityService.SkuVelocity> velocities =
                    salesVelocityService.velocityBySku(deviceId);
            Map<String, Long> remainingBySku = remainingShelfDaysBySku(deviceId, today);
            for (Map.Entry<String, Long> skuEntry : deviceEntry.getValue().entrySet()) {
                String skuId = skuEntry.getKey();
                SkuCatalog sku = catalog.get(skuId);
                if (sku == null || !SkuOnShelf.isOnShelf(sku)) {
                    continue;
                }
                long stock = skuEntry.getValue();
                int sold14 = velocities.getOrDefault(skuId,
                        new SalesVelocityService.SkuVelocity(0, 0, 0, 0)).soldQty14d();
                Long remaining = remainingBySku.get(skuId);
                String level = classify(stock, sold14, remaining, threshold);
                if (level == null) {
                    continue;
                }
                Double cover = coverDays(stock, sold14);
                out.add(new SlowMoverItem(deviceId, skuId, SkuDisplayNames.of(sku),
                        stock, sold14, cover, remaining, level,
                        detail(stock, sold14, cover, remaining, level)));
            }
        }
        out.sort(Comparator
                .comparing((SlowMoverItem i) -> LEVEL_EXPIRY_RISK.equals(i.level()) ? 0 : 1)
                .thenComparing(i -> i.coverDays() == null ? Double.MAX_VALUE : i.coverDays(),
                        Comparator.reverseOrder()));
        return out.size() <= MAX_ITEMS ? out : out.subList(0, MAX_ITEMS);
    }

    /** 每 SKU 最早批次效期的剩余天数（有货批次；无批次/无效期不入表）。 */
    private Map<String, Long> remainingShelfDaysBySku(String deviceId, LocalDate today) {
        Map<String, Long> remaining = new HashMap<>();
        List<DeviceSkuLot> lots = lotRepository.findByDeviceId(deviceId);
        if (lots == null) {
            return remaining;
        }
        for (DeviceSkuLot lot : lots) {
            if (lot.getSkuId() == null || lot.getQuantity() <= 0 || lot.getExpiryDate() == null) {
                continue;
            }
            long days = ChronoUnit.DAYS.between(today, lot.getExpiryDate());
            remaining.merge(lot.getSkuId(), days, Math::min);
        }
        return remaining;
    }

    private static String detail(long stock, int sold14, Double cover,
                                 Long remaining, String level) {
        String coverText = cover == null
                ? "近" + WINDOW_DAYS + "天零销量"
                : "覆盖约" + Math.round(cover) + "天";
        String base = "库存" + stock + "件 · " + coverText + "（" + WINDOW_DAYS + "天售" + sold14 + "件）";
        if (LEVEL_EXPIRY_RISK.equals(level) && remaining != null) {
            return base + " · 剩余保质期" + remaining + "天，按当前速度卖不完将过期，建议促销/调拨/退仓";
        }
        return base + "，建议减少补货、促销或调拨至动销柜";
    }
}

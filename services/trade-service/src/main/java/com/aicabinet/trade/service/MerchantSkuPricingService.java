package com.aicabinet.trade.service;

import com.aicabinet.common.dto.BatchMerchantSkuPriceResultDto;
import com.aicabinet.common.dto.BatchUpdateMerchantSkuPriceRequest;
import com.aicabinet.common.dto.MerchantSkuPriceChangeDto;
import com.aicabinet.common.dto.MerchantSkuPricingDto;
import com.aicabinet.common.dto.UpdateMerchantSkuPriceRequest;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.support.OptimisticLocking;
import com.aicabinet.trade.support.SkuOnShelf;
import com.aicabinet.trade.support.SkuPriceBounds;
import com.aicabinet.trade.support.TimeWindows;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class MerchantSkuPricingService {
    private static final String MERCHANT_SKU_PRICE = "MERCHANT_SKU_PRICE";
    private static final Pattern OVERRIDE_AUDIT =
            Pattern.compile("^base=(\\d+)\\s+override\\s+(null|-?\\d+)\\s*->\\s*(-?\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RESET_AUDIT =
            Pattern.compile("^reset to base (\\d+)\\s*\\(was override (null|-?\\d+)\\)$", Pattern.CASE_INSENSITIVE);

    private final DeviceSkuPriceMapper priceRepository;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final DeviceInfoMapper deviceRepository;
    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final AdminAuditService auditService;
    private final AdminAuditLogMapper auditLogRepository;
    private final MerchantSelfServiceGate merchantSelfServiceGate;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final InventoryLotService inventoryLotService;
    private final DistributedLockService distributedLockService;
    private final SystemConfigService systemConfigService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final MerchantSkuPricingService self;

    public MerchantSkuPricingService(DeviceSkuPriceMapper priceRepository,
                                     DeviceSkuInventoryMapper inventoryRepository,
                                     SkuCatalogMapper skuCatalogRepository,
                                     DeviceInfoMapper deviceRepository,
                                     PermissionService permissionService,
                                     MerchantPortalGuard merchantPortalGuard,
                                     AdminAuditService auditService,
                                     AdminAuditLogMapper auditLogRepository,
                                     MerchantSelfServiceGate merchantSelfServiceGate,
                                     MerchantFeaturePackService merchantFeaturePackService,
                                     InventoryLotService inventoryLotService,
                                     DistributedLockService distributedLockService,
                                     SystemConfigService systemConfigService,
                                     @Lazy MerchantSkuPricingService self) {
        this.priceRepository = priceRepository;
        this.inventoryRepository = inventoryRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.deviceRepository = deviceRepository;
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.auditService = auditService;
        this.auditLogRepository = auditLogRepository;
        this.merchantSelfServiceGate = merchantSelfServiceGate;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.inventoryLotService = inventoryLotService;
        this.distributedLockService = distributedLockService;
        this.systemConfigService = systemConfigService;
        this.self = self;
    }

    /**
     * 读取一次促销策略快照（F1 时段折扣 + 库存清仓折扣）。
     *
     * <p>调用方应在**循环外**调用一次、循环内复用（见 {@link PricingPromoPolicy} 的说明）：
     * 商品目录与结算明细都是逐 SKU 调价，逐 SKU 查配置会把一次查询放大成 N×7 次。
     */
    @Transactional(readOnly = true)
    public PricingPromoPolicy loadPromoPolicy() {
        return PricingPromoPolicy.of(
                systemConfigService.getBoolean(SystemConfigService.PRICING_TIME_WINDOW_ENABLED, false),
                systemConfigService.getInt(SystemConfigService.PRICING_TIME_WINDOW_START_HOUR, 0),
                systemConfigService.getInt(SystemConfigService.PRICING_TIME_WINDOW_END_HOUR, 0),
                systemConfigService.getInt(SystemConfigService.PRICING_TIME_WINDOW_DISCOUNT_PERCENT, 0),
                systemConfigService.getBoolean(SystemConfigService.PRICING_CLEARANCE_ENABLED, false),
                systemConfigService.getInt(SystemConfigService.PRICING_CLEARANCE_STOCK_AGE_DAYS, 0),
                systemConfigService.getInt(SystemConfigService.PRICING_CLEARANCE_DISCOUNT_PERCENT, 0));
    }

    @Transactional(readOnly = true)
    public int resolveUnitPriceCents(String deviceId, SkuCatalog sku) {
        return resolveUnitPriceCents(deviceId, sku, loadPromoPolicy());
    }

    /** 复用同一份策略快照的重载（循环内调用本方法，避免重复查配置）。 */
    @Transactional(readOnly = true)
    public int resolveUnitPriceCents(String deviceId, SkuCatalog sku, PricingPromoPolicy policy) {
        return resolveUnitPriceCents(deviceId, sku, policy, java.time.LocalTime.now().getHour());
    }

    /** 显式传入小时的重载 —— 只为可测：时段判定的时间轴不能靠墙钟去撞。 */
    @Transactional(readOnly = true)
    public int resolveUnitPriceCents(String deviceId, SkuCatalog sku, PricingPromoPolicy policy, int hour) {
        return resolveUnitPriceCents(deviceId, sku, policy, hour, java.time.LocalDate.now());
    }

    /**
     * 显式传入小时与「今天」的重载 —— 时段（小时）与清仓（入库天数）两条时间轴都注入，
     * 判据不靠墙钟去撞。
     */
    @Transactional(readOnly = true)
    public int resolveUnitPriceCents(String deviceId, SkuCatalog sku, PricingPromoPolicy policy,
                                     int hour, java.time.LocalDate today) {
        return resolveUnitPriceCents(deviceId, sku, policy, hour, today, null);
    }

    /**
     * MA-523：允许传入已批量加载的覆盖价（listPricing 场景已用 findByIdDeviceIdIn 一次取全），
     * 避免逐行再查 findByDeviceIdAndSkuId 造成冗余 N+1。{@code preloadedOverride} 为 null 时
     * 回退查库，供单 SKU 的保存/取价路径复用同一份口径（列表「现价」必须与保存响应一致）。
     */
    private int resolveUnitPriceCents(String deviceId, SkuCatalog sku, PricingPromoPolicy policy,
                                      int hour, java.time.LocalDate today, DeviceSkuPrice preloadedOverride) {
        if (sku == null) {
            return 0;
        }
        if (deviceId == null) {
            // 无设备上下文 ⇒ 既无批次（不可能命中清仓）也无覆盖价，只可能命中时段折扣。
            return applyTimeWindowDiscount(sku.getPriceCents(), discountFor(policy, hour));
        }
        // enabled=false 的覆盖价仅保存不参与取价（V350，CB-037 语义 C：预设价择机生效）。
        DeviceSkuPrice override = preloadedOverride != null
                ? preloadedOverride
                : priceRepository.findByDeviceIdAndSkuId(deviceId, sku.getSkuId()).orElse(null);
        int base = (override != null && override.isEnabled()) ? override.getPriceCents() : sku.getPriceCents();
        boolean nearExpiry = inventoryLotService.peekFefoPrimarySellableLot(deviceId, sku.getSkuId())
                .map(lot -> InventoryLotService.isNearExpiryByDate(
                        lot.getExpiryDate(),
                        sku.getNearExpiryDays(),
                        today))
                .orElse(false);
        int priced = pickUnitPriceCents(base, sku.getNearExpiryPriceCents(), nearExpiry);
        // 临期价是人工设定的**绝对促销价**，优先级最高：不叠加时段折扣，也不叠加清仓折扣 ——
        // 否则商户无法预知「临期 + 折上折」后的最终售价。
        if (usesNearExpiryPrice(sku.getNearExpiryPriceCents(), nearExpiry)) {
            return priced;
        }
        // 时段与清仓**取更深者**，不做折上折（同上：售价可预期 > 折扣力度）。
        int percent = Math.max(discountFor(policy, hour),
                clearanceDiscountFor(deviceId, sku, policy, today));
        return applyTimeWindowDiscount(priced, percent);
    }

    /**
     * 清仓折扣比例；不适用时 0。
     *
     * <p>滞销判定看「可售批次中最早入库那一批」的入库天数（见
     * {@link InventoryLotService#oldestSellableLotCreatedAt}）。无批次账本 / 无可售批次 /
     * 入库时间为空 ⇒ 返回 0（不清仓），与 {@link PricingPromoPolicy} 的 fail-closed 归一化同向。
     */
    private int clearanceDiscountFor(String deviceId, SkuCatalog sku, PricingPromoPolicy policy,
                                     java.time.LocalDate today) {
        if (policy == null || !policy.clearanceEnabled()) {
            return 0;
        }
        return inventoryLotService.oldestSellableLotCreatedAt(deviceId, sku.getSkuId())
                .map(createdAt -> InventoryLotService.stockAgeDays(createdAt, today))
                .map(policy::clearanceDiscountAt)
                .orElse(0);
    }

    private static int discountFor(PricingPromoPolicy policy, int hour) {
        return policy == null ? 0 : policy.discountPercentAt(hour);
    }

    /**
     * 定价结果（C4）：单价 + 是否临期绝对价 + 每件临期折扣额（原价−夹取后临期价）。
     * 结算据 {@code nearExpiryApplied} 禁止再叠会员/活动折扣（券可叠），
     * {@code nearExpiryDiscountPerUnitCents} 落订单行留痕。
     */
    public record PriceQuote(int unitPriceCents, boolean nearExpiryApplied,
                             int nearExpiryDiscountPerUnitCents) {}

    /** 带临期标记的取价（结算/快照用）；口径与 {@link #resolveUnitPriceCents(String, SkuCatalog)} 一致。 */
    @Transactional(readOnly = true)
    public PriceQuote resolveUnitPriceQuote(String deviceId, SkuCatalog sku) {
        return resolveUnitPriceQuote(deviceId, sku, loadPromoPolicy());
    }

    /** 复用策略快照的 Quote 重载（目录循环内调用，避免逐 SKU 查配置）。 */
    @Transactional(readOnly = true)
    public PriceQuote resolveUnitPriceQuote(String deviceId, SkuCatalog sku, PricingPromoPolicy policy) {
        if (sku == null) {
            return new PriceQuote(0, false, 0);
        }
        int hour = java.time.LocalTime.now().getHour();
        java.time.LocalDate today = TimeWindows.now();
        if (deviceId == null) {
            return new PriceQuote(
                    applyTimeWindowDiscount(sku.getPriceCents(), discountFor(policy, hour)), false, 0);
        }
        DeviceSkuPrice override = priceRepository.findByDeviceIdAndSkuId(deviceId, sku.getSkuId())
                .orElse(null);
        int base = (override != null && override.isEnabled()) ? override.getPriceCents() : sku.getPriceCents();
        boolean nearExpiry = inventoryLotService.peekFefoPrimarySellableLot(deviceId, sku.getSkuId())
                .map(lot -> InventoryLotService.isNearExpiryByDate(
                        lot.getExpiryDate(), sku.getNearExpiryDays(), today))
                .orElse(false);
        if (usesNearExpiryPrice(sku.getNearExpiryPriceCents(), nearExpiry)) {
            int clamped = clampNearExpiryPriceCents(base, sku.getNearExpiryPriceCents());
            return new PriceQuote(clamped, true, Math.max(0, base - clamped));
        }
        return new PriceQuote(resolveUnitPriceCents(deviceId, sku, policy, hour, today, override),
                false, 0);
    }

    /**
     * C4 临期价夹取：不得高于原价（防反向涨价）、不得低于 1 分。
     * 成本下限不设——2026-10-14 已拍板否决成本硬线（见 SkuPriceBounds），清仓打穿成本须放行。
     */
    static int clampNearExpiryPriceCents(int basePriceCents, int nearExpiryPriceCents) {
        int upper = Math.max(1, basePriceCents);
        return Math.min(upper, Math.max(1, nearExpiryPriceCents));
    }

    /**
     * 临期价优先：FEFO 首批可售批次处于临期窗口且配置了临期价时使用夹取后的临期价（C4）。
     */
    static int pickUnitPriceCents(int catalogOrOverridePrice, Integer nearExpiryPriceCents, boolean primaryLotNearExpiry) {
        return usesNearExpiryPrice(nearExpiryPriceCents, primaryLotNearExpiry)
                ? clampNearExpiryPriceCents(catalogOrOverridePrice, nearExpiryPriceCents)
                : catalogOrOverridePrice;
    }

    /** 是否按临期价成交 —— 判定条件的**唯一来源**，定价链与「是否叠加时段折扣」共用。 */
    static boolean usesNearExpiryPrice(Integer nearExpiryPriceCents, boolean primaryLotNearExpiry) {
        return primaryLotNearExpiry && nearExpiryPriceCents != null && nearExpiryPriceCents > 0;
    }

    /**
     * 按比例下调价格，向下取整（对商户有利，不会多折），并保底 1 分。
     *
     * <p>入参是**生效的促销折扣比例**（时段与清仓取更深者，见
     * {@link #resolveUnitPriceCents(String, SkuCatalog, PricingPromoPolicy, int, java.time.LocalDate)}）；
     * 本方法只管「一个比例怎么落到分」，不关心比例来自哪个维度。
     *
     * <p>比例 ≤0 或 ≥100 一律原价返回（fail-closed，见 {@link PricingPromoPolicy#of}）。
     */
    static int applyTimeWindowDiscount(int priceCents, int discountPercent) {
        if (priceCents <= 0 || discountPercent <= 0 || discountPercent >= 100) {
            return priceCents;
        }
        return (int) Math.max(1L, (long) priceCents * (100 - discountPercent) / 100);
    }

    @Transactional(readOnly = true)
    public List<MerchantSkuPricingDto> listPricing(Long userId, String deviceId) {
        permissionService.requirePermission(userId, "merchant:pricing:view");
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowedDevices = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (allowedDevices != null && allowedDevices.isEmpty()) {
            return List.of();
        }
        if (deviceId != null && !deviceId.isBlank()) {
            merchantFeaturePackService.requireDevicePack(userId, deviceId.trim(), MerchantFeaturePacks.BIZ);
        }
        List<DeviceInfo> devices = merchantFeaturePackService.allowedDevicesForPack(userId, MerchantFeaturePacks.BIZ).stream()
                .filter(d -> deviceId == null || deviceId.isBlank() || deviceId.trim().equals(d.getDeviceId()))
                .toList();
        if (devices.isEmpty()) {
            return List.of();
        }
        Set<String> deviceIds = devices.stream().map(DeviceInfo::getDeviceId).collect(Collectors.toSet());
        Map<String, String> deviceNames = devices.stream()
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, DeviceInfo::getDeviceName, (a, b) -> a, java.util.HashMap::new));
        Map<String, Map<String, DeviceSkuPrice>> overrideByDevice = priceRepository.findByIdDeviceIdIn(deviceIds)
                .stream()
                .collect(Collectors.groupingBy(p -> p.getId().getDeviceId(),
                        Collectors.toMap(p -> p.getId().getSkuId(), p -> p, (a, b) -> a, java.util.HashMap::new)));

        // MA-523：列表「现价」与保存响应共用同一份促销策略快照，保证口径一致（否则保存后跳变）。
        PricingPromoPolicy policy = loadPromoPolicy();
        List<MerchantSkuPricingDto> rows = new ArrayList<>();
        for (String devId : deviceIds) {
            rows.addAll(buildPricingRowsForDevice(devId, deviceNames, overrideByDevice, policy));
        }
        rows.sort(Comparator
                .comparing(MerchantSkuPricingDto::deviceId)
                .thenComparing(MerchantSkuPricingDto::skuName));
        return rows;
    }

    private List<MerchantSkuPricingDto> buildPricingRowsForDevice(
            String deviceId,
            Map<String, String> deviceNames,
            Map<String, Map<String, DeviceSkuPrice>> overrideByDevice,
            PricingPromoPolicy policy) {
        List<DeviceSkuInventory> invRows = inventoryRepository.findByIdDeviceId(deviceId);
        Set<String> skuIds = invRows.stream().map(r -> r.getId().getSkuId()).collect(Collectors.toSet());
        if (skuIds.isEmpty()) {
            return List.of();
        }
        Map<String, SkuCatalog> skuMap = skuCatalogRepository.findAllById(skuIds).stream()
                .filter(SkuOnShelf::isOnShelf)
                .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a, java.util.HashMap::new));
        Map<String, Integer> qtyBySku = resolveSellableQtyBySku(deviceId, invRows, skuIds);
        // V677：商户端下架标记（off_shelf_at 非空）——已下架行仍留在定价页（可改价、可上架），
        // 但带状态徽标；可售判定入口（消费者目录/补货建议等）另行排除，不靠本列表。
        Map<String, String> offShelfScopeBySku = new HashMap<>();
        for (DeviceSkuInventory inv : invRows) {
            if (inv != null && inv.isOffShelf() && inv.getSkuId() != null) {
                offShelfScopeBySku.put(inv.getSkuId(), inv.getOffShelfScope());
            }
        }
        Map<String, DeviceSkuPrice> overrides = overrideByDevice.getOrDefault(deviceId, Map.of());
        // MA-523：列表「现价」必须与保存响应同源走 resolveUnitPriceCents——过滤 enabled=false
        // 的覆盖价、并计入临期/时段/清仓折扣；旧口径只取 override?.priceCents:sku.priceCents，
        // 保存后前端用响应覆盖行会出现价格跳变、刷新又回弹（CB-037 差异化定价口径）。
        // 传入已批量加载的 override，避免每行再查一次 findByDeviceIdAndSkuId。
        int hour = java.time.LocalTime.now().getHour();
        // MA-523 / S4②：业务日走 TimeWindows 单源（Asia/Shanghai），禁止裸 LocalDate.now()
        // 新增时区敏感调用——否则 check-bare-localdate 棘轮基线 1 被顶到 2。
        java.time.LocalDate today = TimeWindows.now();
        List<MerchantSkuPricingDto> rows = new ArrayList<>();
        for (String skuId : skuIds) {
            SkuCatalog sku = skuMap.get(skuId);
            if (sku == null) {
                continue;
            }
            DeviceSkuPrice override = overrides.get(skuId);
            int effective = resolveUnitPriceCents(deviceId, sku, policy, hour, today, override);
            rows.add(new MerchantSkuPricingDto(
                    deviceId,
                    deviceNames.getOrDefault(deviceId, deviceId),
                    skuId,
                    sku.getSkuName(),
                    sku.getPriceCents(),
                    override != null ? override.getPriceCents() : null,
                    effective,
                    SkuPriceBounds.minAllowedPrice(sku),
                    SkuPriceBounds.maxAllowedPrice(sku),
                    qtyBySku.getOrDefault(skuId, 0),
                    override != null ? override.getUpdatedAt() : null,
                    sku.getImageUrl(),
                    sku.getBarcode(),
                    override != null ? override.getVersion() : 0L,
                    // 第六轮路B：每支成本（purchaseCostCents 为每件价，必须折支，见 SkuCatalog 注释）
                    sku.unitCostPerPieceCents(),
                    offShelfScopeBySku.containsKey(skuId),
                    offShelfScopeBySku.get(skuId)
            )); 
        }
        return rows;
    }

    /**
     * 可售量按 <b>SKU 级</b>判据取（D28-A6）：只有这个 SKU 进过批次账本才以账本可售为准，
     * 没进过的回退 {@code device_sku_inventory.quantity}。
     * 🔴 禁止 {@code deviceUsesLotLedger} 设备级一刀切——会把同柜从未进账本的 SKU 读成 0，
     * 与库存页/补货建议量数字打架。
     */
    private Map<String, Integer> resolveSellableQtyBySku(String deviceId,
                                                         List<DeviceSkuInventory> invRows,
                                                         Set<String> skuIds) {
        Set<String> lotSkus = inventoryLotService.lotLedgerSkuIds(deviceId);
        Map<String, Integer> ledgerQty = lotSkus.isEmpty()
                ? Map.of()
                : inventoryLotService.sellableQtyBySku(deviceId);
        Map<String, Integer> bookQty = new HashMap<>();
        for (DeviceSkuInventory row : invRows) {
            bookQty.merge(row.getId().getSkuId(), row.getQuantity(), Integer::sum);
        }
        Map<String, Integer> qtyBySku = new HashMap<>();
        for (String skuId : skuIds) {
            qtyBySku.put(skuId, lotSkus.contains(skuId)
                    ? ledgerQty.getOrDefault(skuId, 0)
                    : bookQty.getOrDefault(skuId, 0));
        }
        return qtyBySku;
    }

    @Transactional
    public MerchantSkuPricingDto updatePricing(Long userId, String skuId,
                                             UpdateMerchantSkuPriceRequest request) {
        return updatePricing(userId, skuId, request, false);
    }

    /**
     * V677 批量改价专用入口（经 {@code self} Spring 代理调用，独立事务）：
     * {@code skipIfOffShelf=true} 时在<b>事务内</b>复核柜×SKU 下架标记，已下架则返回 {@code null}
     * （未改价、未写审计、无副作用），消除批前快照到落库之间的并发窗口。
     * 单行 {@link #updatePricing(Long, String, UpdateMerchantSkuPriceRequest)} 传 false，仍允许改已下架行（为上架做准备）。
     */
    @Transactional
    public MerchantSkuPricingDto updatePricing(Long userId, String skuId,
                                             UpdateMerchantSkuPriceRequest request,
                                             boolean skipIfOffShelf) {
        permissionService.requirePermission(userId, "merchant:pricing:edit");
        merchantPortalGuard.requireAccess(userId);
        merchantSelfServiceGate.requirePricingEdit(userId);
        if (request.deviceId() == null || request.deviceId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        String deviceId = request.deviceId().trim();
        return runWithSkuPriceLock(deviceId, skuId,
                () -> doUpdatePricing(userId, skuId, deviceId, request, skipIfOffShelf));
    }

    /** 批量调价单批上限：勾选多柜同价的正常量级，防一次请求放大成无界写。 */
    static final int BATCH_PRICING_MAX_ITEMS = 200;

    /**
     * 商户批量调价（第四轮 B2）。
     *
     * <p><b>不加 {@code @Transactional}</b>：逐条经 {@code self.updatePricing} 各自开事务落库，
     * 单条失败（越界/版本冲突/无柜机权限）在事务外捕获成逐条结果，不污染其余条目，
     * 也避开「同事务内 catch 后 rollback-only」纪律。权限/商户范围/功能包校验与单条同源：
     * 入口先验 {@code merchant:pricing:edit} + 门户 + 改价开关，每条再由 updatePricing
     * 验该柜机功能包范围（requireDevicePack），越权柜机只失败该条。
     * 幂等见 doUpdatePricing 的 unchanged 分支：同价重放回现行行不重复审计。
     */
    public BatchMerchantSkuPriceResultDto updatePricingBatch(Long userId,
                                                             BatchUpdateMerchantSkuPriceRequest request) {
        permissionService.requirePermission(userId, "merchant:pricing:edit");
        merchantPortalGuard.requireAccess(userId);
        merchantSelfServiceGate.requirePricingEdit(userId);
        List<BatchUpdateMerchantSkuPriceRequest.Item> items =
                request == null ? null : request.items();
        if (items == null || items.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要调价的柜机商品");
        }
        if (items.size() > BATCH_PRICING_MAX_ITEMS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单批最多调价 " + BATCH_PRICING_MAX_ITEMS + " 条，请分批提交");
        }
        List<BatchMerchantSkuPriceResultDto.ItemResult> results = new ArrayList<>(items.size());
        Set<String> seen = new HashSet<>();
        int success = 0;
        int skipped = 0;
        for (BatchUpdateMerchantSkuPriceRequest.Item item : items) {
            String deviceId = item == null ? null : normalize(item.deviceId());
            String skuId = item == null ? null : normalize(item.skuId());
            if (deviceId == null || skuId == null) {
                results.add(BatchMerchantSkuPriceResultDto.ItemResult.fail(
                        deviceId, skuId, HttpStatus.BAD_REQUEST.value(), "柜机或商品不能为空"));
                continue;
            }
            if (!seen.add(deviceId + "::" + skuId)) {
                results.add(BatchMerchantSkuPriceResultDto.ItemResult.fail(
                        deviceId, skuId, HttpStatus.BAD_REQUEST.value(), "同一柜机商品在本批重复提交"));
                continue;
            }
            try {
                // V677：已下架行跳过批量改价（下架态允许单行改价为上架做准备，但批量同价不覆盖已下架行）。
                // 跳过复核下沉在 self.updatePricing 的独立事务内（doUpdatePricing skipIfOffShelf 分支）：
                // 批前快照与落库之间被并发下架的行同样会被跳过；归属校验在事务内先验 fail-closed。
                MerchantSkuPricingDto updated = self.updatePricing(userId, skuId,
                        new UpdateMerchantSkuPriceRequest(deviceId, item.priceCents(), item.expectedVersion()),
                        true);
                if (updated == null) {
                    results.add(BatchMerchantSkuPriceResultDto.ItemResult.skippedOffShelf(deviceId, skuId));
                    skipped++;
                    continue;
                }
                results.add(BatchMerchantSkuPriceResultDto.ItemResult.ok(deviceId, skuId, updated));
                success++;
            } catch (ResponseStatusException e) {
                results.add(BatchMerchantSkuPriceResultDto.ItemResult.fail(
                        deviceId, skuId, e.getStatusCode().value(),
                        e.getReason() == null || e.getReason().isBlank() ? "保存失败" : e.getReason()));
            } catch (RuntimeException e) {
                results.add(BatchMerchantSkuPriceResultDto.ItemResult.fail(
                        deviceId, skuId, HttpStatus.INTERNAL_SERVER_ERROR.value(), "保存失败，请重试"));
            }
        }
        return new BatchMerchantSkuPriceResultDto(results, success, results.size() - success - skipped, skipped);
    }

    private MerchantSkuPricingDto doUpdatePricing(Long userId, String skuId, String deviceId,
                                                  UpdateMerchantSkuPriceRequest request,
                                                  boolean skipIfOffShelf) {
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.BIZ);
        SkuCatalog sku = skuCatalogRepository.findById(skuId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SKU_NOT_FOUND));
        DeviceInfo device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        // M2：入口 any-商户开关只作早失败；落库前按该柜所属商户复核开关，
        // 防多商户账号借已开启商户的开关改未开启商户柜机的价（批量逐条同此路径）。
        merchantSelfServiceGate.requirePricingEditForMerchant(userId, device.getMerchantId());

        // V677：定价响应与批量跳过同一份真实台账标记（不能恒 false 把「已下架」徽标刷没）；
        // 批量 skipIfOffShelf 在归属/商户开关校验之后、任何改价写入之前复核，跳过则零写入零审计返回 null。
        DeviceSkuInventory invRow = inventoryRepository
                .findById(new com.aicabinet.trade.domain.DeviceSkuInventoryId(deviceId, skuId))
                .orElse(null);
        if (skipIfOffShelf && invRow != null && invRow.isOffShelf()) {
            return null;
        }
        boolean offShelf = invRow != null && invRow.isOffShelf();

        Integer newPrice = request.priceCents();
        DeviceSkuPriceId priceId = new DeviceSkuPriceId(deviceId, skuId);
        Optional<DeviceSkuPrice> existing = priceRepository.findByDeviceIdAndSkuIdForUpdate(deviceId, skuId);
        Integer oldOverride = existing.map(DeviceSkuPrice::getPriceCents).orElse(null);

        // 第四轮 B2 幂等：目标价与现行已启用覆盖价相同（或本无覆盖价又取消覆盖）时直接回现行行，
        // 不重复落库/写审计/涨版本——批量调价超时重试同一批、或单条失焦重复保存都安全。
        // enabled=false 的预设价同值不算幂等命中：商户改价语义是「改价即启用」，必须走落库启用。
        boolean unchanged = (newPrice == null && existing.isEmpty())
                || (newPrice != null && existing.isPresent() && existing.get().isEnabled()
                        && existing.get().getPriceCents() == newPrice);
        if (!unchanged && existing.isPresent()) {
            requireMatchingExpectedVersion(request.expectedVersion(), existing.get().getVersion());
        }

        if (unchanged) {
            // 落到下方统一组装 DTO（saved 重查现行行）
        } else if (newPrice == null) {
            existing.ifPresent(priceRepository::delete);
            auditService.appendLog(userId, MERCHANT_SKU_PRICE, "SKU_PRICE", deviceId + ":" + skuId,
                    formatPriceChangeAuditDetail(sku.getPriceCents(), oldOverride, null));
        } else {
            SkuPriceBounds.validatePrice(sku, newPrice);
            DeviceSkuPrice row = existing.orElseGet(DeviceSkuPrice::new);
            row.setId(priceId);
            if (existing.isEmpty()) {
                row.setVersion(0);
            } else {
                row.setVersion(request.expectedVersion());
            }
            row.setPriceCents(newPrice);
            // 商户端改价即启用（行为不变）；「预设价暂不生效」是 admin 侧能力（CB-037 语义 C）
            row.setEnabled(true);
            row.setUpdatedByUserId(userId);
            priceRepository.save(row);
            auditService.appendLog(userId, MERCHANT_SKU_PRICE, "SKU_PRICE", deviceId + ":" + skuId,
                    formatPriceChangeAuditDetail(sku.getPriceCents(), oldOverride, newPrice));
        }

        // SKU 级判据（D28-A6）：只有本 SKU 建过批次账才以账本可售为准，否则回退账面
        int qty = inventoryLotService.lotLedgerSkuIds(deviceId).contains(skuId)
                ? inventoryLotService.sellableQuantity(deviceId, skuId)
                : inventoryRepository.findByIdDeviceId(deviceId).stream()
                        .filter(r -> skuId.equals(r.getId().getSkuId()))
                        .mapToInt(DeviceSkuInventory::getQuantity)
                        .sum();
        Optional<DeviceSkuPrice> saved = priceRepository.findByDeviceIdAndSkuId(deviceId, skuId);
        return new MerchantSkuPricingDto(
                deviceId,
                device.getDeviceName(),
                skuId,
                sku.getSkuName(),
                sku.getPriceCents(),
                saved.map(DeviceSkuPrice::getPriceCents).orElse(null),
                self.resolveUnitPriceCents(deviceId, sku),
                SkuPriceBounds.minAllowedPrice(sku),
                SkuPriceBounds.maxAllowedPrice(sku),
                qty,
                saved.map(DeviceSkuPrice::getUpdatedAt).orElse(null),
                sku.getImageUrl(),
                sku.getBarcode(),
                saved.map(DeviceSkuPrice::getVersion).orElse(0L),
                sku.unitCostPerPieceCents(),
                offShelf,
                offShelf ? invRow.getOffShelfScope() : null
        );
    }

    @Transactional(readOnly = true)
    public List<MerchantSkuPriceChangeDto> listPriceHistory(Long userId, String deviceId, String skuId) {
        permissionService.requirePermission(userId, "merchant:pricing:view");
        merchantPortalGuard.requireAccess(userId);
        String requestedDeviceId = normalize(deviceId);
        String requestedSkuId = normalize(skuId);
        Set<String> allowedDeviceIds = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.BIZ);
        if (requestedDeviceId != null) {
            merchantFeaturePackService.requireDevicePack(
                    userId, requestedDeviceId, MerchantFeaturePacks.BIZ);
        }
        // MA-530：过滤条件下推 SQL（action + 目标柜机集），不再「全局取 200 条再内存过滤」——
        // 否则大商户/大平台下本商户的调价记录被全局最新 200 条挤掉，出现「暂无记录」假空。
        Set<String> scopeDeviceIds = requestedDeviceId != null
                ? Set.of(requestedDeviceId)
                : allowedDeviceIds;
        return auditLogRepository.findPriceHistoryByDevices(MERCHANT_SKU_PRICE, scopeDeviceIds, 200).stream()
                .filter(l -> MERCHANT_SKU_PRICE.equals(l.getAction()))
                .filter(l -> priceHistoryTargetMatches(
                        l.getTargetId(), requestedDeviceId, requestedSkuId, allowedDeviceIds))
                .limit(50)
                .map(l -> {
                    String[] parts = splitPriceHistoryTarget(l.getTargetId());
                    String dev = parts == null ? null : parts[0];
                    String sku = parts == null ? null : parts[1];
                    return new MerchantSkuPriceChangeDto(
                            dev, sku, displayPriceHistoryDetail(l.getDetail()), l.getCreatedAt());
                })
                .toList();
    }

    static String[] splitPriceHistoryTarget(String targetId) {
        if (targetId == null) {
            return null;
        }
        int separator = targetId.indexOf(':');
        if (separator <= 0 || separator == targetId.length() - 1) {
            return null;
        }
        return new String[] { targetId.substring(0, separator), targetId.substring(separator + 1) };
    }

    static String formatPriceChangeAuditDetail(Integer baseCents, Integer oldOverride, Integer newOverride) {
        int base = baseCents == null ? 0 : baseCents;
        if (newOverride == null) {
            if (oldOverride == null) {
                return "取消覆盖，恢复基准 " + yuanLabel(base);
            }
            return "取消覆盖，恢复基准 " + yuanLabel(base) + "（原覆盖 " + yuanLabel(oldOverride) + "）";
        }
        String from = oldOverride == null ? "无" : yuanLabel(oldOverride);
        return "覆盖价 " + from + " → " + yuanLabel(newOverride) + "（基准 " + yuanLabel(base) + "）";
    }

    static String displayPriceHistoryDetail(String raw) {
        if (raw == null || raw.isBlank()) {
            return "暂无明细";
        }
        String trimmed = raw.trim();
        Matcher override = OVERRIDE_AUDIT.matcher(trimmed);
        if (override.matches()) {
            Integer from = parseAuditCents(override.group(2));
            return formatPriceChangeAuditDetail(
                    Integer.parseInt(override.group(1)), from, Integer.parseInt(override.group(3)));
        }
        Matcher reset = RESET_AUDIT.matcher(trimmed);
        if (reset.matches()) {
            Integer from = parseAuditCents(reset.group(2));
            return formatPriceChangeAuditDetail(Integer.parseInt(reset.group(1)), from, null);
        }
        return trimmed;
    }

    private static Integer parseAuditCents(String token) {
        if (token == null || token.isBlank() || "null".equalsIgnoreCase(token.trim())) {
            return null;
        }
        return Integer.parseInt(token.trim());
    }

    /** 整数分 → 元标签（整数拆分，禁止 {@code cents / 100.0} 浮点除法进展示）。 */
    private static String yuanLabel(int cents) {
        long abs = Math.abs((long) cents);
        return (cents < 0 ? "-¥" : "¥") + (abs / 100) + "." + String.format("%02d", abs % 100);
    }

    /**
     * 覆盖价已存在时必须带 expectedVersion，且与当前行一致，否则 409。
     */
    static void requireMatchingExpectedVersion(Long expectedVersion, long actualVersion) {
        OptimisticLocking.requireMatchingExpectedVersion(expectedVersion, actualVersion);
    }

    static boolean priceHistoryTargetMatches(String targetId,
                                             String requestedDeviceId,
                                             String requestedSkuId,
                                             Set<String> allowedDeviceIds) {
        if (targetId == null) {
            return false;
        }
        int separator = targetId.indexOf(':');
        if (separator <= 0 || separator == targetId.length() - 1) {
            return false;
        }
        String targetDeviceId = targetId.substring(0, separator);
        String targetSkuId = targetId.substring(separator + 1);
        if (allowedDeviceIds != null && !allowedDeviceIds.contains(targetDeviceId)) {
            return false;
        }
        if (requestedDeviceId != null && !requestedDeviceId.equals(targetDeviceId)) {
            return false;
        }
        return requestedSkuId == null || requestedSkuId.equals(targetSkuId);
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    // 限价规则已上移至 SkuPriceBounds（V350，CB-037）：商户端与 admin 共用同一套
    // min/max/validate，防止两处漂移（历史落差：商户端有校验、admin 无校验）。

    static String skuPriceLockKey(String deviceId, String skuId) {
        return "merchant:sku-price:" + deviceId + ":" + skuId;
    }

    private <T> T runWithSkuPriceLock(String deviceId, String skuId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(skuPriceLockKey(deviceId, skuId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "商品价格调整处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(skuPriceLockKey(deviceId, skuId));
        }
    }

}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.ReplenishmentRoute;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.domain.ReplenishmentTaskLine;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.mapper.ReplenishmentRouteMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskLineMapper;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.DeviceLocationSupport;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.support.SkuDisplayNames;
import com.aicabinet.trade.support.SkuOnShelf;
import com.aicabinet.trade.support.SkuStockLevel;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 商户门户库存 / 临期 / 货道差异 / 补货列表（原 MerchantPortalService inventory 簇）。
 * Pass 3F：从神类拆出，门面仍可委托本类。
 */
@Service
public class MerchantInventoryPortalService {

    private static final String MERCHANT_INVENTORY_VIEW = "merchant:inventory:view";
    private static final String MERCHANT_REPLENISHMENT_VIEW = "merchant:replenishment:view";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_PENDING = "PENDING";

    private final PermissionService permissionService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final DeviceSkuInventoryMapper inventoryRepository;
    private final InventoryLotService inventoryLotService;
    private final PullOffTaskMapper pullOffTaskRepository;
    private final DeviceSlotService deviceSlotService;
    private final ReplenishmentTaskMapper replenishmentTaskRepository;
    private final ReplenishmentTaskLineMapper replenishmentTaskLineRepository;
    private final ReplenishmentRouteMapper replenishmentRouteRepository;
    private final DeviceInfoMapper deviceRepository;
    private final FileAttachmentService fileAttachmentService;
    private final SkuCatalogMapper skuCatalogMapper;
    private final com.aicabinet.trade.mapper.WarehouseOutboundMapper outboundRepository;
    private final com.aicabinet.trade.mapper.WarehouseOutboundLineMapper outboundLineRepository;
    private final com.aicabinet.trade.mapper.WarehouseInventoryMapper warehouseInventoryRepository;

    public MerchantInventoryPortalService(PermissionService permissionService,
                                          MerchantPortalGuard merchantPortalGuard,
                                          MerchantFeaturePackService merchantFeaturePackService,
                                          DeviceSkuInventoryMapper inventoryRepository,
                                          InventoryLotService inventoryLotService,
                                          PullOffTaskMapper pullOffTaskRepository,
                                          DeviceSlotService deviceSlotService,
                                          ReplenishmentTaskMapper replenishmentTaskRepository,
                                          ReplenishmentTaskLineMapper replenishmentTaskLineRepository,
                                          ReplenishmentRouteMapper replenishmentRouteRepository,
                                          DeviceInfoMapper deviceRepository,
                                          FileAttachmentService fileAttachmentService,
                                          SkuCatalogMapper skuCatalogMapper,
                                          com.aicabinet.trade.mapper.WarehouseOutboundMapper outboundRepository,
                                          com.aicabinet.trade.mapper.WarehouseOutboundLineMapper outboundLineRepository,
                                          com.aicabinet.trade.mapper.WarehouseInventoryMapper warehouseInventoryRepository) {
        this.permissionService = permissionService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.inventoryRepository = inventoryRepository;
        this.inventoryLotService = inventoryLotService;
        this.pullOffTaskRepository = pullOffTaskRepository;
        this.deviceSlotService = deviceSlotService;
        this.replenishmentTaskRepository = replenishmentTaskRepository;
        this.replenishmentTaskLineRepository = replenishmentTaskLineRepository;
        this.replenishmentRouteRepository = replenishmentRouteRepository;
        this.deviceRepository = deviceRepository;
        this.fileAttachmentService = fileAttachmentService;
        this.skuCatalogMapper = skuCatalogMapper;
        this.outboundRepository = outboundRepository;
        this.outboundLineRepository = outboundLineRepository;
        this.warehouseInventoryRepository = warehouseInventoryRepository;
    }

    /**
     * 商户库存台账全量列表。
     * <p>
     * 🔴 刻意不按 sku_catalog.status 过滤（2026-10-30 拍板）：下架只改商品档案，不级联清
     * 柜×商品台账行，实货还在柜里——过滤会让库存凭空消失。与设备详情的「在架商品」列表
     * （{@code DeviceSlotService.getDeviceDetail} 只收 ACTIVE）是两种用途，别顺手对齐。
     * 缺货/低库存/补货建议另一条路（{@code lowStockPredicate}、{@code WarehouseService}
     * 建议腿）才只看在架 SKU。
     * <p>
     * 注意：本接口当前无前端消费者；若日后接列表页，需要先给 DTO 补 sku 状态字段，
     * 才能把下架行灰标成「已下架」，否则前端无法区分。
     */
    @Transactional(readOnly = true)
    public List<DeviceInventoryDto> listInventory(Long userId, String deviceId, boolean lowStockOnly) {
        permissionService.requirePermission(userId, MERCHANT_INVENTORY_VIEW);
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.FIELD);
        if (allowed != null && allowed.isEmpty()) {
            return List.of();
        }

        List<DeviceSkuInventory> rows;
        if (deviceId != null && !deviceId.isBlank()) {
            String dev = deviceId.trim();
            if (allowed != null && !allowed.contains(dev)) {
                return List.of();
            }
            rows = inventoryRepository.findByIdDeviceId(dev);
        } else if (allowed != null) {
            // 🔴 MA-298（B13：上限设在过滤之前）：范围受限时必须**先按范围取行**，低库存判据
            // 留给下面的 SkuStockLevel 分支。原写法是 lowStockOnly 走 findLowStockLimit(500)
            // 这个**全局**窗口、再在下面 filter(inDeviceScope) —— 别家低库存行占到 500 条时
            // 自家的行被挤出窗口，界面显示「没有低库存」而实际有货要补。
            // 因此「范围分支」必须排在 lowStockOnly 之前（门禁 check-workbench-scope-pushdown
            // 钉的就是这个顺序，别调回去）。
            // 刻意不用 findLowStockByDeviceIds：那条 SQL 多一层「仅 DEPLOYED」生命周期过滤、
            // 且自带 LIMIT 500，两处都会改变可见行（IDLE/INBOUND 柜机在本方法的全量台账分支
            // 里本来就看得到）。同一端点两条分支只该差「库存档位」，不该差生命周期口径。
            rows = inventoryRepository.findByIdDeviceIdIn(allowed);
        } else if (lowStockOnly) {
            rows = inventoryRepository.findLowStockLimit(500);
        } else {
            rows = inventoryRepository.findAllLimit(2000);
        }

        Map<String, Set<String>> ledgerSkusByDevice = new HashMap<>();
        Map<String, Map<String, Integer>> sellableByDevice = new HashMap<>();
        // 「低库存」面只收在架 SKU（2026-10-30 拍板）：下架行可能仍压账面、清零后会被读成缺货。
        // 全量台账列表（lowStockOnly=false）刻意不过滤——见本方法 javadoc，别顺手对齐。
        Set<String> skuIdsForCatalog = rows.stream()
                .map(i -> i.getId().getSkuId())
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<String> onShelf = new HashSet<>();
        Map<String, String> unitBySku = new HashMap<>();
        if (!skuIdsForCatalog.isEmpty()) {
            for (SkuCatalog sku : skuCatalogMapper.selectList(
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<SkuCatalog>lambdaQuery()
                            // 只取判在架与补单位要的三列：全量台账最多 2000 行，避免把整张 SKU 档案拉回来
                            .select(SkuCatalog::getSkuId, SkuCatalog::getStatus, SkuCatalog::getUnit)
                            .in(SkuCatalog::getSkuId, skuIdsForCatalog))) {
                if (sku == null || sku.getSkuId() == null) {
                    continue;
                }
                if (SkuOnShelf.isOnShelf(sku)) {
                    onShelf.add(sku.getSkuId());
                }
                if (sku.getUnit() != null && !sku.getUnit().isBlank()) {
                    unitBySku.put(sku.getSkuId(), sku.getUnit().trim());
                }
            }
        }
        // V677：商户端已下架（off_shelf_at 非空）的柜×商品键集，低库存面排除（全量台账列表刻意保留）
        Set<String> offShelfKeys = rows.stream()
                .filter(i -> i.getId() != null && i.isOffShelf())
                .map(i -> i.getId().getDeviceId() + "::" + i.getId().getSkuId())
                .collect(Collectors.toSet());
        return rows.stream()
                .filter(i -> inDeviceScope(allowed, i.getId().getDeviceId()))
                .map(i -> {
                    String dev = i.getId().getDeviceId();
                    // 🔴 已建账按 SKU 粒度判断（与 DeviceSlotService.toInventoryDto 同一条
                    // SkuStockLevel 口径）：设备级 deviceUsesLotLedger 会把「从未进过账本」的
                    // SKU 读成 0——账面有货却显示缺货（2026-10-27 雪碧实测：inventory=2、账本零行）。
                    Set<String> lotSkus = ledgerSkusByDevice.computeIfAbsent(
                            dev, inventoryLotService::lotLedgerSkuIds);
                    Map<String, Integer> sellableBySku = lotSkus.contains(i.getId().getSkuId())
                            ? sellableByDevice.computeIfAbsent(dev, inventoryLotService::sellableQtyBySku)
                            : null;
                    int qty = SkuStockLevel.sellableQty(i, lotSkus, sellableBySku);
                    String skuId = i.getId().getSkuId();
                    return new DeviceInventoryDto(
                            dev, skuId, qty, i.getCapacity(), i.getLowThreshold(),
                            i.getUpdatedAt(), i.getVersion(), i.getLastRestockQty(),
                            null, null, unitBySku.get(skuId));
                })
                // 「低库存」筛选含缺货（CB-076：0 < 可售 ≤ 阈值 才叫低库存，缺货单独一档但同属需补货），且只收在架 SKU
                .filter(d -> !lowStockOnly
                        || (onShelf.contains(d.skuId())
                                // V677：商户端已下架的柜×商品不进低库存待办（全量台账仍可见）
                                && !offShelfKeys.contains(d.deviceId() + "::" + d.skuId())
                                && SkuStockLevel.of(d.quantity(), d.lowThreshold()).warning()))
                .toList();
    }

    /** 在架 SKU 集合：{@code sku_catalog.status=ACTIVE}（与 WarehouseService.onlyOnShelf 同判据）。 */
    private Set<String> onShelfSkuIds(Collection<String> skuIds) {
        if (skuIds == null || skuIds.isEmpty()) {
            return Set.of();
        }
        return skuCatalogMapper
                .selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                        .<com.aicabinet.trade.domain.SkuCatalog>lambdaQuery()
                        .in(com.aicabinet.trade.domain.SkuCatalog::getSkuId, skuIds))
                .stream()
                .filter(SkuOnShelf::isOnShelf)
                .map(com.aicabinet.trade.domain.SkuCatalog::getSkuId)
                .collect(Collectors.toSet());
    }

    @Transactional(readOnly = true)
    public List<PullOffTaskDto> listExpiryAlerts(Long userId) {
        permissionService.requirePermission(userId, MERCHANT_INVENTORY_VIEW);
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.FIELD);
        // 🔴 MA-298 同族（同一文件、同一缺陷类 B13）：原写法取**全局**最近 500 条 OPEN 再
        // 内存过滤，域受限商户的临期告警会被别家挤掉 ⇒ 下拉框空、任务却挂着。
        // 带范围的取数入口本来就有（工作台待办用的就是它），这里没有理由不用。
        return pullOffTaskRepository
                .findByStatusAndDeviceIdInOrderByCreatedAtDesc("OPEN", allowed, 500)
                .stream()
                .filter(t -> inDeviceScope(allowed, t.getDeviceId()))
                .map(t -> {
                    // 开门柜按商品备货：不查货道余量（无货道行必得 0，会把补货按钮假锁死）
                    boolean doorCabinet = deviceSlotService.isDoorCabinet(t.getDeviceId());
                    int headroom = 0;
                    if (!doorCabinet) {
                        try {
                            headroom = deviceSlotService.totalHeadroomForSku(t.getDeviceId(), t.getSkuId());
                        } catch (Exception ignored) {
                            headroom = 0;
                        }
                    }
                    return new PullOffTaskDto(
                            t.getTaskId(), t.getDeviceId(), t.getSkuId(), t.getLotId(),
                            t.getBatchNo(), t.getQuantity(), t.getReason(), t.getStatus(), t.getCreatedAt(),
                            Math.max(0, headroom), doorCabinet);
                })
                .toList();
    }

    /**
     * 商户「缺货巡柜」聚合：SKU 台账口径单源（SkuStockLevel ≈ 备货建议 suggestFromLowStock），
     * 缺口件数 = Σmax(容量−可售, 0)。按待补商品数降序取前 5。
     * 批 3b 第二十刀：货道柜分支（isSlotShortage / 货道 headroom）整体退场。
     */
    @Transactional(readOnly = true)
    public List<MerchantShortageSummaryDto> listShortageSummary(Long userId) {
        permissionService.requirePermission(userId, "merchant:replenishment:view");
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.FIELD);
        if (allowed != null && allowed.isEmpty()) {
            return List.of();
        }
        List<DeviceInfo> devices = deviceRepository.findAll().stream()
                .filter(d -> inDeviceScope(allowed, d.getDeviceId()))
                .toList();
        return devices.stream()
                .map(this::skuShortageRow)
                .filter(r -> r.shortageSlots() > 0)
                .sorted(Comparator.comparingInt(MerchantShortageSummaryDto::shortageSlots).reversed()
                        .thenComparing(Comparator.comparingInt(MerchantShortageSummaryDto::shortageQty).reversed()))
                .limit(5)
                .toList();
    }

    /**
     * 缺货巡柜行：SKU 级两档（缺货=可售≤0；低库存=0<可售≤阈值，与 SkuStockLevel 同源）。
     * shortageSlots 语义是「待补商品数」，shortageQty = Σmax(容量−可售, 0)。
     */
    private MerchantShortageSummaryDto skuShortageRow(DeviceInfo dev) {
        String deviceId = dev.getDeviceId();
        Set<String> lotSkus = inventoryLotService.lotLedgerSkuIds(deviceId);
        Map<String, Integer> sellableBySku = lotSkus.isEmpty()
                ? Map.of()
                : inventoryLotService.sellableQtyBySku(deviceId);
        List<DeviceSkuInventory> invRows = inventoryRepository.findByIdDeviceId(deviceId);
        // 下架 SKU 不进缺货面（2026-10-30 拍板，与 DeviceAssetService 缺货面同判据）
        Set<String> onShelf = onShelfSkuIds(invRows.stream()
                .map(i -> i.getId().getSkuId())
                .filter(Objects::nonNull)
                .collect(Collectors.toSet()));
        int pendingSkus = 0;
        int shortageQty = 0;
        for (DeviceSkuInventory inv : invRows) {
            // V677：商户端已下架（off_shelf_at 非空）同样不进缺货巡柜 SKU 计数与缺口件数
            if (inv.isOffShelf() || !onShelf.contains(inv.getId().getSkuId())) {
                continue;
            }
            int sellable = Math.max(SkuStockLevel.sellableQty(inv, lotSkus, sellableBySku), 0);
            if (!SkuStockLevel.of(sellable, inv.getLowThreshold()).warning()) {
                continue;
            }
            pendingSkus++;
            shortageQty += Math.max(inv.getCapacity() - sellable, 0);
        }
        return new MerchantShortageSummaryDto(deviceId, dev.getDeviceName(), pendingSkus, shortageQty);
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentTaskDto> listReplenishmentTasks(Long userId, String status, String deviceId) {
        return listReplenishmentTasks(userId, status, deviceId, 0, 100);
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentTaskDto> listReplenishmentTasks(Long userId, String status, String deviceId,
                                                              int page, int size) {
        permissionService.requirePermission(userId, "merchant:replenishment:view");
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.FIELD);
        // 2026-12-29 验收：指派给当前账号的待执行任务必须可见（含跨日未完成、
        // 临期下架类行任务；本查询不按日期/类型过滤）。FIELD 包范围为空（货柜
        // 收窄或单商户未开包）时不能直接 return 空表把派发吞掉——指派任务按
        // 商户范围并入，跨商户仍 fail-closed。
        Set<String> merchantScoped = merchantFeaturePackService.merchantScopedDeviceIds(userId);
        if (allowed != null && allowed.isEmpty()
                && merchantScoped != null && merchantScoped.isEmpty()) {
            return List.of();
        }
        List<String> statuses = status != null && !status.isBlank()
                ? List.of(status.trim().toUpperCase())
                : List.of(STATUS_PENDING, STATUS_IN_PROGRESS, "COMPLETED");
        if (deviceId != null && !deviceId.isBlank()) {
            String dev = deviceId.trim();
            boolean assignedHere = replenishmentTaskRepository
                    .findByAssigneeUserIdAndStatusIn(userId, List.of(STATUS_PENDING, STATUS_IN_PROGRESS))
                    .stream().anyMatch(t -> dev.equals(t.getDeviceId()));
            if (!assignedHere || !inDeviceScope(merchantScoped, dev)) {
                merchantFeaturePackService.requireDevicePack(
                        userId, dev, MerchantFeaturePacks.FIELD);
            }
        }
        // R-19：待办/进行中优先排序再分页，避免历史完成单把待办挤到 100 条窗口之外；
        // 默认 page=0/size=100 保持老调用方兼容。
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        java.time.Instant urgencyNow = java.time.Instant.now(); // 比较器内固定基准，避免档位中途翻转
        List<ReplenishmentTask> tasks = replenishmentTaskRepository.findByStatusIn(statuses).stream()
                .filter(t -> inDeviceScope(allowed, t.getDeviceId())
                        || (userId != null && userId.equals(t.getAssigneeUserId())
                                && (STATUS_PENDING.equals(t.getStatus())
                                        || STATUS_IN_PROGRESS.equals(t.getStatus()))
                                && inDeviceScope(merchantScoped, t.getDeviceId())))
                .filter(t -> deviceId == null || deviceId.isBlank() || deviceId.trim().equals(t.getDeviceId()))
                // 第六轮路C 紧急度排序：售空(HIGH) > 逾期 > 常规 > 已结束；同档截止早、先建先补。
                // 分页前排序，保证第一页就是最该先跑的任务（原仅待办优先+创建时间倒序）。
                .sorted(Comparator.comparing(
                        (ReplenishmentTask t) -> new com.aicabinet.trade.service.support
                                .ReplenishmentUrgency.TaskKey(
                                com.aicabinet.trade.service.support.ReplenishmentUrgency
                                        .assessTask(t.getPriority(), t.getDueAt(), t.getStatus(),
                                                urgencyNow).rank(),
                                t.getDueAt(), t.getCreatedAt(), t.getTaskId()),
                        com.aicabinet.trade.service.support.ReplenishmentUrgency.taskComparator()))
                .skip((long) safePage * safeSize)
                .limit(safeSize)
                .toList();
        Map<Long, ReplenishmentRoute> routesById = loadRoutesById(tasks);
        Set<Long> taskIds = tasks.stream()
                .map(ReplenishmentTask::getTaskId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Integer> evidenceByTask = fileAttachmentService.countReplenishmentEvidenceByTaskIds(taskIds);
        Map<Long, String> lineSummaryByTask = loadLineSummariesByTaskIds(taskIds);
        return tasks.stream()
                .map(t -> toReplenishmentTaskDto(
                        t,
                        routesById.get(t.getRouteId()),
                        evidenceByTask.getOrDefault(t.getTaskId(), 0),
                        lineSummaryByTask.getOrDefault(t.getTaskId(), "")))
                .toList();
    }

    /**
     * 首页「备货清单」（CB-072 / CB-073）：进行中补货任务的出库行<b>按柜机分模块</b>，
     * 组内再按 SKU 聚合并做 pack_qty 换算（「X 件 + Y 支」），库存读该柜出库单上的分仓。
     * 数量口径=支（CB-061）。跨柜合并 SKU 会丢「这批货给谁」与分仓口径，故以柜机为作业单元。
     */
    @Transactional(readOnly = true)
    public List<MerchantPrepGroupDto> replenishmentPrepList(Long userId) {
        permissionService.requirePermission(userId, "merchant:replenishment:view");
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.FIELD);
        Set<String> merchantScoped = merchantFeaturePackService.merchantScopedDeviceIds(userId);
        if (allowed != null && allowed.isEmpty()
                && merchantScoped != null && merchantScoped.isEmpty()) {
            return List.of();
        }
        // PENDING 也纳入：自动建的缺货任务在签到前是 PENDING，而备货恰恰发生在签到前；
        // 指派给当前账号的待执行任务与任务列表同口径并入（商户范围内），备货不落空。
        List<ReplenishmentTask> tasks = replenishmentTaskRepository
                .findByStatusIn(List.of("PENDING", "IN_PROGRESS")).stream()
                .filter(t -> inDeviceScope(allowed, t.getDeviceId())
                        || (userId != null && userId.equals(t.getAssigneeUserId())
                                && inDeviceScope(merchantScoped, t.getDeviceId())))
                .toList();
        // deviceId -> skuId -> 需备数量（支）
        Map<String, Map<String, Integer>> unitsByDeviceSku = new java.util.LinkedHashMap<>();
        Map<String, Set<Long>> taskIdsByDevice = new java.util.LinkedHashMap<>();
        // deviceId -> 最近一张任务创建时间（备货单「已生成」排序用）
        Map<String, java.time.Instant> lastTaskAtByDevice = new java.util.LinkedHashMap<>();
        // deviceId + '\u0000' + skuId -> 该柜出库单挂的分仓集合（同仓多任务不重复计库存）
        Map<String, Set<String>> warehousesByDeviceSku = new java.util.LinkedHashMap<>();
        // 出库单/出库行批量预取（禁逐任务 selectById + 逐任务查行 N+1）：
        // 行按 outboundId+deviceId 分组，组内保持 lineId 升序，与原逐任务查询同序。
        Set<Long> outboundIds = tasks.stream()
                .map(ReplenishmentTask::getOutboundId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, com.aicabinet.trade.domain.WarehouseOutbound> outboundById = outboundIds.isEmpty()
                ? Map.of()
                : outboundRepository.selectBatchIds(outboundIds).stream()
                        .collect(Collectors.toMap(
                                com.aicabinet.trade.domain.WarehouseOutbound::getOutboundId,
                                o -> o, (a, b) -> a));
        Map<String, List<com.aicabinet.trade.domain.WarehouseOutboundLine>> linesByOutboundDevice =
                new java.util.LinkedHashMap<>();
        if (!outboundIds.isEmpty()) {
            Set<String> taskDeviceIds = tasks.stream()
                    .map(ReplenishmentTask::getDeviceId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            for (com.aicabinet.trade.domain.WarehouseOutboundLine line : outboundLineRepository
                    .selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                            .<com.aicabinet.trade.domain.WarehouseOutboundLine>lambdaQuery()
                            .in(com.aicabinet.trade.domain.WarehouseOutboundLine::getOutboundId,
                                    outboundIds)
                            .in(com.aicabinet.trade.domain.WarehouseOutboundLine::getDeviceId,
                                    taskDeviceIds)
                            .orderByAsc(com.aicabinet.trade.domain.WarehouseOutboundLine::getLineId))) {
                linesByOutboundDevice
                        .computeIfAbsent(line.getOutboundId() + "\u0000" + line.getDeviceId(),
                                k -> new java.util.ArrayList<>())
                        .add(line);
            }
        }
        for (ReplenishmentTask task : tasks) {
            // 2026-12-14 用户「确认生成了，但已生成没有」：分仓无可用库存时
            // tryCreateOutboundFromLines 返回 null，任务照建但没有出库单。旧实现按
            // outboundId != null 过滤 ⇒ 这类任务在「已生成」里彻底消失。
            // 现在先登记任务与时间（组头仍显示「N 个补货任务」），再尝试取出库行补明细。
            taskIdsByDevice.computeIfAbsent(task.getDeviceId(), k -> new java.util.LinkedHashSet<>())
                    .add(task.getTaskId());
            if (task.getCreatedAt() != null) {
                lastTaskAtByDevice.merge(task.getDeviceId(), task.getCreatedAt(),
                        (a, b) -> a.isAfter(b) ? a : b);
            }
            if (task.getOutboundId() == null) {
                continue;
            }
            com.aicabinet.trade.domain.WarehouseOutbound outbound =
                    outboundById.get(task.getOutboundId());
            if (outbound == null) {
                continue;
            }
            for (com.aicabinet.trade.domain.WarehouseOutboundLine line : linesByOutboundDevice
                    .getOrDefault(task.getOutboundId() + "\u0000" + task.getDeviceId(), List.of())) {
                // 备货只排除作废行（CB-072 站点自仓口径）：天天补货从分仓（站点自仓）出货，
                // 本部仓只对采购——交接状态（PENDING/IN_TRANSIT/…）在自仓直配流程不作为排除依据
                if ("CANCELLED".equals(line.getHandoverStatus())) {
                    continue;
                }
                unitsByDeviceSku
                        .computeIfAbsent(task.getDeviceId(), k -> new java.util.LinkedHashMap<>())
                        .merge(line.getSkuId(), line.getQuantity(), Integer::sum);
                warehousesByDeviceSku
                        .computeIfAbsent(task.getDeviceId() + '\u0000' + line.getSkuId(),
                                k -> new java.util.HashSet<>())
                        .add(outbound.getWarehouseId());
            }
        }
        if (taskIdsByDevice.isEmpty()) {
            return List.of();
        }
        Set<String> skuIds = unitsByDeviceSku.values().stream()
                .flatMap(m -> m.keySet().stream())
                .collect(Collectors.toSet());
        Map<String, com.aicabinet.trade.domain.SkuCatalog> catalogBySku = skuIds.isEmpty()
                ? new java.util.HashMap<>()
                : skuCatalogMapper.selectList(
                                com.baomidou.mybatisplus.core.toolkit.Wrappers
                                        .<com.aicabinet.trade.domain.SkuCatalog>lambdaQuery()
                                        .in(com.aicabinet.trade.domain.SkuCatalog::getSkuId, skuIds))
                        .stream()
                        .collect(Collectors.toMap(com.aicabinet.trade.domain.SkuCatalog::getSkuId, s -> s, (a, b) -> a, java.util.HashMap::new));
        Map<String, DeviceInfo> deviceById = deviceRepository.selectBatchIds(taskIdsByDevice.keySet())
                .stream()
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a, b) -> a, java.util.HashMap::new));
        Map<String, Map<String, Integer>> capByDeviceSku = loadPrepCapUnits(taskIdsByDevice.keySet());
        List<MerchantPrepGroupDto> out = new java.util.ArrayList<>();
        for (Map.Entry<String, Set<Long>> deviceEntry : taskIdsByDevice.entrySet()) {
            String deviceId = deviceEntry.getKey();
            Map<String, Integer> skuUnits = unitsByDeviceSku.getOrDefault(deviceId, java.util.Map.of());
            DeviceInfo device = deviceById.get(deviceId);
            List<MerchantPrepItemDto> items = new java.util.ArrayList<>();
            for (Map.Entry<String, Integer> skuEntry : skuUnits.entrySet()) {
                String skuId = skuEntry.getKey();
                // 任务线相加可能超过柜内容量（2026-10-30 实测：同柜同 SKU 两条进行中任务各 3，
                // 相加备 6，而容量只有 4）。备货量按「还能放进柜多少」钳制，放不下的不领。
                int totalUnits = Math.min(skuEntry.getValue(),
                        capByDeviceSku.getOrDefault(deviceId, Map.of()).getOrDefault(skuId, Integer.MAX_VALUE));
                if (totalUnits <= 0) {
                    continue;
                }
                com.aicabinet.trade.domain.SkuCatalog catalog = catalogBySku.get(skuId);
                int packQty = Math.max(1, catalog == null ? 1 : catalog.getPackQty());
                int stockUnits = warehousesByDeviceSku.getOrDefault(deviceId + '\u0000' + skuId,
                                java.util.Set.of()).stream()
                        .mapToInt(wid -> warehouseInventoryRepository
                                .selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers
                                        .<com.aicabinet.trade.domain.WarehouseInventory>lambdaQuery()
                                        .eq(com.aicabinet.trade.domain.WarehouseInventory::getWarehouseId, wid)
                                        .eq(com.aicabinet.trade.domain.WarehouseInventory::getSkuId, skuId))
                                .stream()
                                .mapToInt(com.aicabinet.trade.domain.WarehouseInventory::getQuantity)
                                .sum())
                        .sum();
                items.add(new MerchantPrepItemDto(
                        skuId,
                        catalog == null ? skuId : catalog.getSkuName(),
                        catalog == null ? null : catalog.getImageUrl(),
                        catalog == null ? "支" : catalog.getUnit(),
                        packQty,
                        totalUnits,
                        totalUnits / packQty,
                        totalUnits % packQty,
                        stockUnits,
                        stockUnits / packQty,
                        stockUnits < totalUnits));
            }
            items.sort(java.util.Comparator
                    .comparingInt(MerchantPrepItemDto::totalUnits).reversed()
                    .thenComparing(MerchantPrepItemDto::skuId));
            out.add(new MerchantPrepGroupDto(
                    deviceId,
                    device == null ? deviceId : device.getDeviceName(),
                    taskIdsByDevice.getOrDefault(deviceId, java.util.Set.of()).size(),
                    lastTaskAtByDevice.get(deviceId),
                    items,
                    device == null ? null : device.getRouteCode()));
        }
        // 出车单序：线路编码（未归线最后）→ 柜机，同线路连续成段（第六轮路C）
        out.sort(java.util.Comparator
                .comparing((MerchantPrepGroupDto g) ->
                        g.routeCode() == null || g.routeCode().isBlank() ? "\uffff" : g.routeCode())
                .thenComparing(MerchantPrepGroupDto::deviceId));
        return out;
    }

    /**
     * C-01 临时补货「分仓可领库存」预检：柜机所属分仓 × 柜内台账(device_sku_inventory) SKU 的
     * FEFO 可分配数量。注：台账行含已下架残留（CB-080 下架不删行），调用方/前端按在架商品匹配使用。
     * <p>
     * 口径与出库分配（{@code WarehouseService#allocateFefoLots}）一致：未过期批次的
     * {@code quantity} 减去已分配给 DRAFT/PICKED 未取消出库行的数量；已过期批次会被 FEFO 跳过，
     * 不计入可领。只读预检，不替代提交时后端出库分配的权威校验（并发扣减仍以提交结果为准）。
     */
    @Transactional(readOnly = true)
    public List<MerchantWarehouseStockDto> replenishmentWarehouseStock(Long userId, String deviceId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        String dev = deviceId.trim();
        merchantFeaturePackService.requireDevicePack(userId, dev, MerchantFeaturePacks.FIELD);
        DeviceInfo device = deviceRepository.findById(dev)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        String rawHome = device.getHomeWarehouseId();
        if (rawHome == null || rawHome.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    ApiMessages.REPLENISHMENT_HOME_WAREHOUSE_REQUIRED);
        }
        String warehouseId = rawHome.trim();
        // V677：已下架柜×SKU 无需备货，仓库存预检只针对本柜仍在售的 SKU（与补货建议面一致）
        List<String> skuIds = inventoryRepository.findByIdDeviceId(dev).stream()
                .filter(inv -> !inv.isOffShelf())
                .map(DeviceSkuInventory::getSkuId)
                .filter(Objects::nonNull)
                .filter(s -> !s.isBlank())
                .distinct()
                .sorted()
                .toList();
        if (skuIds.isEmpty()) {
            return List.of();
        }
        // 与 FEFO 同一预留口径（DRAFT/PICKED 未取消）一次聚合全仓，避免逐 SKU/批次 N+1
        Map<String, Integer> allocatedBySkuBatch = new HashMap<>();
        for (Object[] row : outboundLineRepository.allocatedBySkuBatch(warehouseId)) {
            String skuId = row[0] == null ? null : String.valueOf(row[0]);
            String batchNo = row[1] == null ? null : String.valueOf(row[1]);
            int qty = row[2] instanceof Number n ? n.intValue() : 0;
            if (skuId != null) {
                allocatedBySkuBatch.merge(skuId + '\u0000' + batchNo, qty, Integer::sum);
            }
        }
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        Map<String, Integer> availableBySku = new HashMap<>();
        List<com.aicabinet.trade.domain.WarehouseInventory> lots = warehouseInventoryRepository.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers
                        .<com.aicabinet.trade.domain.WarehouseInventory>lambdaQuery()
                        .eq(com.aicabinet.trade.domain.WarehouseInventory::getWarehouseId, warehouseId)
                        .in(com.aicabinet.trade.domain.WarehouseInventory::getSkuId, skuIds)
                        .gt(com.aicabinet.trade.domain.WarehouseInventory::getQuantity, 0));
        for (com.aicabinet.trade.domain.WarehouseInventory lot : lots) {
            if (lot.getExpiryDate() != null && lot.getExpiryDate().isBefore(today)) {
                continue;
            }
            int allocated = allocatedBySkuBatch.getOrDefault(
                    lot.getSkuId() + '\u0000' + lot.getBatchNo(), 0);
            availableBySku.merge(lot.getSkuId(), Math.max(0, lot.getQuantity() - allocated), Integer::sum);
        }
        List<MerchantWarehouseStockDto> out = new ArrayList<>(skuIds.size());
        for (String skuId : skuIds) {
            out.add(new MerchantWarehouseStockDto(
                    warehouseId, skuId, availableBySku.getOrDefault(skuId, 0)));
        }
        return out;
    }

    /**
     * 备货量上限（柜×SKU）= 柜内容量 − 可售量，即「这次还能往柜里放多少」。
     * <p>
     * 只对设了容量的台账行生效：开门柜按商品设 capacity；货道柜容量列恒 0 ⇒ 不设上限，
     * 沿用任务线数量（货道柜的容量在货道 par 上，不在这一列）。可售量取
     * {@link SkuStockLevel} 同一出处，避免备货单与设备详情对同一 SKU 报两个数。
     */
    private Map<String, Map<String, Integer>> loadPrepCapUnits(Set<String> deviceIds) {
        Map<String, Map<String, Integer>> out = new HashMap<>();
        for (String deviceId : deviceIds) {
            List<DeviceSkuInventory> rows = inventoryRepository.findByIdDeviceId(deviceId);
            if (rows == null || rows.isEmpty()) {
                continue;
            }
            Set<String> lotSkus = inventoryLotService.lotLedgerSkuIds(deviceId);
            Map<String, Integer> sellableBySku = lotSkus == null || lotSkus.isEmpty()
                    ? null
                    : inventoryLotService.sellableQtyBySku(deviceId);
            Map<String, Integer> caps = new HashMap<>();
            for (DeviceSkuInventory row : rows) {
                if (row.getCapacity() <= 0) {
                    continue;
                }
                int sellable = SkuStockLevel.sellableQty(row, lotSkus, sellableBySku);
                caps.put(row.getId().getSkuId(), Math.max(0, row.getCapacity() - sellable));
            }
            if (!caps.isEmpty()) {
                out.put(deviceId, caps);
            }
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentTaskLineDto> getReplenishmentTaskLines(Long userId, Long taskId) {
        permissionService.requirePermission(userId, "merchant:replenishment:view");
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = replenishmentTaskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "补货任务不存在"));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        return replenishmentTaskLineRepository.findByTaskIdOrderByLineIdAsc(taskId).stream()
                .map(this::toReplenishmentLineDto)
                .toList();
    }


    private ReplenishmentTaskDto toReplenishmentTaskDto(ReplenishmentTask t) {
        ReplenishmentRoute route = t.getRouteId() == null
                ? null
                : replenishmentRouteRepository.findById(t.getRouteId()).orElse(null);
        return toReplenishmentTaskDto(t, route, null, null);
    }

    private ReplenishmentTaskDto toReplenishmentTaskDto(ReplenishmentTask t, ReplenishmentRoute route) {
        return toReplenishmentTaskDto(t, route, null, null);
    }

    private ReplenishmentTaskDto toReplenishmentTaskDto(
            ReplenishmentTask t, ReplenishmentRoute route, Integer evidenceCount, String lineSummary) {
        String deviceName = null;
        Boolean deviceHasCoords = null;
        String routeCode = null;
        if (t.getDeviceId() != null) {
            DeviceInfo device = deviceRepository.findById(t.getDeviceId()).orElse(null);
            if (device != null) {
                deviceName = device.getDeviceName();
                deviceHasCoords = DeviceLocationSupport.hasCoords(device);
                routeCode = device.getRouteCode();
            }
        }
        var urgency = com.aicabinet.trade.service.support.ReplenishmentUrgency
                .assessTask(t.getPriority(), t.getDueAt(), t.getStatus(), java.time.Instant.now());
        return new ReplenishmentTaskDto(
                t.getTaskId(), t.getRouteId(), t.getDeviceId(), t.getAssigneeUserId(),
                t.getStatus(), t.getNotes(), t.getCompletedAt(),
                t.getCheckInAt(), t.getCheckInLat(), t.getCheckInLng(),
                resolveCheckInDistanceM(t),
                t.getOutboundId(), t.getCreatedAt(),
                deviceName,
                route != null ? route.getRouteName() : null,
                route != null ? route.getPlannedDate() : null,
                evidenceCount,
                lineSummary,
                deviceHasCoords,
                t.getLinesConfirmedAt(),
                t.getPriority(), t.getDueAt(), urgency.rank(), urgency.label(),
                urgency.overdue(), routeCode
        );
    }

    private Map<Long, String> loadLineSummariesByTaskIds(Collection<Long> taskIds) {
        Map<Long, String> out = new HashMap<>();
        if (taskIds == null || taskIds.isEmpty()) {
            return out;
        }
        Map<Long, List<ReplenishmentTaskLine>> byTask = replenishmentTaskLineRepository
                .findByTaskIdIn(taskIds)
                .stream()
                .collect(Collectors.groupingBy(ReplenishmentTaskLine::getTaskId));
        for (Long taskId : taskIds) {
            out.put(taskId, formatLineSummary(byTask.getOrDefault(taskId, List.of())));
        }
        return out;
    }

    private static String formatLineSummary(List<ReplenishmentTaskLine> rows) {
        if (rows == null || rows.isEmpty()) {
            return "暂无明细行";
        }
        int qty = rows.stream().mapToInt(l -> Math.max(0, l.getQuantity())).sum();
        long pull = rows.stream().filter(l -> isPullOffType(l.getLineType())).count();
        long restock = rows.size() - pull;
        long noExpiry = rows.stream()
                .filter(l -> l.getExpiryDate() == null)
                .count();
        long noSlot = rows.stream()
                .filter(l -> (l.getSlotId() == null || l.getSlotId().isBlank()) && !isPullOffType(l.getLineType()))
                .count();
        StringBuilder parts = new StringBuilder();
        parts.append(rows.size()).append(" 行 · 共 ").append(qty).append(" 件");
        if (restock > 0) {
            parts.append(" · 补货 ").append(restock);
        }
        if (pull > 0) {
            parts.append(" · 下架 ").append(pull);
        }
        if (noSlot > 0) {
            parts.append(" · ").append(noSlot).append(" 行待选货道");
        }
        if (noExpiry > 0) {
            parts.append(" · ").append(noExpiry).append(" 行缺效期");
        }
        return parts.toString();
    }

    private static boolean isPullOffType(String lineType) {
        String code = (lineType == null || lineType.isBlank() ? "RESTOCK" : lineType).trim().toUpperCase();
        return "PULL_OFF".equals(code) || "REMOVE".equals(code) || "PULL".equals(code);
    }

    private Map<Long, ReplenishmentRoute> loadRoutesById(Collection<ReplenishmentTask> tasks) {
        Set<Long> routeIds = tasks.stream()
                .map(ReplenishmentTask::getRouteId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (routeIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return replenishmentRouteRepository.findAllById(routeIds).stream()
                .collect(Collectors.toMap(ReplenishmentRoute::getRouteId, r -> r, (a, b) -> a, java.util.HashMap::new));
    }

    private Double resolveCheckInDistanceM(ReplenishmentTask t) {
        if (t.getCheckInLat() == null || t.getCheckInLng() == null || t.getDeviceId() == null) {
            return null;
        }
        DeviceInfo device = deviceRepository.findById(t.getDeviceId()).orElse(null);
        return haversineCheckInDistanceM(device, t.getCheckInLat(), t.getCheckInLng());
    }

    /** 签到点与柜机坐标距离（米）；任一坐标缺失返回 null。 */
    static Double haversineCheckInDistanceM(DeviceInfo device, Double checkInLat, Double checkInLng) {
        if (device == null || checkInLat == null || checkInLng == null
                || device.getLatitude() == null || device.getLongitude() == null) {
            return null;
        }
        double r = 6371000;
        double dLat = Math.toRadians(checkInLat - device.getLatitude());
        double dLon = Math.toRadians(checkInLng - device.getLongitude());
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(device.getLatitude())) * Math.cos(Math.toRadians(checkInLat))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private ReplenishmentTaskLineDto toReplenishmentLineDto(ReplenishmentTaskLine line) {
        var catalog = line.getSkuId() == null ? null : skuCatalogMapper.selectById(line.getSkuId());
        String displayName = catalog == null ? null : SkuDisplayNames.of(catalog);
        return new ReplenishmentTaskLineDto(
                line.getLineId(), line.getLineType(), line.getSkuId(),
                displayName, line.getBatchNo(),
                line.getProductionDate(), line.getExpiryDate(), line.getQuantity(),
                line.getSlotId(), line.isApplied()
        );
    }

    private static boolean inDeviceScope(Set<String> allowed, String deviceId) {
        if (deviceId == null) return false;
        return allowed == null || allowed.contains(deviceId);
    }

}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.*;
import com.aicabinet.trade.dto.OrderVideoPlaylistDto;
import com.aicabinet.trade.mapper.*;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.DisplayIds;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.aicabinet.trade.support.SkuDisplayNames;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class MerchantReplenishmentService {
    private static final String MERCHANT_REPLENISHMENT_REQUEST = "merchant:replenishment:request";
    private static final String MERCHANT_REPLENISHMENT_VIEW = "merchant:replenishment:view";
    private static final String REPLENISHMENT_TASK = "REPLENISHMENT_TASK";
    private static final String DEVICEID = "deviceId=";
    // AU-090 保守默认上限（取值口径待 DC-18 拍板；调整只动这两处，判定见自发起的行级/聚合）
    static final int MAX_REQUESTED_QTY_PER_LINE = 1000;
    static final int MAX_REQUESTED_QTY_PER_SKU = 5000;
    private static final String LITERAL = "补货任务不存在";


    private final PermissionService permissionService;
    private final MerchantFeaturePackService merchantFeaturePackService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final ReplenishmentService replenishmentService;
    private final OpsService opsService;
    private final WarehouseService warehouseService;
    private final AdminAuditService auditService;
    private final DeviceInfoMapper deviceRepository;
    private final SkuCatalogMapper skuCatalogRepository;
    private final ReplenishmentRouteMapper routeRepository;
    private final ReplenishmentTaskMapper taskRepository;
    private final FileAttachmentService fileAttachmentService;
    private final DistributedLockService distributedLockService;
    private final ShoppingSessionMapper shoppingSessionRepository;
    private final SystemConfigService systemConfigService;
    private final MerchantScopeService merchantScopeService;
    private final JiangyiOrderVideoService jiangyiOrderVideoService;

    public MerchantReplenishmentService(PermissionService permissionService,
                                        MerchantFeaturePackService merchantFeaturePackService,
                                        MerchantPortalGuard merchantPortalGuard,
                                        ReplenishmentService replenishmentService,
                                        OpsService opsService,
                                        WarehouseService warehouseService,
                                        AdminAuditService auditService,
                                        DeviceInfoMapper deviceRepository,
                                        SkuCatalogMapper skuCatalogRepository,
                                        ReplenishmentRouteMapper routeRepository,
                                        ReplenishmentTaskMapper taskRepository,
                                        FileAttachmentService fileAttachmentService,
                                        DistributedLockService distributedLockService,
                                        ShoppingSessionMapper shoppingSessionRepository,
                                        SystemConfigService systemConfigService,
                                        MerchantScopeService merchantScopeService,
                                        JiangyiOrderVideoService jiangyiOrderVideoService) {
        this.permissionService = permissionService;
        this.merchantFeaturePackService = merchantFeaturePackService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.replenishmentService = replenishmentService;
        this.opsService = opsService;
        this.warehouseService = warehouseService;
        this.auditService = auditService;
        this.deviceRepository = deviceRepository;
        this.skuCatalogRepository = skuCatalogRepository;
        this.routeRepository = routeRepository;
        this.taskRepository = taskRepository;
        this.fileAttachmentService = fileAttachmentService;
        this.distributedLockService = distributedLockService;
        this.shoppingSessionRepository = shoppingSessionRepository;
        this.systemConfigService = systemConfigService;
        this.merchantScopeService = merchantScopeService;
        this.jiangyiOrderVideoService = jiangyiOrderVideoService;
    }

    @Transactional(readOnly = true)
    public List<ReplenishmentSuggestDto> listSuggestions(Long userId, String deviceId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        merchantFeaturePackService.requireDevicePack(userId, deviceId.trim(), MerchantFeaturePacks.FIELD);
        return replenishmentService.suggestForDevice(deviceId.trim());
    }

    /**
     * A 方案「手动生成备货单」预览（2026-10-29）：不依赖阈值、可提前生成——逐柜按
     * 「补满」口径（{@code WarehouseService.prepRowsForDevice}：上限−实际−在途，
     * 货道无缺口时回落低库存/ROP 建议）给出事前规划视图，与首页备货清单（进行中任务
     * 出库行的事后反推，{@code replenishmentPrepList}）互补。
     *
     * <p>范围=本人 FIELD 包设备（与备货清单同一条范围判据）。无商品的柜不返回。
     * 确认生成由前端逐柜调 {@link #selfInitiateTask}（幂等键/出库/明细复用既有链路，
     * 不加备货单实体——A 方案轻量口径，B 方案草稿实体未立项）。</p>
     *
     * <p>两页分工（2026-10-30 用户拍板）：备货单页只列有缺口的行（默认），
     * 手动生成页要柜内全量在架商品（{@code includeZero=true}，建议量 0 也保留）。</p>
     */
    @Transactional(readOnly = true)
    public List<MerchantPrepPreviewGroupDto> prepPreview(Long userId) {
        return prepPreview(userId, false);
    }

    /** @param includeZero true=柜内全部在架商品（建议量 0 也保留）；false=只列建议量 &gt; 0 的行 */
    @Transactional(readOnly = true)
    public List<MerchantPrepPreviewGroupDto> prepPreview(Long userId, boolean includeZero) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        Set<String> allowed = merchantFeaturePackService.allowedDeviceIdsForPack(
                userId, MerchantFeaturePacks.FIELD);
        if (allowed == null || allowed.isEmpty()) {
            return List.of();
        }
        List<MerchantPrepPreviewGroupDto> out = new ArrayList<>();
        // R2-B1 残留：前端「改量重提」的拦截判据要「本柜最近一张任务还在不在进行中」。
        // 一次批量查（设备范围 + 每柜最新都下推 SQL），不逐柜查、也不取上限窗口再内存过滤。
        Map<String, String> latestTaskStatus = taskRepository.findLatestStatusByDeviceIds(allowed);
        for (String deviceId : allowed) {
            // 单柜失败（如台账异常）不拖垮整张预览：跳过该柜，交由确认环节的逐柜提交给出明确报错
            List<ReplenishmentSuggestDto> suggestions;
            try {
                suggestions = warehouseService.prepRowsForDevice(deviceId);
            } catch (ResponseStatusException ex) {
                continue;
            }
            MerchantPrepPreviewGroupDto group =
                    buildPreviewGroup(deviceId, suggestions, includeZero, latestTaskStatus.get(deviceId));
            if (group != null) {
                out.add(group);
            }
        }
        // 第六轮路C：跨柜按紧急度分配仓储（售空/临界先分），短缺回填到行；
        // 返回序=线路编码（未归线最后）→ 组紧急度 → 柜机，出车单按线路连续成段。
        List<MerchantPrepPreviewGroupDto> allocated = applyWarehouseAllocation(out);
        allocated.sort(Comparator
                .comparing((MerchantPrepPreviewGroupDto g) ->
                        g.routeCode() == null || g.routeCode().isBlank() ? "\uffff" : g.routeCode())
                .thenComparingInt(g -> g.urgencyRank() == null ? 4 : g.urgencyRank())
                .thenComparing(MerchantPrepPreviewGroupDto::deviceId));
        return allocated;
    }

    /**
     * 仓储分配不足提示：同分仓的柜机共享可用池，按行紧急度（档→覆盖天数）顺序分配，
     * 分不到的行 allocationShortfallQty&gt;0。未归仓柜机可用量未知（null），不报短缺。
     */
    private List<MerchantPrepPreviewGroupDto> applyWarehouseAllocation(
            List<MerchantPrepPreviewGroupDto> groups) {
        if (groups == null || groups.isEmpty()) {
            return new ArrayList<>();
        }
        // warehouseId -> (skuId -> 可用量)；同仓只取一次，避免多柜重复计同一池子
        Map<String, Map<String, Integer>> poolByWarehouse = new java.util.HashMap<>();
        Map<String, String> warehouseByDevice = new java.util.HashMap<>();
        for (MerchantPrepPreviewGroupDto group : groups) {
            DeviceInfo device = deviceRepository.findById(group.deviceId()).orElse(null);
            String homeWarehouseId = device == null ? null : device.getHomeWarehouseId();
            if (homeWarehouseId == null || homeWarehouseId.isBlank()) {
                continue;
            }
            final String warehouseId = homeWarehouseId.trim();
            warehouseByDevice.put(group.deviceId(), warehouseId);
            if (!poolByWarehouse.containsKey(warehouseId)) {
                Set<String> skuIds = groups.stream()
                        .filter(g -> warehouseId.equals(warehouseByDevice.get(g.deviceId()))
                                || g.deviceId().equals(group.deviceId()))
                        .flatMap(g -> g.items().stream())
                        .map(MerchantPrepPreviewItemDto::skuId)
                        .collect(Collectors.toSet());
                // 同仓其它柜的 SKU 在其入组时补查合并（下方 merge）
                poolByWarehouse.put(warehouseId, new java.util.HashMap<>(
                        warehouseService.availableQtyBySkuForDevice(group.deviceId(), skuIds)));
            } else {
                Set<String> skuIds = group.items().stream()
                        .map(MerchantPrepPreviewItemDto::skuId).collect(Collectors.toSet());
                warehouseService.availableQtyBySkuForDevice(group.deviceId(), skuIds)
                        .forEach((sku, qty) -> poolByWarehouse.get(warehouseId).putIfAbsent(sku, qty));
            }
        }
        // 全局需求按紧急度排序分配（key=deviceId|skuId）
        record RowRef(MerchantPrepPreviewGroupDto group, MerchantPrepPreviewItemDto item) {}
        List<RowRef> rows = new ArrayList<>();
        for (MerchantPrepPreviewGroupDto group : groups) {
            for (MerchantPrepPreviewItemDto item : group.items()) {
                if (item.suggestQty() > 0 && warehouseByDevice.containsKey(group.deviceId())) {
                    rows.add(new RowRef(group, item));
                }
            }
        }
        rows.sort(Comparator
                .comparingInt((RowRef r) -> r.item().urgencyRank() == null ? 4 : r.item().urgencyRank())
                .thenComparing(r -> r.item().coverageDays() == null
                        ? Double.MAX_VALUE : r.item().coverageDays())
                .thenComparing(r -> r.group().deviceId())
                .thenComparing(r -> r.item().skuId()));
        Map<String, Integer> shortfallByKey = new java.util.HashMap<>();
        Map<String, Integer> availableByKey = new java.util.HashMap<>();
        // 按仓分组走纯函数分配，保证售空行先于常规行拿到货
        Map<String, List<RowRef>> rowsByWarehouse = rows.stream().collect(Collectors.groupingBy(
                r -> warehouseByDevice.get(r.group().deviceId())));
        rowsByWarehouse.forEach((warehouseId, warehouseRows) -> {
            var demands = warehouseRows.stream()
                    .map(r -> new com.aicabinet.trade.service.support.ReplenishmentUrgency.Demand(
                            r.group().deviceId() + "|" + r.item().skuId(),
                            r.item().skuId(), r.item().suggestQty()))
                    .toList();
            Map<String, Integer> pool = poolByWarehouse.getOrDefault(warehouseId, Map.of());
            for (var alloc : com.aicabinet.trade.service.support.ReplenishmentUrgency
                    .allocateInOrder(demands, pool)) {
                shortfallByKey.put(alloc.key(), alloc.shortfallQty());
                availableByKey.put(alloc.key(), pool.getOrDefault(alloc.skuId(), 0));
            }
        });
        List<MerchantPrepPreviewGroupDto> out = new ArrayList<>();
        for (MerchantPrepPreviewGroupDto group : groups) {
            List<MerchantPrepPreviewItemDto> items = group.items().stream().map(item -> {
                String key = group.deviceId() + "|" + item.skuId();
                if (!shortfallByKey.containsKey(key)) {
                    return item;
                }
                return new MerchantPrepPreviewItemDto(item.skuId(), item.skuName(), item.imageUrl(),
                        item.unit(), item.packQty(), item.currentQty(), item.capacity(),
                        item.inTransitQty(), item.suggestQty(), item.coverageDays(),
                        item.urgencyRank(), item.urgencyLabel(), item.soldQty7d(),
                        availableByKey.get(key), shortfallByKey.getOrDefault(key, 0));
            }).toList();
            out.add(new MerchantPrepPreviewGroupDto(group.deviceId(), group.deviceName(),
                    group.lastTaskStatus(), items, group.routeCode(),
                    group.urgencyRank(), group.urgencyLabel()));
        }
        return out;
    }

    /**
     * 单柜预览（2026-12-15 技术债）：{@code MerchantPrepOrderService.generate} 写事务里只需要
     * 目标柜的建议量，原实现调全量 {@link #prepPreview(Long, boolean)} 会把该商户全部 FIELD
     * 柜机逐个算一遍（每柜再查一次商品目录），既拉长写事务又做无用功。
     *
     * @return 该柜预览；柜内无必需行时返回 null
     */
    @Transactional(readOnly = true)
    public MerchantPrepPreviewGroupDto prepPreviewForDevice(Long userId, String deviceId, boolean includeZero) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        String id = deviceId == null ? "" : deviceId.trim();
        if (id.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        merchantFeaturePackService.requireDevicePack(userId, id, MerchantFeaturePacks.FIELD);
        List<ReplenishmentSuggestDto> suggestions;
        try {
            suggestions = warehouseService.prepRowsForDevice(id);
        } catch (ResponseStatusException ex) {
            return null;
        }
        // 订单生成不消费「最近任务状态」，不再多查一次任务表；分配提示同全量预览口径
        MerchantPrepPreviewGroupDto group = buildPreviewGroup(id, suggestions, includeZero, null);
        if (group == null) {
            return null;
        }
        List<MerchantPrepPreviewGroupDto> allocated = applyWarehouseAllocation(List.of(group));
        return allocated.isEmpty() ? group : allocated.get(0);
    }

    private MerchantPrepPreviewGroupDto buildPreviewGroup(String deviceId,
                                                          List<ReplenishmentSuggestDto> suggestionsRaw,
                                                          boolean includeZero,
                                                          String lastTaskStatus) {
        List<ReplenishmentSuggestDto> suggestions = suggestionsRaw;
        if (!includeZero) {
            suggestions = suggestions.stream()
                    .filter(s -> s.suggestQty() > 0)
                    .toList();
        }
        if (suggestions.isEmpty()) {
            return null;
        }
        Map<String, SkuCatalog> catalogBySku = skuCatalogRepository.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers
                        .<SkuCatalog>lambdaQuery()
                        .in(SkuCatalog::getSkuId,
                                suggestions.stream().map(ReplenishmentSuggestDto::skuId).toList()))
                .stream()
                .collect(Collectors.toMap(SkuCatalog::getSkuId, s -> s, (a, b) -> a, java.util.HashMap::new));
        List<MerchantPrepPreviewItemDto> items = suggestions.stream()
                .map(s -> {
                    SkuCatalog catalog = catalogBySku.get(s.skuId());
                    return new MerchantPrepPreviewItemDto(
                            s.skuId(),
                            catalog == null ? s.skuId() : catalog.getSkuName(),
                            catalog == null ? null : catalog.getImageUrl(),
                            catalog == null ? "支" : catalog.getUnit(),
                            catalog == null ? 1 : Math.max(1, catalog.getPackQty()),
                            s.currentQty(),
                            s.capacity(),
                            s.inTransitQty(),
                            s.suggestQty(),
                            s.coverageDays(),
                            s.urgencyRank(),
                            s.urgencyLabel(),
                            s.soldQty7d(),
                            null,
                            0);
                })
                // 拣货顺序：紧急度档 → 覆盖天数低 → 建议量大（第六轮路C）
                .sorted(Comparator
                        .comparingInt((MerchantPrepPreviewItemDto i) ->
                                i.urgencyRank() == null ? 4 : i.urgencyRank())
                        .thenComparing(i -> i.coverageDays() == null
                                ? Double.MAX_VALUE : i.coverageDays())
                        .thenComparing(Comparator.comparingInt(
                                MerchantPrepPreviewItemDto::suggestQty).reversed())
                        .thenComparing(MerchantPrepPreviewItemDto::skuId))
                .toList();
        DeviceInfo device = deviceRepository.findById(deviceId).orElse(null);
        MerchantPrepPreviewItemDto mostUrgent = items.stream()
                .filter(i -> i.suggestQty() > 0)
                .findFirst()
                .orElse(items.isEmpty() ? null : items.get(0));
        return new MerchantPrepPreviewGroupDto(
                deviceId,
                device == null ? deviceId : device.getDeviceName(),
                lastTaskStatus,
                items,
                device == null ? null : device.getRouteCode(),
                mostUrgent == null ? null : mostUrgent.urgencyRank(),
                mostUrgent == null ? null : mostUrgent.urgencyLabel());
    }

    /** 补货员今日运营执行情况：分配给本人的任务完成统计（对标友智慧「运营执行情况」）。 */
    @Transactional(readOnly = true)
    public MerchantReplenishmentEfficiencyDto myEfficiency(Long userId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        Instant since = LocalDate.now(ZoneId.of("Asia/Shanghai"))
                .atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();
        List<ReplenishmentTask> tasks = taskRepository.findByAssigneeUserIdAndCreatedAtSince(userId, since);
        int completed = 0;
        int inProgress = 0;
        int pending = 0;
        for (ReplenishmentTask task : tasks) {
            if ("COMPLETED".equals(task.getStatus())) {
                completed++;
            } else if ("IN_PROGRESS".equals(task.getStatus())) {
                inProgress++;
            } else if ("PENDING".equals(task.getStatus())) {
                pending++;
            }
        }
        int assigned = tasks.size();
        double rate = assigned == 0 ? 0 : Math.round(completed * 10000.0 / assigned) / 100.0;
        return new MerchantReplenishmentEfficiencyDto(assigned, completed, inProgress, pending, rate);
    }

    @Transactional
    public ReplenishmentTaskDto checkInTask(Long userId, Long taskId, ReplenishmentCheckInRequest body) {
        ReplenishmentTask task = requireScopedTask(userId, taskId);
        ReplenishmentTaskDto result = replenishmentService.checkInTask(userId, taskId, body);
        auditService.appendLog(userId, "MERCHANT_REPLENISHMENT_CHECK_IN", REPLENISHMENT_TASK,
                String.valueOf(taskId), DEVICEID + task.getDeviceId());
        return result;
    }

    @Transactional
    public List<ReplenishmentTaskLineDto> getTaskLines(Long userId, Long taskId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        return replenishmentService.listTaskLines(taskId);
    }

    /**
     * D28-A5（CB-075）：录入上限的只读视图——开门柜「上限/在架/他单已领未上柜/可补量」四项一次下发，
     * 与提交校验同一个出处（{@code ReplenishmentService#doorCabinetHeadroomBySku}）。
     * 权限门与 {@link #getTaskLines} 同一条：查看权 + 商户准入 + FIELD 包（明细能看就能看上限）。
     */
    public List<ReplenishmentHeadroomDto> taskHeadroom(Long userId, Long taskId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        return replenishmentService.taskHeadroom(task);
    }

    @Transactional
    public List<ReplenishmentTaskLineDto> confirmTaskLines(Long userId, Long taskId,
                                                           SubmitReplenishmentLinesRequest body) {
        ReplenishmentTask task = requireScopedTask(userId, taskId);
        List<ReplenishmentTaskLineDto> result = replenishmentService.submitTaskLines(userId, taskId, body);
        auditService.appendLog(userId, "MERCHANT_REPLENISHMENT_CONFIRM_LINES", REPLENISHMENT_TASK,
                String.valueOf(taskId), DEVICEID + task.getDeviceId() + ",lines=" + result.size());
        return result;
    }

    @Transactional
    public ReplenishmentTaskDto completeTask(Long userId, Long taskId) {
        return completeTask(userId, taskId, null);
    }

    /** CB-050 收尾：可选定位写入完成审计（证明到场，与盘点凭证定位同语义）。 */
    @Transactional
    public ReplenishmentTaskDto completeTask(Long userId, Long taskId,
                                             com.aicabinet.common.dto.MerchantReplenishmentCompleteRequest location) {
        ReplenishmentTask task = requireScopedTask(userId, taskId);
        assertMerchantFieldCompletionGates(taskId);
        // R-04：有未上架明细时必须先确认商品与数量（客户端门闩不能当服务端边界）。
        if (replenishmentService.hasPendingUnappliedLines(taskId)
                && task.getLinesConfirmedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请先核对并确认商品与数量后再完成补货");
        }
        ReplenishmentTaskDto result = replenishmentService.completeTask(userId, taskId);
        String locationDetail =
                location != null && location.latitude() != null && location.longitude() != null
                        ? String.format("；定位 %.6f,%.6f", location.latitude(), location.longitude())
                        : "";
        auditService.appendLog(userId, "MERCHANT_REPLENISHMENT_COMPLETE", REPLENISHMENT_TASK,
                String.valueOf(taskId), DEVICEID + task.getDeviceId() + locationDetail);
        return result;
    }

    /**
     * 商户/补货员取消任务：判据完全复用运营侧
     * {@link ReplenishmentService#cancelEmptyTask}（无已上架明细才可取消，已领未上柜的货回仓）。
     * 作用域与 {@code completeTask} 同款（FIELD 包设备范围），不额外加「必须本人负责」的门。
     */
    @Transactional
    public ReplenishmentTaskDto cancelEmptyTask(Long userId, Long taskId) {
        ReplenishmentTask task = requireScopedTask(userId, taskId);
        boolean alreadyCancelled = "CANCELLED".equals(task.getStatus());
        ReplenishmentTaskDto result = replenishmentService.cancelEmptyTask(userId, taskId);
        // 幂等重取消（脏出库收口）不重复审计，避免同一取消动作多条留痕
        if (!alreadyCancelled) {
            auditService.appendLog(userId, "MERCHANT_REPLENISHMENT_CANCEL", REPLENISHMENT_TASK,
                    String.valueOf(taskId), DEVICEID + task.getDeviceId());
        }
        return result;
    } 

    /**
     * 商户现场完成：补货开门 / 现场凭证是否必填由系统参数控制（默认均 true）。
     * 运营后台 complete 不走本入口。
     */
    private void assertMerchantFieldCompletionGates(Long taskId) {
        boolean requireDoor = systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_DOOR, true);
        if (requireDoor && !shoppingSessionRepository.existsByReplenishmentTaskId(taskId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.REPLENISHMENT_COMPLETE_DOOR_REQUIRED);
        }
        boolean requireEvidence = systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_COMPLETE_REQUIRE_EVIDENCE, true);
        if (requireEvidence && fileAttachmentService.countReplenishmentEvidence(taskId) < 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.REPLENISHMENT_COMPLETE_EVIDENCE_REQUIRED);
        }
    }

    /**
     * 扫码/手输柜机归属校验：须在当前账号 FIELD 包设备范围内。
     */
    @Transactional(readOnly = true)
    public void assertDeviceInFieldScope(Long userId, String deviceId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        String id = deviceId.trim();
        if (deviceRepository.findById(id).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND);
        }
        try {
            merchantFeaturePackService.requireDevicePack(userId, id, MerchantFeaturePacks.FIELD);
        } catch (ResponseStatusException ex) {
            int code = ex.getStatusCode().value();
            if (code == HttpStatus.FORBIDDEN.value() || code == HttpStatus.NOT_FOUND.value()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        ApiMessages.REPLENISHMENT_DEVICE_OUT_OF_SCOPE);
            }
            throw ex;
        }
    }

    /**
     * 商户端同步开门状态：以服务端补货会话为准（本地缓存仅作乐观展示）。
     */
    @Transactional(readOnly = true)
    public MerchantReplenishmentDoorSessionDto resolveDoorSession(Long userId, Long taskId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        return shoppingSessionRepository.findLatestByReplenishmentTaskId(taskId)
                .map(session -> {
                    // 🔴 只有「门现在开着」的会话才算 doorOpened（2026-11-10 真机反馈：此前只要该任务
                    // 存在任何历史会话就回 true ⇒ 开过一次关掉后，再看任务恒显「再次开门」，误以为门开着）。
                    // OPENING=正在解锁/开门中、SHOPPING=门已开取货中；SETTLING/COMPLETED/CANCELLED 后门已关。
                    boolean doorOpen = session.getState() == SessionState.OPENING
                            || session.getState() == SessionState.SHOPPING;
                    return new MerchantReplenishmentDoorSessionDto(
                            doorOpen,
                            doorOpen ? session.getSessionId() : null,
                            session.getState() != null ? session.getState().name() : null);
                })
                .orElseGet(() -> new MerchantReplenishmentDoorSessionDto(false, null, null));
    }

    /**
     * 商户/补货员现场开门：须已签到，绑定补货任务，不走消费者结算。
     */
    @Transactional
    public SessionDto openDoorForTask(Long userId, Long taskId) {
        ReplenishmentTask task = requireScopedTask(userId, taskId);
        SessionDto session = opsService.openDoorForRestockAsUser(userId, task.getDeviceId(), taskId);
        auditService.appendLog(userId, "MERCHANT_REPLENISHMENT_OPEN_DOOR", REPLENISHMENT_TASK,
                String.valueOf(taskId),
                DEVICEID + task.getDeviceId() + ",sessionId=" + session.sessionId());
        return session;
    }

    /** 签到/开门/确认上架/完成：与前端一致，需补货操作权（request） */
    private ReplenishmentTask requireScopedTask(Long userId, Long taskId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_REQUEST);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        // R-03：任务已指派负责人时，签到/确认清单/完成/开门均由负责人本人操作（与开门校验同口径）。
        if (task.getAssigneeUserId() != null && !task.getAssigneeUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.REPLENISHMENT_TASK_ASSIGNEE);
        }
        return task;
    }

    /**
     * 补货员自主发起补货（无审批）：判据 = 补货发起权限 + 柜机在本人数据范围内 + **柜机所属商户开通 FIELD 包**
     * + 柜机已归仓且该仓存在（CB-068 A 档，2026-10-27；不再要求「我是该分仓负责人」）。
     * 通过后直接从该分仓扣账生成出库 + 补货任务，直达补货员任务列表
     * （SATELLITE_WAREHOUSE.md 口径：日常补柜不申请要货）。
     */
    @Transactional
    public ReplenishmentTaskDto selfInitiateTask(Long userId, MerchantSelfReplenishRequest body) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_REQUEST);
        merchantPortalGuard.requireAccess(userId);
        if (body == null || body.deviceId() == null || body.deviceId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 不能为空");
        }
        if (body.lines() == null || body.lines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请至少选择一种商品");
        }
        String deviceId = body.deviceId().trim();
        return runWithDeviceLock(deviceId, () -> doSelfInitiateTask(userId, body, deviceId));
    }

    private ReplenishmentTaskDto doSelfInitiateTask(Long userId, MerchantSelfReplenishRequest body, String deviceId) {
        // CONCURRENCY: 外层 selfInitiateTask 已持设备级分布式锁 runWithDeviceLock(replenishmentDeviceLockKey)，
        // 并以 clientRequestNo 唯一键/90s 短窗幂等 + 分仓出库原子扣减兜并发。
        DeviceInfo device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        // CB-070：四类拒绝各说各话，别再让商户「猜是哪种成因」
        if (!merchantScopeService.canAccessDevice(userId, deviceId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "柜机 " + deviceId + " 不在你的数据范围内，请联系管理员为该账号分配商户或货柜");
        }
        // D28-A9（2026-10-29 用户拍板「取更严」）：发起腿补上 FIELD 包判据，与其余入口同一条链。
        // 改前本方法是全链路**唯一**只判裸数据范围的入口（建议/明细/上限/签到/开门/预览都走
        // requireDevicePack(FIELD)）⇒「没开包的商户名下柜机能扣分仓库存生成出库，却看不到补货建议」：
        // 会动库存的写腿比只读的读腿还松。
        merchantFeaturePackService.requireDevicePack(userId, deviceId, MerchantFeaturePacks.FIELD);
        String homeWarehouseId = device.getHomeWarehouseId();
        if (homeWarehouseId == null || homeWarehouseId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "柜机 " + deviceId + " 未绑定所属分仓，请先在「柜机管理」配置所属仓库后再发起补货");
        }
        // CB-068 A 档（用户 2026-10-27 拍板）：自主发起的仓级判据从「我是该仓 manager_user_id」放宽为
        // 「柜机归该仓 + 柜机在本人数据范围内」——行业口径是「补货角色 × 名下机器」，单人负责人是
        // 主责/默认派单人，不是权限闸。资损面一律未放宽：设备行锁、clientRequestNo 幂等、
        // 单行/单 SKU 数量上限、出库按仓内台账实扣，照旧。
        warehouseService.requireWarehouseExists(homeWarehouseId.trim());

        // 接口层审计（2026-10-20）H2 + V401 收口（2026-10-23）：
        // 正式幂等契约——客户端提交意图生成 clientRequestNo，超时重试复用同键，
        // 服务端按键幂等返回原任务（V401 唯一索引兜并发）。
        // 90s 短窗去重（notes 兜底）仅对**未带键**的旧客户端生效：
        // 带键请求若仍走短窗，90s 内的第二次合法补货会被误判为重试（窗口判据无法区分意图）。
        String clientRequestNo =
                body.clientRequestNo() == null ? "" : body.clientRequestNo().trim();
        if (clientRequestNo.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clientRequestNo 过长（最多 64 字符）");
        }
        if (!clientRequestNo.isEmpty()) {
            Optional<ReplenishmentTask> replay = taskRepository.findByClientRequestNo(clientRequestNo);
            if (replay.isPresent()) {
                ReplenishmentTask original = replay.get();
                if (!deviceId.equals(original.getDeviceId())) {
                    // 键被其他设备占用：拒绝而非返回他人任务（既防误出库也防越权读）
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "clientRequestNo 已被其他设备的提交占用");
                }
                // 幂等键绑定操作人：同柜不同人复用同键不得回放他人任务（既吞掉本次意图、
                // 也越权读到他人任务）。创建人以 notes 的 self-initiated 标记为准（改派不改变
                // 创建人，合法重试不受改派影响）；标记缺失的存量任务退回 assignee 判据，
                // 两者皆缺失才放行（V401 前存量行无从核对，不阻断其重试）。
                Long creatorId = selfInitiatedCreatorId(original);
                if (creatorId != null && !creatorId.equals(userId)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "clientRequestNo 已被其他操作人的提交占用，请重新提交生成新任务");
                }
                // 幂等键绑定提交明细：同键同柜但 SKU/数量已变不是重试，是新意图——
                // 直接回放旧任务会静默吞掉改量（此前仅备货页前端指纹拦截，直连 API /
                // 自主补货页无保护）。以原任务出库行聚合量为原始载荷真值核对，
                // 不一致 fail-closed 409，引导换新键真提一次；原任务无出库行
                // （存量/异常行）无从核对时不阻断回放。
                assertReplayPayloadMatches(original, deviceId, body);
                // R2-B1：回放只看 deviceId ⇒ 任务被**取消**后用同一键重提，会被回放成
                // 「已生成（任务 xxx）」而实际什么都没建（前端整页假成功、商户以为已备货）。
                // 取消态必须拒，让前端换新键真开一次。
                // 注意 COMPLETED 仍按 V401 幂等契约回放原任务（见 MerchantSelfReplenishTest
                // .selfInitiate_replaysSameClientRequestNo —— 超时重试要能拿回真实存在的任务）。
                if ("CANCELLED".equals(original.getStatus())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "上次提交的补货任务已取消，请重新提交生成新任务");
                }
                return replenishmentService.getTaskDto(original.getTaskId());
            }
        } else {
            // 旧客户端兼容：同设备+同用户+self-initiated notes 在窗口期内已有 PENDING 任务
            // ⇒ 视为超时重试，幂等返回原任务。runWithDeviceLock 已按设备串行化，查询无并发竞态。
            String selfNotes = "self-initiated by user " + userId;
            // M6：notes 现带商户备注（标记 + 换行备注），去重改前缀查 + 创建人精确核对。
            List<ReplenishmentTask> recentSelf = taskRepository
                    .findByDeviceIdAndNotesPrefixAndCreatedAtSince(
                            deviceId, selfNotes, Instant.now().minusSeconds(90));
            ReplenishmentTask duplicate = recentSelf.stream()
                    .filter(t -> "PENDING".equals(t.getStatus()))
                    .filter(t -> userId.equals(selfInitiatedCreatorId(t)))
                    .findFirst()
                    .orElse(null);
            if (duplicate != null) {
                return replenishmentService.getTaskDto(duplicate.getTaskId());
            }
        }

        // SKU 存在性批量点查（禁逐行 findById N+1）；数量/存在性报错仍按行序判定。
        Set<String> existingSkuIds = skuCatalogRepository.findBySkuIds(
                        body.lines().stream()
                                .filter(l -> l != null && l.skuId() != null && !l.skuId().isBlank())
                                .map(l -> l.skuId().trim())
                                .distinct().toList())
                .stream().map(SkuCatalog::getSkuId).collect(Collectors.toSet());
        Map<String, Long> totals = new LinkedHashMap<>();
        for (MerchantSelfReplenishLine line : body.lines()) {
            if (line == null || line.skuId() == null || line.skuId().isBlank()) {
                continue;
            }
            int qty = line.qty() != null ? line.qty() : 0;
            if (qty <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "补货数量必须大于 0");
            }
            // AU-090：单行数量上界（此前仅判 >0，无上限）
            if (qty > MAX_REQUESTED_QTY_PER_LINE) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "单品要货数量超过上限（最多 " + MAX_REQUESTED_QTY_PER_LINE + "）");
            }
            if (!existingSkuIds.contains(line.skuId().trim())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.SKU_NOT_FOUND);
            }
            // AU-090：同 SKU 聚合用 long 累加并夹上限——Integer::sum 溢出为负量会直贯出库行/seed 行
            String skuId = line.skuId().trim();
            long sum = totals.getOrDefault(skuId, 0L) + qty;
            if (sum > MAX_REQUESTED_QTY_PER_SKU) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "同一商品补货总量超过上限（最多 " + MAX_REQUESTED_QTY_PER_SKU + "）");
            }
            totals.put(skuId, sum);
        }
        if (totals.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请至少选择一种有效商品");
        }
        Map<String, Integer> skuQty = new LinkedHashMap<>();
        totals.forEach((skuId, total) -> skuQty.put(skuId, total.intValue()));
        // R-02：自发补货同样受柜机容量约束（此前只封 1000/5000，可超 capacity 上柜）。
        replenishmentService.assertSelfReplenishCapacity(deviceId, skuQty);

        LocalDate planned = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        ReplenishmentRoute route = new ReplenishmentRoute();
        route.setRouteName(DisplayIds.selfReplenRouteName(planned, device.getDeviceName()));
        route.setPlannedDate(planned);
        route.setStatus("PLANNED");
        // MA-658：自助补货也必须有操作人归属——补货员效率报表与理货台账按 assignee_user_id 统计，
        // 此前留空导致真机补货任务 1119 在台账/效率报表完全不可见。
        route.setAssigneeUserId(userId);
        route = routeRepository.save(route);

        ReplenishmentTask task = new ReplenishmentTask();
        task.setRouteId(route.getRouteId());
        task.setDeviceId(deviceId);
        task.setStatus("PENDING");
        task.setAssigneeUserId(userId);
        // M6：商户备注此前被服务端丢弃（DTO 有 notes、落库只写标记）——补货员在现场
        // 看不到「多带两箱水」这类备注。标记保留在首行（创建人/去重判据），备注附后。
        task.setNotes(selfInitiatedNotes(userId, body.notes()));
        // V401：键为空时不写入（NULL 不受唯一索引约束，旧客户端行为不变）
        task.setClientRequestNo(clientRequestNo.isEmpty() ? null : clientRequestNo);
        try {
            task = taskRepository.save(task);
        } catch (DuplicateKeyException e) {
            // 跨柜/跨人同键并发：设备锁只串行同柜，两柜同键可同时越过上面的按键查询，
            // 最终由 V401 唯一索引 uk_replenishment_task_client_request_no 拦下。
            // 转 409 明确拒绝（整单事务回滚、不记错柜），不得以 500 冒充系统错误
            // 让前端按传输错误同键无限重试。仅带键时才可能是该索引冲突，无键原样抛出。
            if (clientRequestNo.isEmpty()) {
                throw e;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "clientRequestNo 已被其他提交占用，请重新提交生成新任务");
        }

        // 所有商品补货必须有仓库出库来源（采购/调拨等入库后再出库）；仓库无可用库存时禁止凭空生成补货任务。
        Long outboundId = warehouseService.tryCreateOutboundFromLines(
                route.getRouteId(), deviceId, userId, skuQty, null, "merchant self replenish");
        if (outboundId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "分仓暂无可用库存，请先完成采购入库或调拨入库后再发起补货");
        }
        warehouseService.assertOutboundCoversRequest(outboundId, deviceId, skuQty);
        task.setOutboundId(outboundId);
        taskRepository.save(task);
        // 草稿出库行即可生成现场补货明细，无需等发运
        replenishmentService.generateLinesFromOutbound(outboundId);

        auditService.appendLog(userId, "MERCHANT_SELF_REPLENISH", REPLENISHMENT_TASK,
                String.valueOf(task.getTaskId()),
                "device=" + deviceId + (outboundId != null ? ",outbound=" + outboundId : ",outbound=none"));
        return replenishmentService.getTaskDto(task.getTaskId());
    }

    /** M6：任务 notes = 创建人标记首行 + 商户备注（限长 200，防超长文本撑爆列/列表）。 */
    static String selfInitiatedNotes(Long userId, String remark) {
        String marker = "self-initiated by user " + userId;
        if (remark == null || remark.isBlank()) {
            return marker;
        }
        String trimmed = remark.trim();
        if (trimmed.length() > 200) {
            trimmed = trimmed.substring(0, 200);
        }
        return marker + "\n备注：" + trimmed;
    }

    /** 自主补货任务的创建人：notes 标记优先（改派不改创建人），缺失时退回 assignee。 */
    private static Long selfInitiatedCreatorId(ReplenishmentTask task) {
        String notes = task.getNotes();
        String prefix = "self-initiated by user ";
        if (notes != null && notes.startsWith(prefix)) {
            // M6：标记后可能带换行备注，只取首行数字段解析。
            String rest = notes.substring(prefix.length()).trim();
            int end = 0;
            while (end < rest.length() && Character.isDigit(rest.charAt(end))) {
                end++;
            }
            if (end > 0) {
                try {
                    return Long.parseLong(rest.substring(0, end));
                } catch (NumberFormatException ignored) {
                    // 标记损坏按缺失处理，落到 assignee 判据
                }
            }
        }
        return task.getAssigneeUserId();
    }

    /**
     * 回放载荷核对：本次明细按 SKU 聚合后须与原任务出库行聚合量完全一致。
     * 出库行是建单时 assertOutboundCoversRequest 核对过的原始载荷真值
     * （分批拆行只影响行数、不影响聚合量）；原任务无出库/无出库行时无从核对，放行回放。
     */
    private void assertReplayPayloadMatches(ReplenishmentTask original, String deviceId,
                                            MerchantSelfReplenishRequest body) {
        if (original.getOutboundId() == null) {
            return;
        }
        Map<String, Long> allocated = new LinkedHashMap<>();
        for (WarehouseOutboundLine line : warehouseService
                .outboundLinesForDevice(original.getOutboundId(), deviceId)) {
            if (line == null || line.getSkuId() == null || line.getSkuId().isBlank()
                    || line.getQuantity() <= 0) {
                continue;
            }
            allocated.merge(line.getSkuId().trim(), (long) line.getQuantity(), Long::sum);
        }
        if (allocated.isEmpty()) {
            return;
        }
        Map<String, Long> requested = new LinkedHashMap<>();
        for (MerchantSelfReplenishLine line : body.lines()) {
            if (line == null || line.skuId() == null || line.skuId().isBlank()) {
                continue;
            }
            requested.merge(line.skuId().trim(),
                    line.qty() == null ? 0L : line.qty().longValue(), Long::sum);
        }
        if (!allocated.equals(requested)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "本次提交明细与该 clientRequestNo 的原任务不一致，请重新提交生成新任务");
        }
    }

    static String replenishmentDeviceLockKey(String deviceId) {
        return "merchant:replen:device:" + deviceId;
    }

    private <T> T runWithDeviceLock(String deviceId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(replenishmentDeviceLockKey(deviceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该设备补货处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(replenishmentDeviceLockKey(deviceId));
        }
    }

    private static String displayUserName(UserInfo user) {
        if (user == null) return null;
        if (user.getName() != null && !user.getName().isBlank()) return user.getName().trim();
        if (user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank()) return user.getPhoneNumber().trim();
        return user.getUserId() != null ? String.valueOf(user.getUserId()) : null;
    }

    @Transactional
    public FileAttachmentDto uploadTaskEvidence(Long userId, Long taskId, org.springframework.web.multipart.MultipartFile file) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_REQUEST);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        return fileAttachmentService.uploadReplenishmentEvidence(userId, taskId, file);
    }

    @Transactional(readOnly = true)
    public List<FileAttachmentDto> listTaskEvidence(Long userId, Long taskId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        return fileAttachmentService.listReplenishmentEvidence(taskId);
    }

    /**
     * 商户自查本柜补货作业录像（CB-078）：只读、按任务、逐片短时效签名。
     *
     * <p>闸与 {@link #listTaskEvidence} 同一套。权限点<b>刻意复用</b>补货页既有的
     * {@code merchant:replenishment:view} 而<b>不复用</b>运营侧 {@code ops:device:video}：
     * 商户与运营是两个授权主体，给商户开录像不等于给商户开运营后台权限。</p>
     *
     * <p>🔴 不出对象键：清单里的 url 是服务端逐片签发的预签名地址（DC-11 受控读路径，同 CB-029/030），
     * 设备上报的原始地址一律不外发。无台账行回 {@code source=NONE}、空清单，不是 404。</p>
     */
    @Transactional(readOnly = true)
    public OrderVideoPlaylistDto listTaskVideos(Long userId, Long taskId) {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        return JiangyiOrderVideoService.playlist(jiangyiOrderVideoService.playByTask(taskId));
    }

    @Transactional(readOnly = true)
    public void streamTaskEvidence(Long userId, Long taskId, Long fileId, jakarta.servlet.http.HttpServletResponse response)
            throws java.io.IOException {
        permissionService.requirePermission(userId, MERCHANT_REPLENISHMENT_VIEW);
        merchantPortalGuard.requireAccess(userId);
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        merchantFeaturePackService.requireDevicePackOrAssignedOpenTask(
                userId, task.getDeviceId(), task.getAssigneeUserId(), task.getStatus());
        FileAttachment row = fileAttachmentService.requireReplenishmentEvidence(taskId, fileId);
        fileAttachmentService.stream(row, response);
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim())) {
            return null;
        }
        return value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

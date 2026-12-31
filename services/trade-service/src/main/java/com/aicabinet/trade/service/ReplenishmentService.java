package com.aicabinet.trade.service;



import com.aicabinet.common.dto.*;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.DeviceLocationSupport;
import com.aicabinet.trade.support.SkuDisplayNames;
import com.aicabinet.trade.support.SkuOnShelf;
import com.aicabinet.trade.support.SkuStockLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;

import com.aicabinet.trade.domain.DeviceSkuInventoryId;

import com.aicabinet.trade.domain.DeviceSkuLot;

import com.aicabinet.trade.domain.PullOffTask;

import com.aicabinet.trade.domain.ReplenishmentRoute;

import com.aicabinet.trade.domain.ReplenishmentTask;

import com.aicabinet.trade.domain.ReplenishmentTaskLine;

import com.aicabinet.trade.domain.UserInfo;

import com.aicabinet.trade.domain.WarehouseOutboundLine;

import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.PrepOrderMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;

import com.aicabinet.trade.mapper.DeviceSkuLotMapper;

import com.aicabinet.trade.mapper.PullOffTaskMapper;

import com.aicabinet.trade.mapper.ReplenishmentRouteMapper;

import com.aicabinet.trade.mapper.ReplenishmentTaskLineMapper;

import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;

import com.aicabinet.trade.mapper.UserInfoMapper;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;

import org.springframework.http.HttpStatus;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import org.springframework.transaction.annotation.Transactional;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import org.springframework.web.server.ResponseStatusException;



import jakarta.annotation.PreDestroy;

import java.time.Instant;

import java.time.LocalDate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import java.util.stream.Collectors;



@Service

public class ReplenishmentService {
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String RESTOCK = "RESTOCK";
    /** 下架行类型（唯一另一合法值；与 InventoryLotService.applyReplenishmentLine 的 apply 白名单同口径）。 */
    private static final String PULL_OFF = "PULL_OFF";
    private static final String STATUS_PENDING = "PENDING";
    private static final String PLANNED = "PLANNED";
    /** 出库单状态（与 WarehouseService 内部常量同口径，那边是 private，故此处本地复写）。 */
    private static final String OUTBOUND_DRAFT = "DRAFT";
    private static final String OUTBOUND_RECEIVED = "RECEIVED";


    private static final Logger log = LoggerFactory.getLogger(ReplenishmentService.class);

    private final DeviceSkuInventoryMapper inventoryRepository;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final ReplenishmentService self;

    private final ReplenishmentRouteMapper routeRepository;

    private final ReplenishmentTaskMapper taskRepository;

    private final ReplenishmentTaskLineMapper taskLineRepository;

    private final RoutePlanningService routePlanningService;

    private final InventoryLotService inventoryLotService;

    private final DeviceSkuLotMapper lotRepository;

    private final PullOffTaskMapper pullOffTaskRepository;

    private final ObjectMapper objectMapper;

    private final WarehouseService warehouseService;

    private final DeviceInfoMapper deviceRepository;

    private final DeviceSlotService deviceSlotService;
    private final RestockGravityEvidenceService gravityEvidenceService;

    private final InTransitService inTransitService;

    private final SessionService sessionService;

    private final NotificationService notificationService;
    private final DistributedLockService distributedLockService;
    private final SystemConfigService systemConfigService;
    private final SkuCatalogMapper skuCatalogMapper;

    /**
     * CB-104 收口（V568，2026-12-15 审查 P1）：补货任务完成 ⇒ 关联备货单 LOCKED → COMPLETED。
     *
     * <p>用可选字段注入而不是加构造参数：本类有 14 个单测用 {@code new ReplenishmentService(...)}
     * 手工构造，加参数要同批改 14 处；而该依赖只在「完成」这一步用到，缺了也不能阻断任务完成。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PrepOrderMapper prepOrderMapper;

    /**
     * 第9轮残留：转派目标校验依赖（同 prepOrderMapper 理由走可选字段注入，不改构造器签名、
     * 不连带改 14 处手工构造单测）。与 prepOrderMapper 不同：这组是**权限/范围闸**，
     * 缺注入时 {@link #validateReassignTarget} fail-closed 拒绝转派，绝不放行未校验目标。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserInfoMapper userInfoRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PermissionService permissionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MerchantFeaturePackService merchantFeaturePackService;

    /** 第10轮批次3 下架治理：超阈值审批/报损台账/审计（可选字段注入，不改构造器签名）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ApprovalWorkflowService approvalWorkflowService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.mapper.InventoryWriteOffMapper writeOffRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AdminAuditService auditService;

    /**
     * 将邑「补货后库存同步」专用单线程执行器（R2-B7）。
     *
     * <p>该同步是**厂商 HTTP 调用**，原先跑在 completeTask 的事务 + 任务行锁内：厂商慢时
     * 小程序 20s 超时但任务其实已完成，重试再撞同一段同步、再超时。改为「事务提交后」
     * 投递到这条专用线程执行，既出事务、也出请求线程。单线程是刻意的——同一厂商接口
     * 串行提交，避免多柜并发同步互相覆盖（线程命名/daemon/@PreDestroy 对齐 DeviceCommandTracker）。
     */
    private final ExecutorService jiangyiRestockSyncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "jiangyi-restock-sync");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    void shutdownJiangyiRestockSyncExecutor() {
        jiangyiRestockSyncExecutor.shutdownNow();
    }



    public ReplenishmentService(DeviceSkuInventoryMapper inventoryRepository,

                                ReplenishmentRouteMapper routeRepository,

                                ReplenishmentTaskMapper taskRepository,

                                ReplenishmentTaskLineMapper taskLineRepository,

                                RoutePlanningService routePlanningService,

                                InventoryLotService inventoryLotService,

                                DeviceSkuLotMapper lotRepository,

                                PullOffTaskMapper pullOffTaskRepository,

                                ObjectMapper objectMapper,

                                WarehouseService warehouseService,
                                DeviceInfoMapper deviceRepository,
                                DeviceSlotService deviceSlotService,
                                InTransitService inTransitService,
                                @org.springframework.context.annotation.Lazy SessionService sessionService,
                                NotificationService notificationService,
                                DistributedLockService distributedLockService,
                                SystemConfigService systemConfigService,
            SkuCatalogMapper skuCatalogMapper,
                                RestockGravityEvidenceService gravityEvidenceService,
                                @Lazy ReplenishmentService self) {

        this.inventoryRepository = inventoryRepository;

        this.routeRepository = routeRepository;

        this.taskRepository = taskRepository;

        this.taskLineRepository = taskLineRepository;

        this.routePlanningService = routePlanningService;

        this.inventoryLotService = inventoryLotService;

        this.lotRepository = lotRepository;

        this.pullOffTaskRepository = pullOffTaskRepository;

        this.objectMapper = objectMapper;

        this.warehouseService = warehouseService;
        this.deviceRepository = deviceRepository;
        this.deviceSlotService = deviceSlotService;
        this.inTransitService = inTransitService;
        this.sessionService = sessionService;
        this.notificationService = notificationService;
        this.distributedLockService = distributedLockService;
        this.systemConfigService = systemConfigService;
        this.skuCatalogMapper = skuCatalogMapper;
        this.gravityEvidenceService = gravityEvidenceService;

        this.self = self;
    }



    @Transactional(readOnly = true)

    public List<DeviceInventoryDto> listInventory(java.util.Collection<String> deviceIds, boolean lowStockOnly) {

        List<DeviceSkuInventory> rows;

        if (deviceIds != null && deviceIds.isEmpty()) {
            // 范围为空 = 一台柜机都看不见（别退化成「不限」，那是越权）
            return List.of();
        }
        if (deviceIds != null) {
            // 刻意不用 findLowStockByDeviceIds：那条 SQL 额外收 'DEPLOYED' 生命周期并 LIMIT 500，
            // 口径与本方法的「按设备取行 + 内存 warning()/onShelfOnly」不同（会漏未部署柜机、会截断）。
            // 这里只把「取哪些柜机的行」下推，低库存判据仍走下面同一条 Java 路径。
            rows = inventoryRepository.findByIdDeviceIdIn(deviceIds);
        } else if (lowStockOnly) {
            rows = inventoryRepository.findLowStockLimit(500);
        } else {
            rows = inventoryRepository.findAllLimit(2000);
        }

        Map<String, Map<String, Integer>> sellableByDevice = new java.util.HashMap<>();
        Map<String, java.util.Set<String>> lotSkusByDevice = new java.util.HashMap<>();
        Map<String, String> unitBySku = loadUnitBySku(rows.stream()
                .map(inv -> inv.getId() == null ? null : inv.getId().getSkuId())
                .filter(s -> s != null && !s.isBlank())
                .collect(Collectors.toSet()));
        List<DeviceInventoryDto> dtos = rows.stream()
                .map(inv -> toInventoryDto(inv, sellableByDevice, lotSkusByDevice, unitBySku))
                .toList();
        if (lowStockOnly) {
            // 低库存/缺货面只收在架 SKU（2026-10-30 拍板）：下架行可能仍压着账面，
            // 清零前靠假库存隐身、清零后会被读成缺货——都不得进「需补货」视图。
            // 判据与 WarehouseService.onlyOnShelf / DeviceAssetService 缺货面同一条。
            return onShelfOnly(dtos.stream()
                    .filter(d -> SkuStockLevel.of(d.quantity(), d.lowThreshold()).warning())
                    .toList());
        }
        return dtos;

    }

    /** 低库存面过滤：只保留 {@code sku_catalog.status=ACTIVE} 的行。 */
    private List<DeviceInventoryDto> onShelfOnly(List<DeviceInventoryDto> rows) {
        if (rows.isEmpty()) {
            return rows;
        }
        Set<String> skuIds = rows.stream().map(DeviceInventoryDto::skuId)
                .filter(s -> s != null && !s.isBlank())
                .collect(Collectors.toSet());
        if (skuIds.isEmpty()) {
            return rows;
        }
        Set<String> onShelf = skuCatalogMapper.selectList(Wrappers.<com.aicabinet.trade.domain.SkuCatalog>lambdaQuery()
                        .in(com.aicabinet.trade.domain.SkuCatalog::getSkuId, skuIds))
                .stream()
                .filter(SkuOnShelf::isOnShelf)
                .map(com.aicabinet.trade.domain.SkuCatalog::getSkuId)
                .collect(Collectors.toSet());
        // V677：商户端已下架（柜×商品行 off_shelf_at 非空）同样不进低库存/缺货待办
        Set<String> deviceIds = rows.stream().map(DeviceInventoryDto::deviceId)
                .filter(d -> d != null && !d.isBlank())
                .collect(Collectors.toSet());
        Set<String> offShelfKeys = new java.util.HashSet<>();
        if (!deviceIds.isEmpty()) {
            for (DeviceSkuInventory off : inventoryRepository.findOffShelfRowsByDeviceIds(deviceIds)) {
                if (off != null && off.getDeviceId() != null && off.getSkuId() != null) {
                    offShelfKeys.add(off.getDeviceId() + "::" + off.getSkuId());
                }
            }
        }
        return rows.stream()
                .filter(d -> onShelf.contains(d.skuId()))
                .filter(d -> !offShelfKeys.contains(d.deviceId() + "::" + d.skuId()))
                .toList();
    }



    @Transactional

    public DeviceInventoryDto upsertInventory(Long operatorId, DeviceInventoryDto body) {
        // CONCURRENCY: 乐观锁 version 校验（OptimisticLocking.requireMatchingInventoryVersion）+ 数量仅允许与当前一致

        // MA-104：负 quantity 污染短缺计算、空 deviceId/skuId 造主键残行——写侧闸
        if (body.deviceId() == null || body.deviceId().isBlank()
                || body.skuId() == null || body.skuId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId/skuId 必填");
        }
        if (body.quantity() < 0 || body.capacity() < 0 || body.lowThreshold() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "quantity/capacity/lowThreshold 不能为负");
        }

        DeviceSkuInventoryId id = new DeviceSkuInventoryId(body.deviceId(), body.skuId());

        var existing = inventoryRepository.findById(id);
        DeviceSkuInventory inv = existing.orElseGet(() -> {

            DeviceSkuInventory n = new DeviceSkuInventory();

            n.setId(id);

            return n;

        });
        if (existing.isPresent()) {
            com.aicabinet.trade.support.OptimisticLocking.requireMatchingInventoryVersion(
                    body.inventoryVersion(), inv.getVersion());
        }

        // 有批次账本时 quantity 只能由 lot 汇总同步，禁止手改汇总表造成虚库存
        if (inventoryLotService.deviceUsesLotLedger(body.deviceId())) {
            inventoryLotService.syncAggregateInventory(body.deviceId(), body.skuId());
            inv = inventoryRepository.findById(id).orElse(inv);
        } else {
            // 2026-12-23 原语层收口：无批次柜也不得直写数量；正向增加必须走盘盈调整单审批，
            // 负向扣减必须走 FEFO/报损入口。此处只接受 quantity 与当前值一致（改容量/阈值元数据）。
            int currentQty = existing.map(DeviceSkuInventory::getQuantity).orElse(0);
            if (body.quantity() != currentQty) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "柜机库存数量调整必须走补货/盘点/报损入口，禁止直接覆盖数量");
            }
            inv.setQuantity(currentQty);
        }

        inv.setCapacity(body.capacity());

        inv.setLowThreshold(body.lowThreshold());

        return toInventoryDto(inventoryRepository.save(inv));

    }



    /** 补货路线全量（导出面）：设备范围下推，`null`=不限、空集=无可见柜机。R23X C43。 */
    @Transactional(readOnly = true)
    public List<ReplenishmentRouteDto> listRoutes(java.util.Collection<String> deviceIds) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        java.util.Collection<Long> routeIds = null;
        if (deviceIds != null) {
            routeIds = taskRepository.findDistinctRouteIdsByDeviceIds(deviceIds);
            if (routeIds == null || routeIds.isEmpty()) {
                return List.of();
            }
        }
        List<ReplenishmentRoute> routes = routeIds == null
                ? routeRepository.findAllByOrderByRouteIdAsc()
                : routeRepository.findByRouteIdInOrderByRouteIdAsc(List.copyOf(routeIds));
        return routes.stream()

                .map(this::toRouteDto)

                .toList();

    }

    /**
     * 补货路线分页：设备范围**下推**（`null`=不限，空集=无可见柜机）。
     *
     * <p>路线本身没有 device_id 列，范围落在「路线上挂了哪些柜机的任务」——
     * 先取设备集合内的任务路线 ID，再让路线分页跑 {@code route_id IN (…)}，
     * LIMIT 落在过滤之后。R23X C43：原实现只收单值 deviceId，运营不传即全平台路线。
     */
    @Transactional(readOnly = true)
    public PageResult<ReplenishmentRouteDto> listRoutesPage(
            java.util.Collection<String> deviceIds, int page, int size) {
        return listRoutesPage(deviceIds, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<ReplenishmentRouteDto> listRoutesPage(
            java.util.Collection<String> deviceIds, String keyword, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new PageResult<>(List.of(), p, s, 0);
        }
        java.util.Collection<Long> routeIds = null;
        if (deviceIds != null) {
            routeIds = taskRepository.findDistinctRouteIdsByDeviceIds(deviceIds);
            if (routeIds == null || routeIds.isEmpty()) {
                // 范围内没有任何补货任务 ⇒ 没有可见路线（不能当成「不限」返回全量）
                return new PageResult<>(List.of(), p, s, 0);
            }
        }
        var result = routeRepository.searchPage(routeIds, keyword, p, s);
        List<ReplenishmentRouteDto> items = result.getRecords().stream().map(this::toRouteDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /** 到期下架告警分页：设备范围下推（`null`=不限，空集=无可见柜机）。R23X C43。 */
    @Transactional(readOnly = true)
    public PageResult<PullOffTaskDto> listOpenPullOffTasksPage(
            java.util.Collection<String> deviceIds, int page, int size) {
        return listOpenPullOffTasksPage(deviceIds, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<PullOffTaskDto> listOpenPullOffTasksPage(
            java.util.Collection<String> deviceIds, String keyword, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = pullOffTaskRepository.searchPage("OPEN", deviceIds, keyword, p, s);
        List<PullOffTaskDto> items = result.getRecords().stream().map(this::toPullOffDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /**
     * 履约任务分页：设备范围下推（`null`=不限，空集=无可见柜机）。R23X C43。
     *
     * <p>{@code keyword}（任务号 / 柜号 / 柜机名）与 {@code unassignedOnly} 由
     * {@link ReplenishmentTaskMapper#searchPage} 在 SQL 里过滤，records 与 total 同步收窄；
     * 徽章计数仍走 {@link #unassignedRestockByTask}，两者判据同源（含开门柜排除）。</p>
     */
    @Transactional(readOnly = true)
    public PageResult<ReplenishmentFulfillmentTaskDto> listFulfillmentTasksPage(
            java.util.Collection<String> deviceIds, String status, String keyword,
            boolean unassignedOnly, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = taskRepository.searchPage(deviceIds, status, keyword, unassignedOnly, p, s);
        // N+1 优化（2026-12-10）：整页一次性 prefetch device + route，原先两层逐行查
        Map<String, DeviceInfo> deviceMap = prefetchDevices(result.getRecords());
        Map<Long, ReplenishmentRoute> routeMap = prefetchRoutes(result.getRecords());
        // 徽章计数整页只聚合一次：原先写在逐行 map 里，同一条聚合 SQL 会按页行数重复跑
        Map<Long, Integer> unassignedByTask = unassignedRestockByTask(result.getRecords());
        List<ReplenishmentFulfillmentTaskDto> items = result.getRecords().stream()
                .map(task -> toFulfillmentTaskDto(task,
                        routeMap.get(task.getRouteId()), unassignedByTask, deviceMap, routeMap))
                .toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    /**
     * 批量聚合各任务「未分配货道的 RESTOCK 行数」（applied=false 且 slot_id 空）。
     * CB-038（2026-10-14）重建「待分配」能力：替代已删的 admin 端逐任务拉明细（N 次请求），
     * 改为列表一次聚合；一台任务 0 = 货道全就绪。
     *
     * <p>铁律 78：开门柜（判据=将邑绑定）按商品备货，补货行恒无货道（{@code slot_id} 为空是常态，
     * 见 {@link #applyPendingReplenishmentLines} 的归一逻辑），对它们「待分配」恒等「未上架行数」⇒ 徽章常亮、
     * 「仅待分配」筛选命中全部开门柜。故开门柜任务一律不计数。
     *
     * <p>🔴 同一判据在 {@link ReplenishmentTaskMapper#searchPage} 里还有一份 SQL 版（服务端筛选
     * 「仅含待分配行」），改这里必须同步改那里，否则筛选命中的行会没有徽章。
     */
    private Map<Long, Integer> unassignedRestockByTask(List<ReplenishmentTask> tasks) {
        if (tasks.isEmpty()) {
            return new java.util.HashMap<>();
        }
        List<Long> taskIds = tasks.stream()
                .map(ReplenishmentTask::getTaskId)
                .filter(java.util.Objects::nonNull)
                .toList();
        if (taskIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        List<Map<String, Object>> rows = taskLineRepository.selectMaps(Wrappers.<ReplenishmentTaskLine>query()
                .select("task_id", "COUNT(*) AS cnt")
                .in("task_id", taskIds)
                .eq("applied", false)
                .eq("line_type", "RESTOCK")
                .and(w -> w.isNull("slot_id").or().eq("slot_id", ""))
                .groupBy("task_id"));
        Map<Long, Integer> byTask = new HashMap<>();
        Map<Long, String> deviceByTask = new HashMap<>();
        for (ReplenishmentTask t : tasks) {
            if (t.getTaskId() != null && t.getDeviceId() != null && !t.getDeviceId().isBlank()) {
                deviceByTask.put(t.getTaskId(), t.getDeviceId().trim());
            }
        }
        Map<String, Boolean> doorByDevice = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Object tid = row.get("task_id");
            Object cnt = row.get("cnt");
            if (tid instanceof Number idNum && cnt instanceof Number cntNum) {
                String device = deviceByTask.get(idNum.longValue());
                if (device != null && doorByDevice.computeIfAbsent(device, deviceSlotService::isDoorCabinet)) {
                    continue;
                }
                byTask.put(idNum.longValue(), cntNum.intValue());
            }
        }
        return byTask;
    }

    @Transactional(readOnly = true)
    public ReplenishmentOpsSummaryDto opsSummary() {
        return opsSummary(null);
    }

    /**
     * 补货页 KPI：pendingTaskCount 按设备范围下推（null=全局不限，空集=0），
     * 状态集与履约列表 status=OPEN / 工作台计数共用 OPEN_STATUSES 单源。
     * fulfilled 按 deviceIds 收窄；plannedRoutes 经任务 route_id 反查范围内路线再计数
     *（null=全局，空集=0）。
     */
    @Transactional(readOnly = true)
    public ReplenishmentOpsSummaryDto opsSummary(java.util.Collection<String> deviceIds) {
        long pending = deviceIds == null
                ? taskRepository.countByStatusIn(ReplenishmentTaskMapper.OPEN_STATUSES)
                : deviceIds.isEmpty() ? 0L
                : taskRepository.countByStatusInAndDeviceIdIn(
                        ReplenishmentTaskMapper.OPEN_STATUSES, deviceIds);
        // 中危：运营汇总三项同范围——fulfilled/plannedRoutes 此前恒全量，范围账号
        // 看到全平台完成数/路线数与 pending 口径不一致且泄漏他商户规模。
        long fulfilled = deviceIds == null
                ? taskRepository.countByStatusIn(List.of(STATUS_COMPLETED))
                : deviceIds.isEmpty() ? 0L
                : taskRepository.countByStatusInAndDeviceIdIn(
                        List.of(STATUS_COMPLETED), deviceIds);
        long plannedRoutes;
        if (deviceIds == null) {
            Long planned = routeRepository.selectCount(Wrappers.<ReplenishmentRoute>lambdaQuery()
                    .in(ReplenishmentRoute::getStatus, PLANNED, STATUS_IN_PROGRESS));
            plannedRoutes = planned == null ? 0 : planned;
        } else if (deviceIds.isEmpty()) {
            plannedRoutes = 0L;
        } else {
            java.util.Collection<Long> scopedRouteIds =
                    taskRepository.findDistinctRouteIdsByDeviceIds(deviceIds);
            if (scopedRouteIds == null || scopedRouteIds.isEmpty()) {
                plannedRoutes = 0L;
            } else {
                Long planned = routeRepository.selectCount(Wrappers.<ReplenishmentRoute>lambdaQuery()
                        .in(ReplenishmentRoute::getRouteId, scopedRouteIds)
                        .in(ReplenishmentRoute::getStatus, PLANNED, STATUS_IN_PROGRESS));
                plannedRoutes = planned == null ? 0 : planned;
            }
        }
        // 要货申请已下线（V346）：字段保留以稳定 API 形状，恒为 0
        long pendingRequests = 0L;
        return new ReplenishmentOpsSummaryDto(pending, fulfilled, plannedRoutes, pendingRequests);
    }



    @Transactional

    public ReplenishmentRouteDto planAndCreateRoute(Long operatorId, PlanRouteRequest request) {

        assertHasReplenishmentGap(request);

        RoutePlanningService.PlannedRoute planned = routePlanningService.plan(request);



        ReplenishmentRoute route = new ReplenishmentRoute();

        route.setRouteName(request.routeName() != null ? request.routeName() : "补货路线");

        route.setAssigneeUserId(request.assigneeUserId());

        route.setPlannedDate(request.plannedDate() != null ? request.plannedDate() : LocalDate.now());

        route.setStatus(PLANNED);

        route.setTotalDistanceM(planned.totalDistanceM());

        route.setStartLatitude(request.startLatitude());

        route.setStartLongitude(request.startLongitude());

        try {
            route.setRouteGeoJson(objectMapper.writeValueAsString(planned.waypoints()));
        } catch (Exception ignored) {
            // Route geo JSON is optional metadata; planning result still persists without it.
        }

        route = routeRepository.save(route);



        for (RouteWaypointDto wp : planned.waypoints()) {

            ReplenishmentTask task = new ReplenishmentTask();

            task.setRouteId(route.getRouteId());

            task.setDeviceId(wp.deviceId());

            task.setAssigneeUserId(route.getAssigneeUserId());

            task.setStatus(STATUS_PENDING);

            task.setNotes("seq=" + wp.sequence() + " dist=" + wp.distanceFromPrevM() + "m");

            taskRepository.save(task);
            notifyTaskAssigned(task);

        }

        // 同事务生成出库单：失败则整单回滚，避免吞异常导致 UnexpectedRollback→500 或半成功路线。
        // 业务口径（2026-10-28）：补货=自提自送，无发运环节，建出库单后立即种现场补货明细。
        com.aicabinet.common.dto.WarehouseOutboundDto outbound =
                warehouseService.createOutboundForRoute(route.getRouteId(), null, route.getAssigneeUserId());
        if (outbound != null && outbound.outboundId() != null) {
            self.generateLinesFromOutbound(outbound.outboundId());
        }

        return toRouteDto(route);

    }

    /** 满柜/无缺口时直接 400，避免半成功路线 + 事务回滚 500。 */
    private void assertHasReplenishmentGap(PlanRouteRequest request) {
        List<String> deviceIds = request.deviceIds();
        if (deviceIds == null || deviceIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请至少选择一台设备");
        }
        boolean anyGap = false;
        for (String deviceId : deviceIds) {
            if (deviceId != null && !deviceId.isBlank()) {
                List<ReplenishmentSuggestDto> suggestions = warehouseService.suggestForDevice(deviceId.trim(), true);
                if (suggestions.stream().anyMatch(s -> s.suggestQty() > 0)) {
                    anyGap = true;
                    break;
                }
            }
        }
        if (!anyGap) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.REPLENISHMENT_NO_GAP);
        }
    }



    @Transactional(readOnly = true)
    public List<ReplenishmentSuggestDto> suggestForDevice(String deviceId) {
        return warehouseService.suggestForDevice(deviceId);
    }

    @Transactional(readOnly = true)
    public List<SlotReplenishmentSuggestDto> suggestSlotsForDevice(String deviceId) {
        return deviceSlotService.suggestSlotsForDevice(deviceId);
    }

    /**
     * 历史空任务回填：关联要货单且尚无任何任务行时，按要货数量 seed。
     */
    /** 出库发运后：按出库行自动生成补货任务行（不覆盖已录入的未应用行）。 */
    @Transactional
    public void generateLinesFromOutbound(Long outboundId) {
        for (ReplenishmentTask task : taskRepository.findByOutboundId(outboundId)) {
            generateLinesForTask(task, outboundId);
        }
    }

    private void generateLinesForTask(ReplenishmentTask staleTask, Long outboundId) {
        // 高危10：先锁任务行再判「已有未应用行」——旧实现无锁 check-then-insert，
        // 并发两次发运/建单事件都查到空行、双双生成明细（数量翻倍）。行锁使第二笔
        // 等第一笔提交后重读，届时能看到已生成行并跳过；状态判据也以锁后最新行为准。
        ReplenishmentTask task = taskRepository.findByIdForUpdate(staleTask.getTaskId())
                .orElse(staleTask);
        // R20 P2-1（2026-11-12）：终态一律不复活。旧判据只挡 COMPLETED，于是已被运营
        // 「按空任务取消」的任务会在发运事件到达时被重新生成明细并打回 IN_PROGRESS ——
        // 取消是运营解冻柜机（status=IN_PROGRESS 且 check_in_at≠null 即冻结售卖）的正规手段，
        // 被一次发运悄悄撤销，柜机重新对消费者停售，而屏幕上没人动过它。
        // 这里刻意「跳过 + 告警」而不是抛错：发运是物理事实已经发生的仓储动作，
        // 抛 409 只会把出库单卡在在途、货却已在车上；后续由运营按异常单处理这批货。
        if (!isFulfillableStatus(task.getStatus())) {
            log.warn("generateLinesFromOutbound skipped terminal task task={} status={} outbound={} device={}"
                            + " —— 该出库单对应的补货任务已终态，明细未生成，需人工核对在途货",
                    task.getTaskId(), task.getStatus(), outboundId, task.getDeviceId());
            return;
        }
        if (!taskLineRepository.findByTaskIdAndAppliedFalse(task.getTaskId()).isEmpty()) {
            return;
        }
        List<WarehouseOutboundLine> outboundLines = warehouseService
                .outboundLinesForDevice(outboundId, task.getDeviceId());
        if (outboundLines.isEmpty()) {
            return;
        }
        for (WarehouseOutboundLine ol : outboundLines) {
            saveRestockLinesFromOutbound(task, ol);
        }
        if (!STATUS_IN_PROGRESS.equals(task.getStatus())) {
            task.setStatus(STATUS_IN_PROGRESS);
            taskRepository.save(task);
        }
    }

    private void saveRestockLinesFromOutbound(ReplenishmentTask task, WarehouseOutboundLine ol) {
        // 开门柜按商品备货：不分配货道，整行落 slotId=null（否则走分配路径会把行绑回残留货道，
        // 或 allocated=0 时整行被当成「超容量」丢掉）
        if (deviceSlotService.isDoorCabinet(task.getDeviceId())) {
            ReplenishmentTaskLine line = new ReplenishmentTaskLine();
            line.setTaskId(task.getTaskId());
            line.setLineType(RESTOCK);
            line.setSkuId(ol.getSkuId());
            line.setBatchNo(ol.getBatchNo());
            line.setExpiryDate(ol.getExpiryDate());
            line.setQuantity(ol.getQuantity());
            line.setApplied(false);
            taskLineRepository.save(line);
            return;
        }
        List<DeviceSlotService.SlotRestockAllocation> allocations =
                resolveOutboundSlotAllocations(task.getDeviceId(), ol);
        int allocated = 0;
        for (DeviceSlotService.SlotRestockAllocation alloc : allocations) {
            ReplenishmentTaskLine line = new ReplenishmentTaskLine();
            line.setTaskId(task.getTaskId());
            line.setLineType(RESTOCK);
            line.setSkuId(ol.getSkuId());
            line.setBatchNo(ol.getBatchNo());
            line.setExpiryDate(ol.getExpiryDate());
            line.setQuantity(alloc.quantity());
            line.setSlotId(alloc.slotCode());
            line.setApplied(false);
            taskLineRepository.save(line);
            allocated += alloc.quantity();
        }
        int remain = Math.max(0, ol.getQuantity() - allocated);
        if (remain > 0) {
            log.warn("generateLinesFromOutbound: truncated {} units over capacity task={} sku={} slot={} allocated={}",
                    remain, task.getTaskId(), ol.getSkuId(), ol.getSlotId(), allocated);
        }
    }

    @Transactional
    public ReplenishmentTaskDto checkInTask(Long operatorId, Long taskId, ReplenishmentCheckInRequest request) {
        return runWithTaskLock(taskId, () -> doCheckInTask(taskId, request));
    }

    private ReplenishmentTaskDto doCheckInTask(Long taskId, ReplenishmentCheckInRequest request) {
        ReplenishmentTask task = requireTaskForUpdate(taskId);
        // 终态不可复活（fail-closed）：状态集合与文案跟开门 ensureRestockDoorAllowed **共用一套**。
        // 旧行为只挡「有无可履约明细」，对 CANCELLED 会把状态改回 IN_PROGRESS（见方法末尾 setStatus 分支），
        // 而「取消空任务」正是运营用来解冻柜机的手段；冻结判据是 status=IN_PROGRESS 且 checkInAt≠null
        // ⇒ 一次签到就能撤销运营刚解除的冻结，柜机重新对消费者停售。要复活必须走显式改派/重建任务，
        // 不能靠现场签到把终态改回去。
        if (STATUS_COMPLETED.equals(task.getStatus()) || STATUS_CANCELLED.equals(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_TASK_FINISHED);
        }
        assertTaskHasFulfillableWork(task);
        DeviceInfo device = deviceRepository.findById(task.getDeviceId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.DEVICE_NOT_FOUND));
        boolean deviceHasCoords = DeviceLocationSupport.hasCoords(device);
        boolean requestHasCoords = request != null
                && request.latitude() != null
                && request.longitude() != null;
        boolean requireLocation = systemConfigService.getBoolean(
                SystemConfigService.REPLENISHMENT_CHECK_IN_REQUIRE_LOCATION, true);
        if (requireLocation) {
            // 无坐标拒签（fail-closed）：柜机自己没有点位坐标时**不得**放行。
            // 旧逻辑把「设备无坐标」当成「无需校验」，只在 deviceHasCoords=true 时才要求签到带定位，
            // 于是「建柜时漏填坐标」的柜机永久绕过了地理围栏 —— 那是静默失效，不是宽松策略。
            if (!deviceHasCoords) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        ApiMessages.REPLENISHMENT_CHECK_IN_DEVICE_LOCATION_MISSING);
            }
            if (!requestHasCoords) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        ApiMessages.REPLENISHMENT_CHECK_IN_LOCATION_REQUIRED);
            }
        }
        if (requestHasCoords) {
            int maxDistanceM = systemConfigService.getInt(
                    SystemConfigService.REPLENISHMENT_CHECK_IN_MAX_DISTANCE_M, 500);
            validateCheckInLocation(device, request.latitude(), request.longitude(), maxDistanceM);
            // R-09：定位精度校验（客户端上报 accuracy；旧客户端缺字段不阻断，保持兼容）
            Double accuracy = request.accuracyMeters();
            int maxAccuracyM = 150;
            if (accuracy != null && accuracy > 0 && accuracy > maxAccuracyM) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        String.format("定位精度不足（误差约 %d 米，上限 %d 米），请开启 GPS 到柜前重试",
                                Math.round(accuracy), maxAccuracyM));
            }
            task.setCheckInLat(request.latitude());
            task.setCheckInLng(request.longitude());
        }
        task.setCheckInAt(Instant.now());
        // 走到这里状态只可能是 PENDING / IN_PROGRESS —— 终态已在方法开头被拒，
        // 所以这个分支不再具备「把已取消的任务复活」的能力。
        if (!STATUS_IN_PROGRESS.equals(task.getStatus())) {
            task.setStatus(STATUS_IN_PROGRESS);
        }
        task = taskRepository.save(task);
        reopenRouteIfActive(task.getRouteId());
        return toTaskDto(task);
    }

    /**
     * 签到前须有可履约明细：任务行已存在，或关联出库对该柜已有明细（发运后可生成任务行）。
     * 否则空任务签到会冻柜，且历史上无法 cancel-empty（BUG-010）。
     */
    private void assertTaskHasFulfillableWork(ReplenishmentTask task) {
        if (!taskLineRepository.findByTaskIdOrderByLineIdAsc(task.getTaskId()).isEmpty()) {
            return;
        }
        if (task.getOutboundId() != null
                && warehouseService.hasOutboundLinesForDevice(task.getOutboundId(), task.getDeviceId())) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.REPLENISHMENT_CHECK_IN_NO_LINES);
    }

    private void validateCheckInLocation(DeviceInfo device, double lat, double lng, int maxDistanceM) {
        if (device.getLatitude() == null || device.getLongitude() == null) {
            return;
        }
        if (maxDistanceM <= 0) {
            return;
        }
        double distM = haversineMeters(device.getLatitude(), device.getLongitude(), lat, lng);
        if (distM > maxDistanceM) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    String.format(ApiMessages.REPLENISHMENT_CHECK_IN_TOO_FAR,
                            Math.round(distM), maxDistanceM));
        }
    }

    private static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    @Transactional
    public ReplenishmentRouteDto createRoute(Long operatorId, ReplenishmentRouteDto body) {

        ReplenishmentRoute route = new ReplenishmentRoute();

        route.setRouteName(body.routeName());

        route.setAssigneeUserId(body.assigneeUserId());

        route.setPlannedDate(body.plannedDate() != null ? body.plannedDate() : LocalDate.now());

        route.setStatus(PLANNED);

        route = routeRepository.save(route);



        if (body.tasks() != null) {

            for (ReplenishmentTaskDto t : body.tasks()) {

                ReplenishmentTask task = new ReplenishmentTask();

                task.setRouteId(route.getRouteId());

                task.setDeviceId(t.deviceId());

                task.setAssigneeUserId(t.assigneeUserId() != null ? t.assigneeUserId() : route.getAssigneeUserId());

                task.setStatus(STATUS_PENDING);

                task.setNotes(t.notes());

                taskRepository.save(task);

            }

        }

        return toRouteDto(route);

    }



    @Transactional

    public List<ReplenishmentTaskLineDto> submitTaskLines(Long operatorId, Long taskId,

                                                          SubmitReplenishmentLinesRequest request) {

        return runWithTaskLock(taskId, () -> doSubmitTaskLines(taskId, request));

    }

    private List<ReplenishmentTaskLineDto> doSubmitTaskLines(Long taskId,
                                                             SubmitReplenishmentLinesRequest request) {
        ReplenishmentTask task = requireTaskForUpdate(taskId);
        if (STATUS_COMPLETED.equals(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_TASK_ALREADY_COMPLETED);
        }
        // R20 P2-1：与 generateLinesForTask 同一判据——终态不可复活。旧实现只挡 COMPLETED，
        // 已取消的任务提交明细会把 status 打回 IN_PROGRESS（并重建一批未上架行），
        // 于是「运营取消任务以解冻柜机」被一次改量提交撤销。提交是用户动作，这里按 409 拒绝。
        if (!isFulfillableStatus(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_TASK_FINISHED);
        }
        // 开门柜提交数量按台账封顶（2026-10-28 用户实测 EG943322621391：台账可补 2 件，
        // 小程序数量却能加到 9）。货道柜有 validateRestockLine/自动分配截断两层钳制，
        // 开门柜此前提交与生成两层都不设限，这是缺口不是设计。
        if (deviceSlotService.isDoorCabinet(task.getDeviceId())) {
            // 中危：容量闸并发——只锁本任务时同柜两任务可同时读到同一 room 并双双提交
            // 越容量。加设备级容量锁串行化「读 headroom + 落任务行」，锁延后到事务
            // 完成再释放（unlockAfterTransaction），第二笔在第一笔提交后重读。
            String capacityLockKey = "replenishment:capacity:" + task.getDeviceId();
            if (!distributedLockService.tryLock(capacityLockKey, 60, 5)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "补货容量校验中，请稍后重试");
            }
            distributedLockService.unlockAfterTransaction(capacityLockKey,
                    distributedLockService.startHeartbeat(capacityLockKey, 60));
            assertDoorCabinetHeadroom(task, request);
        }
        // 2026-12-23 P0：补货清单不得凭空追加商品/放大数量——RESTOCK 必须受本任务出库单按 SKU 限额约束
        assertRestockQuantitiesWithinOutbound(task, restockQtyBySkuFromRequest(request), HttpStatus.BAD_REQUEST);
        // 第10轮批次1：提交行自带批次/效期时必须与出库单批次真值一致（防效期洗白）
        assertSubmittedRestockLotsWithinOutbound(task, request);
        // 第10轮批次3 下架治理：封顶不超柜内量（同 SKU/批次多行合计）+ 责任方/去向必填
        assertPullOffGovernance(task, request);
        taskLineRepository.deleteByTaskIdAndAppliedFalse(taskId);
        if (request.lines() != null) {
            for (ReplenishmentTaskLineDto dto : request.lines()) {
                persistSubmittedTaskLine(task, taskId, dto);
            }
        }
        // R-04：确认清单落库时间戳（完成接口以此作为「已核对」的前置判据；
        // 重试/二次确认同样刷新时间戳，不改变幂等重建语义）。
        task.setLinesConfirmedAt(Instant.now());
        if (!STATUS_IN_PROGRESS.equals(task.getStatus())) {
            task.setStatus(STATUS_IN_PROGRESS);
        }
        taskRepository.save(task);
        reopenRouteIfActive(task.getRouteId());
        return self.listTaskLines(taskId);
    }

    /**
     * D28-A5（CB-075）：开门柜可补量的**唯一出处**——提交封顶与商户端录入共用同一个数，
     * 别再各算一层（此前小程序只算「上限 − 在架」，少扣他单在途 ⇒「能加进去、点提交才 400」）。
     * 可补量 = 台账 capacity − 在架 quantity − **他人**在途。
     * 在途必须排除本任务自己的出库单（见 InTransitService.qtyBySkuForDeviceExcludingOutbound、
     * CB-075 结论 ②）：本单已领未上柜就是这一趟要装进柜机的货，扣掉等于自己挡自己上架。
     * capacity≤0 或未建台账行的 SKU 不进结果＝不设限（上限依据缺失时 fail-open，录入容量后自动生效）。
     */
    private Map<String, ReplenishmentHeadroomDto> doorCabinetHeadroomBySku(ReplenishmentTask task) {
        Map<String, DeviceSkuInventory> invBySku = inventoryRepository.findByIdDeviceId(task.getDeviceId())
                .stream()
                .collect(Collectors.toMap(DeviceSkuInventory::getSkuId, i -> i, (a, b) -> a, LinkedHashMap::new));
        Map<String, Integer> otherInTransitBySku = inTransitService
                .qtyBySkuForDeviceExcludingOutbound(task.getDeviceId(), task.getOutboundId());
        Map<String, ReplenishmentHeadroomDto> headroomBySku = new LinkedHashMap<>();
        for (DeviceSkuInventory inv : invBySku.values()) {
            if (inv.getCapacity() <= 0) {
                continue;
            }
            int otherInTransit = otherInTransitBySku.getOrDefault(inv.getSkuId(), 0);
            int room = Math.max(0, inv.getCapacity() - inv.getQuantity() - otherInTransit);
            headroomBySku.put(inv.getSkuId(), new ReplenishmentHeadroomDto(
                    inv.getSkuId(), inv.getCapacity(), inv.getQuantity(), otherInTransit, room));
        }
        return headroomBySku;
    }

    /** R-04：该任务是否仍有未上架明细（有则完成前必须先确认清单）。 */
    @Transactional(readOnly = true)
    public boolean hasPendingUnappliedLines(Long taskId) {
        return taskId != null && !taskLineRepository.findByTaskIdAndAppliedFalse(taskId).isEmpty();
    }

    /**
     * R-02：自助发起补货前的容量闸（与服务端提交/台账校验同源）。
     * 开门柜按台账 capacity − 在架 − 他单已领未上柜；货道柜按该 SKU 货道可补量之和。
     * 未建台账行/未绑定货道的 SKU 维持 fail-open（不阻断旧流程），已建容量则不得越界。
     */
    @Transactional(readOnly = true)
    public void assertSelfReplenishCapacity(String deviceId, Map<String, Integer> qtyBySku) {
        if (deviceId == null || deviceId.isBlank() || qtyBySku == null || qtyBySku.isEmpty()) {
            return;
        }
        if (deviceSlotService.isDoorCabinet(deviceId)) {
            ReplenishmentTask probe = new ReplenishmentTask();
            probe.setDeviceId(deviceId);
            Map<String, ReplenishmentHeadroomDto> headroomBySku = doorCabinetHeadroomBySku(probe);
            for (Map.Entry<String, Integer> e : qtyBySku.entrySet()) {
                ReplenishmentHeadroomDto headroom = headroomBySku.get(e.getKey());
                int qty = e.getValue() == null ? 0 : e.getValue();
                if (headroom == null || qty <= 0) {
                    continue;
                }
                if (qty > headroom.room()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "商品 " + e.getKey() + " 超出台账可补容量：上限 " + headroom.capacity()
                                    + "，在架 " + headroom.onShelfQty()
                                    + "，他单已领未上柜 " + headroom.otherInTransitQty()
                                    + "，最多再补 " + headroom.room());
                }
            }
            return;
        }
        for (Map.Entry<String, Integer> e : qtyBySku.entrySet()) {
            String skuId = e.getKey();
            int qty = e.getValue() == null ? 0 : e.getValue();
            if (qty <= 0 || !deviceSlotService.hasSkuSlots(deviceId, skuId)) {
                continue;
            }
            int room = deviceSlotService.totalHeadroomForSku(deviceId, skuId);
            if (qty > room) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "商品 " + skuId + " 超出柜机货道可补容量：最多再补 " + room);
            }
        }
    }

    /**
     * D28-A5：只读下发给商户端的录入上限。非开门柜返回空列表——货道柜的上限来自货道
     * （{@code device_slot}），把台账水位当成另一套上限会让两页数字当面打架。
     * 🔴 判据与提交校验同一个（{@code deviceSlotService.isDoorCabinet}），别在这里改柜型判定。
     */
    @Transactional(readOnly = true)
    public List<ReplenishmentHeadroomDto> taskHeadroom(ReplenishmentTask task) {
        if (task == null || !deviceSlotService.isDoorCabinet(task.getDeviceId())) {
            return List.of();
        }
        return List.copyOf(doorCabinetHeadroomBySku(task).values());
    }

    /**
     * 开门柜提交数量台账封顶（2026-10-28）：口径见 {@link #doorCabinetHeadroomBySku}，
     * 同 SKU 多行（多批次）按合计校验。并发由 doSubmitTaskLines 的设备级容量锁串行化
     * （锁延后到事务完成释放）；完成链入库仍以实际清点为准。
     */
    private void assertDoorCabinetHeadroom(ReplenishmentTask task, SubmitReplenishmentLinesRequest request) {
        if (request.lines() == null || request.lines().isEmpty()) {
            return;
        }
        Map<String, Integer> sumBySku = new LinkedHashMap<>();
        for (ReplenishmentTaskLineDto dto : request.lines()) {
            if (dto == null || dto.skuId() == null || dto.skuId().isBlank()) {
                continue;
            }
            if (!RESTOCK.equals(normalizeTaskLineType(dto.lineType()))) {
                continue;
            }
            sumBySku.merge(dto.skuId().trim(), Math.max(0, dto.quantity()), Integer::sum);
        }
        if (sumBySku.isEmpty()) {
            return;
        }
        Map<String, ReplenishmentHeadroomDto> headroomBySku = doorCabinetHeadroomBySku(task);
        for (Map.Entry<String, Integer> e : sumBySku.entrySet()) {
            ReplenishmentHeadroomDto headroom = headroomBySku.get(e.getKey());
            if (headroom == null) {
                continue;
            }
            if (e.getValue() > headroom.room()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "商品 " + e.getKey() + " 超出台账可补容量：上限 " + headroom.capacity()
                                + "，在架 " + headroom.onShelfQty()
                                + "，他单已领未上柜 " + headroom.otherInTransitQty()
                                + "，最多再补 " + headroom.room());
            }
        }
    }

    private void persistSubmittedTaskLine(ReplenishmentTask task, Long taskId, ReplenishmentTaskLineDto dto) {
        // 小程序/联调常省略 lineType，默认按上架（RESTOCK）处理
        String lineType = normalizeTaskLineType(dto.lineType());
        // CB-042（2026-10-15）：①行类型白名单提前到提交时——此前未知类型会落库成功、
        // 到任务完成时才在 applyReplenishmentLine 炸 unknown lineType（提交了注定完不成的任务）；
        // ②0 件行不进任务清单（下架行与 RESTOCK 行同口径，见 persistRestockLines 的 P1-17 门禁）——
        // 行业拣货单按「补货标准-现库存」差值生成，0 差值不产生行；下架以实取数为准。
        if (!RESTOCK.equals(lineType) && !PULL_OFF.equals(lineType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "lineType 仅支持 RESTOCK 或 PULL_OFF（sku=" + dto.skuId() + "）");
        }
        if (RESTOCK.equals(lineType)) {
            persistRestockLines(task, taskId, dto);
            return;
        }
        if (dto.quantity() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "下架数量必须大于 0（sku=" + dto.skuId() + "）");
        }
        ReplenishmentTaskLine line = new ReplenishmentTaskLine();
        line.setTaskId(taskId);
        line.setLineType(lineType);
        line.setSkuId(dto.skuId());
        line.setBatchNo(dto.batchNo());
        line.setProductionDate(dto.productionDate());
        line.setExpiryDate(dto.expiryDate());
        line.setQuantity(dto.quantity());
        line.setSlotId(dto.slotId() != null && !dto.slotId().isBlank()
                ? dto.slotId().trim().toUpperCase() : null);
        line.setResponsibleParty(InventoryAdjustmentService.requireResponsibleParty(dto.responsibleParty()));
        line.setDisposition(normalizePullOffDisposition(dto.disposition()));
        line.setReturnWarehouseId("RETURN_WAREHOUSE".equals(line.getDisposition())
                ? dto.returnWarehouseId().trim() : null);
        line.setApplied(false);
        taskLineRepository.save(line);
    }

    private static String normalizePullOffDisposition(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase();
        if (!"RETURN_WAREHOUSE".equals(value) && !"WRITE_OFF".equals(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "下架库存去向必填：RETURN_WAREHOUSE（退仓）或 WRITE_OFF（报损）");
        }
        return value;
    }

    /**
     * 第10轮批次3 下架治理提交闸：责任方必填、去向二选一（退仓须填目标仓）、
     * 数量封顶不超柜内量（指定批次按该批次量，无批次按 SKU 可售总量；同键多行合计）。
     */
    private void assertPullOffGovernance(ReplenishmentTask task, SubmitReplenishmentLinesRequest request) {
        if (request == null || request.lines() == null) {
            return;
        }
        Map<String, Integer> sumByKey = new LinkedHashMap<>();
        Map<String, ReplenishmentTaskLineDto> sampleByKey = new LinkedHashMap<>();
        for (ReplenishmentTaskLineDto dto : request.lines()) {
            if (dto == null || !PULL_OFF.equals(normalizeTaskLineType(dto.lineType()))) {
                continue;
            }
            if (dto.skuId() == null || dto.skuId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "下架行 skuId 必填");
            }
            if (dto.quantity() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "下架数量必须大于 0（sku=" + dto.skuId() + "）");
            }
            InventoryAdjustmentService.requireResponsibleParty(dto.responsibleParty());
            String disposition = normalizePullOffDisposition(dto.disposition());
            if ("RETURN_WAREHOUSE".equals(disposition)
                    && (dto.returnWarehouseId() == null || dto.returnWarehouseId().isBlank())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "下架退仓须填写目标仓 returnWarehouseId（sku=" + dto.skuId() + "）");
            }
            String batch = dto.batchNo() == null ? "" : dto.batchNo().trim();
            String key = dto.skuId().trim() + "|" + batch;
            sumByKey.merge(key, dto.quantity(), Integer::sum);
            sampleByKey.putIfAbsent(key, dto);
        }
        for (Map.Entry<String, Integer> e : sumByKey.entrySet()) {
            ReplenishmentTaskLineDto dto = sampleByKey.get(e.getKey());
            int available = pullOffAvailableQty(task.getDeviceId(), dto.skuId().trim(), dto.batchNo());
            if (e.getValue() > available) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "下架数量超出柜内库存：sku=" + dto.skuId() + " batch=" + dto.batchNo()
                                + " 柜内=" + available + " 下架=" + e.getValue());
            }
        }
    }

    /** 柜内可下架量：指定批次按该批次行量合计，无批次按 SKU 可售总量（无批次账本回落汇总台账）。 */
    private int pullOffAvailableQty(String deviceId, String skuId, String batchNo) {
        if (batchNo != null && !batchNo.isBlank()) {
            List<DeviceSkuLot> lots = lotRepository.findByDeviceIdAndSkuIdOrderByExpiryDateAsc(deviceId, skuId);
            if (lots != null && !lots.isEmpty()) {
                return lots.stream()
                        .filter(l -> batchNo.trim().equals(l.getBatchNo()))
                        .mapToInt(DeviceSkuLot::getQuantity)
                        .sum();
            }
        }
        int sellable = inventoryLotService.sellableQuantity(deviceId, skuId);
        if (sellable > 0 || inventoryLotService.hasLotForSku(deviceId, skuId)) {
            return sellable;
        }
        return inventoryRepository.findById(new DeviceSkuInventoryId(deviceId, skuId))
                .map(DeviceSkuInventory::getQuantity)
                .orElse(0);
    }

    private static String normalizeTaskLineType(String rawLineType) {
        return (rawLineType == null || rawLineType.isBlank())
                ? RESTOCK
                : rawLineType.trim().toUpperCase();
    }



    @Transactional(readOnly = true)

    public List<ReplenishmentTaskLineDto> listTaskLines(Long taskId) {

        return taskLineRepository.findByTaskIdOrderByLineIdAsc(taskId).stream()

                .map(this::toLineDto)

                .toList();

    }



    @Transactional

    public ReplenishmentTaskDto completeTask(Long operatorId, Long taskId) {

        return runWithTaskLock(taskId, () -> doCompleteTask(operatorId, taskId));

    }

    /** P0-2（2026-10-15）：本次补货会话是否留下真实重力实测（真实测 ⇒ 完成时不覆盖实盘）。 */
    private boolean hasRealRestockGravitySnapshot(ReplenishmentTask task) {
        return gravityEvidenceService != null
                && gravityEvidenceService.hasRealGravitySnapshot(task.getTaskId());
    }

    private ReplenishmentTaskDto doCompleteTask(Long operatorId, Long taskId) {
        // CONCURRENCY: 任务行 FOR UPDATE 后判终态，完成与作废/签收不能交错推进库存。
        ReplenishmentTask task = requireTaskForUpdate(taskId);
        if (STATUS_CANCELLED.equals(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_TASK_FINISHED);
        }
        // 未完成任务必须先签到，避免远程误点完成导致库存虚增
        if (!STATUS_COMPLETED.equals(task.getStatus()) && task.getCheckInAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.REPLENISHMENT_COMPLETE_CHECK_IN_REQUIRED);
        }
        if (STATUS_COMPLETED.equals(task.getStatus())) {
            return finalizeAlreadyCompletedTask(task, operatorId, taskId);
        }
        List<ReplenishmentTaskLine> pending = taskLineRepository.findByTaskIdAndAppliedFalse(taskId);
        boolean expectReceive = validateOutboundBeforeComplete(operatorId, task, pending);
        // P0-2（2026-10-15）：有真实重力实测 ⇒ 保留关门快照实盘，不用回写后账面覆盖
        boolean preservePhysical = hasRealRestockGravitySnapshot(task);
        int appliedRestockQty = applyPendingReplenishmentLines(task, pending, operatorId,
                String.valueOf(taskId), preservePhysical);
        // CB-051 收尾：RESTOCK 行应用后按柜×商品写「上次配送后库存」快照
        snapshotLastRestockQty(task.getDeviceId(), pending);
        task.setStatus(STATUS_COMPLETED);
        task.setCompletedAt(Instant.now());
        if (expectReceive) {
            receiveOutboundHandover(task, operatorId, appliedRestockQty, preservePhysical);
        }
        task = taskRepository.save(task);
        return finishCompletedTaskSideEffects(task, taskId, operatorId);
    }

    /**
     * CB-104 收口（V568）：把「锁定后建的补货任务」完成状态回写到备货单。
     *
     * <p>只从 LOCKED 出发、只按 task_id 命中当前这张单（CAS），重复完成/并发完成都是幂等的。
     * 任务没有关联备货单（旧链路 selfInitiateTask 直接建的）时 0 行，属正常。
     */
    private void markPrepOrderCompleted(Long taskId, Long operatorId) {
        if (prepOrderMapper == null || taskId == null) {
            return;
        }
        try {
            int rows = prepOrderMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<com.aicabinet.trade.domain.PrepOrder>()
                    .eq("task_id", taskId)
                    .eq("status", com.aicabinet.trade.domain.PrepOrder.STATUS_LOCKED)
                    .set("status", com.aicabinet.trade.domain.PrepOrder.STATUS_COMPLETED)
                    .set("completed_by", operatorId)
                    .set("completed_at", Instant.now()));
            if (rows > 0) {
                log.info("prep order completed by task taskId={} operatorId={} rows={}", taskId, operatorId, rows);
            }
        } catch (Exception e) {
            log.warn("prep order complete write-back failed taskId={}: {}", taskId, e.getMessage());
        }
    }

    /** 幂等重入：已完成后补签收在途并关闭会话。 */
    private ReplenishmentTaskDto finalizeAlreadyCompletedTask(
            ReplenishmentTask task, Long operatorId, Long taskId) {
        // 任务已完成但出库仍在途（先完成任务、后发运的联调顺序）时，补签收
        if (task.getOutboundId() != null
                && inTransitService.hasOpenForDevice(task.getOutboundId(), task.getDeviceId())) {
            receiveCatchUpHandover(task, operatorId, taskId, hasRealRestockGravitySnapshot(task));
        }
        return finishCompletedTaskSideEffects(task, taskId, operatorId);
    }

    /**
     * 幂等重入的成对签收。🔴 只有任务**完全没有明细**时才按出库行回写柜机（整单签收）；
     * 有明细就只认已应用的实收，差额记 {@code remainder_qty}——否则会与已上架的任务行重复加库存。
     */
    private void receiveCatchUpHandover(
            ReplenishmentTask task, Long operatorId, Long taskId, boolean preservePhysical) {
        List<ReplenishmentTaskLine> existingLines = taskLineRepository.findByTaskIdOrderByLineIdAsc(taskId);
        // 同 receiveOutboundHandover：已确认过清单（即使 0 行）不得再按出库行整单入柜
        if (existingLines.isEmpty() && task.getLinesConfirmedAt() == null) {
            restockFromOutboundLines(task, operatorId, "OB-" + task.getOutboundId(), preservePhysical);
            receiveHandoverPairFull(task.getOutboundId(), task.getDeviceId());
            return;
        }
        receiveHandoverPair(task.getOutboundId(), task.getDeviceId(), receivedQtyBySkuOf(existingLines));
    }

    /**
     * CB-051：补货完成后写「上次配送后库存」快照（device_sku_inventory.last_restock_qty）。
     * 只覆盖本次 RESTOCK 行涉及的柜×商品；快照值=应用后现行 quantity（与批次账本口径一致）。
     */
    private void snapshotLastRestockQty(String deviceId, List<ReplenishmentTaskLine> appliedLines) {
        List<String> skuIds = appliedLines.stream()
                .filter(l -> RESTOCK.equalsIgnoreCase(l.getLineType()))
                .map(ReplenishmentTaskLine::getSkuId)
                .filter(skuId -> skuId != null && !skuId.isBlank())
                .distinct()
                .toList();
        if (skuIds.isEmpty()) {
            return;
        }
        for (DeviceSkuInventory inv : inventoryRepository.findByIdDeviceId(deviceId)) {
            if (skuIds.contains(inv.getSkuId())) {
                // 中危：只 set 快照列——整实体 update 会把读时旧 quantity/capacity
                // 覆盖并发写入。复合主键实体禁 updateById，wrapper 定向更新。
                inventoryRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers
                        .<DeviceSkuInventory>lambdaUpdate()
                        .set(DeviceSkuInventory::getLastRestockQty, inv.getQuantity())
                        .eq(DeviceSkuInventory::getDeviceId, deviceId)
                        .eq(DeviceSkuInventory::getSkuId, inv.getSkuId()));
            }
        }
    }

    /**
     * 校验仓配发运状态；返回是否需要在途签收。
     * 无在途但出库单有明细且仍有待上架行时，按自提自送口径补一次发运（见 {@link #shipForSelfPickup}）。
     */
    private boolean validateOutboundBeforeComplete(
            Long operatorId, ReplenishmentTask task, List<ReplenishmentTaskLine> pending) {
        boolean hasPendingRestock = hasPendingRestock(pending);
        if (task.getOutboundId() == null) {
            if (hasPendingRestock) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "补货任务缺少出库单，无法确认上架；请先完成采购入库并重新发起补货");
            }
            return false;
        }
        // 2026-12-23 P0：完成链路复核待上架 RESTOCK 行，防止历史/并发脏行绕过提交闸。
        assertRestockQuantitiesWithinOutbound(task, restockQtyBySkuFromLines(pending), HttpStatus.CONFLICT);
        // 第10轮批次1：待上架行批次/效期按出库单归一并限额，未填的从出库行真值补，
        // 自带不一致的整笔 409；归一后 applyReplenishmentLine 不再伪造效期。
        normalizePendingRestockLots(task, pending);
        if (inTransitService.hasOpenForDevice(task.getOutboundId(), task.getDeviceId())) {
            return true;
        }
        boolean hasOutboundLines = warehouseService.hasOutboundLinesForDevice(
                task.getOutboundId(), task.getDeviceId());
        if (!hasOutboundLines || pending.isEmpty()) {
            if (hasPendingRestock) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "出库单缺少本柜商品明细，无法确认上架");
            }
            return false;
        }
        return shipForSelfPickup(operatorId, task);
    }

    private static boolean hasPendingRestock(List<ReplenishmentTaskLine> pending) {
        return pending != null && pending.stream()
                .anyMatch(l -> l != null && RESTOCK.equalsIgnoreCase(l.getLineType()) && l.getQuantity() > 0);
    }

    private static Map<String, Integer> restockQtyBySkuFromRequest(SubmitReplenishmentLinesRequest request) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (request == null || request.lines() == null) {
            return map;
        }
        for (ReplenishmentTaskLineDto dto : request.lines()) {
            if (dto == null || dto.skuId() == null || dto.skuId().isBlank()
                    || !RESTOCK.equals(normalizeTaskLineType(dto.lineType())) || dto.quantity() <= 0) {
                continue;
            }
            map.merge(dto.skuId().trim(), dto.quantity(), Integer::sum);
        }
        return map;
    }

    private static Map<String, Integer> restockQtyBySkuFromLines(List<ReplenishmentTaskLine> lines) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (lines == null) {
            return map;
        }
        for (ReplenishmentTaskLine line : lines) {
            if (line == null || line.getSkuId() == null || line.getSkuId().isBlank()
                    || !RESTOCK.equalsIgnoreCase(line.getLineType()) || line.getQuantity() <= 0) {
                continue;
            }
            map.merge(line.getSkuId().trim(), line.getQuantity(), Integer::sum);
        }
        return map;
    }

    private Map<String, Integer> outboundQtyBySku(Long outboundId, String deviceId) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (outboundId == null) {
            return map;
        }
        List<com.aicabinet.trade.domain.WarehouseOutboundLine> lines =
                warehouseService.outboundLinesForDevice(outboundId, deviceId);
        if (lines != null) {
            for (com.aicabinet.trade.domain.WarehouseOutboundLine ol : lines) {
                if (ol == null || ol.getSkuId() == null || ol.getSkuId().isBlank() || ol.getQuantity() <= 0) {
                    continue;
                }
                map.merge(ol.getSkuId().trim(), ol.getQuantity(), Integer::sum);
            }
        }
        return map;
    }

    /**
     * 2026-12-23 P0：补货 RESTOCK 行必须来自本任务出库单，且按 SKU 合计不得超过出库数量。
     * 旧实现只校验容量，不校验出库 SKU/数量——仓库出 1 件也能手工改清单上架 20 件任意 SKU。
     */
    private void assertRestockQuantitiesWithinOutbound(ReplenishmentTask task,
                                                       Map<String, Integer> restockBySku,
                                                       HttpStatus status) {
        if (restockBySku == null || restockBySku.isEmpty()) {
            return;
        }
        if (task.getOutboundId() == null) {
            throw new ResponseStatusException(status,
                    "补货任务缺少出库单，无法提交补货商品；请先完成采购入库并重新生成补货任务");
        }
        Map<String, Integer> outboundBySku = outboundQtyBySku(task.getOutboundId(), task.getDeviceId());
        Map<String, Integer> appliedBySku = appliedRestockQtyBySku(task);
        for (Map.Entry<String, Integer> entry : restockBySku.entrySet()) {
            int qty = entry.getValue() == null ? 0 : entry.getValue();
            if (qty <= 0) {
                continue;
            }
            String sku = entry.getKey();
            int available = outboundBySku.getOrDefault(sku, 0);
            int applied = appliedBySku.getOrDefault(sku, 0);
            if (available <= 0) {
                throw new ResponseStatusException(status,
                        "补货清单商品未在本任务出库单中分配：sku=" + sku);
            }
            // 2026-12-23 审查 M-3：按单据累计守恒——已上架行 + 本次行 不得超过本任务出库数量
            if (qty + applied > available) {
                throw new ResponseStatusException(status,
                        "补货清单数量超出本任务出库单：sku=" + sku + " 出库=" + available
                                + " 已上架=" + applied + " 本次=" + qty);
            }
        }
    }

    /** 出库批次键：sku|batch|expiry（效期为批次真值的一部分）。 */
    private static String outboundLotKey(String skuId, String batchNo, LocalDate expiryDate) {
        return skuId.trim() + "|" + (batchNo == null ? "" : batchNo.trim()) + "|" + expiryDate;
    }

    private Map<String, Integer> outboundQtyByLot(ReplenishmentTask task) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (task.getOutboundId() == null) {
            return map;
        }
        List<WarehouseOutboundLine> lines =
                warehouseService.outboundLinesForDevice(task.getOutboundId(), task.getDeviceId());
        if (lines != null) {
            for (WarehouseOutboundLine ol : lines) {
                if (ol == null || ol.getSkuId() == null || ol.getSkuId().isBlank()
                        || ol.getQuantity() <= 0) {
                    continue;
                }
                map.merge(outboundLotKey(ol.getSkuId(), ol.getBatchNo(), ol.getExpiryDate()),
                        ol.getQuantity(), Integer::sum);
            }
        }
        return map;
    }

    private Map<String, Integer> appliedRestockQtyByLot(ReplenishmentTask task) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (task.getTaskId() == null) {
            return map;
        }
        List<ReplenishmentTaskLine> lines = taskLineRepository.findByTaskIdOrderByLineIdAsc(task.getTaskId());
        if (lines != null) {
            for (ReplenishmentTaskLine line : lines) {
                if (line == null || !line.isApplied() || line.getSkuId() == null
                        || line.getSkuId().isBlank() || !RESTOCK.equalsIgnoreCase(line.getLineType())
                        || line.getQuantity() <= 0) {
                    continue;
                }
                map.merge(outboundLotKey(line.getSkuId(), line.getBatchNo(), line.getExpiryDate()),
                        line.getQuantity(), Integer::sum);
            }
        }
        return map;
    }

    /** 提交行自带批次/效期校验：与出库单不一致即 400；未填的留待完成前归一。 */
    private void assertSubmittedRestockLotsWithinOutbound(ReplenishmentTask task,
                                                          SubmitReplenishmentLinesRequest request) {
        if (request == null || request.lines() == null || task.getOutboundId() == null) {
            return;
        }
        Map<String, Integer> outboundByLot = outboundQtyByLot(task);
        Map<String, Integer> appliedByLot = appliedRestockQtyByLot(task);
        Map<String, Integer> submittedByLot = new LinkedHashMap<>();
        for (ReplenishmentTaskLineDto dto : request.lines()) {
            if (dto == null || dto.skuId() == null || dto.skuId().isBlank()
                    || !RESTOCK.equals(normalizeTaskLineType(dto.lineType())) || dto.quantity() <= 0) {
                continue;
            }
            boolean hasBatch = dto.batchNo() != null && !dto.batchNo().isBlank();
            if (!hasBatch && dto.expiryDate() == null) {
                continue;
            }
            String matchedKey = null;
            for (String key : outboundByLot.keySet()) {
                String[] parts = key.split("\\|", -1);
                if (!parts[0].equals(dto.skuId().trim())) {
                    continue;
                }
                if (hasBatch && !parts[1].equals(dto.batchNo().trim())) {
                    continue;
                }
                if (dto.expiryDate() != null && !parts[2].equals(String.valueOf(dto.expiryDate()))) {
                    continue;
                }
                matchedKey = key;
                break;
            }
            if (matchedKey == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "补货批次/效期与本任务出库单不一致：sku=" + dto.skuId().trim()
                                + " batch=" + dto.batchNo() + " expiry=" + dto.expiryDate());
            }
            submittedByLot.merge(matchedKey, dto.quantity(), Integer::sum);
        }
        for (Map.Entry<String, Integer> entry : submittedByLot.entrySet()) {
            int available = outboundByLot.getOrDefault(entry.getKey(), 0)
                    - appliedByLot.getOrDefault(entry.getKey(), 0);
            if (entry.getValue() > available) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "补货批次数量超出本任务出库单：lot=" + entry.getKey()
                                + " 可上架=" + available + " 本次=" + entry.getValue());
            }
        }
    }

    /** 完成前把待上架行批次/效期归一到出库单真值并按批次限额（累计含已应用行）。 */
    private void normalizePendingRestockLots(ReplenishmentTask task,
                                             List<ReplenishmentTaskLine> pending) {
        if (pending == null || pending.isEmpty() || task.getOutboundId() == null) {
            return;
        }
        // 纯下架行 / 全 0 上架行无需归一批次，避免无谓查询出库行（调用方对本场景钉了 never 查出库明细）
        boolean hasPositiveRestock = pending.stream().anyMatch(l -> l != null
                && RESTOCK.equalsIgnoreCase(l.getLineType()) && l.getQuantity() > 0
                && l.getSkuId() != null);
        if (!hasPositiveRestock) {
            return;
        }
        Map<String, Integer> remainingByLot = new LinkedHashMap<>(outboundQtyByLot(task));
        appliedRestockQtyByLot(task).forEach((key, qty) ->
                remainingByLot.merge(key, -qty, Integer::sum));
        for (ReplenishmentTaskLine line : pending) {
            if (line == null || !RESTOCK.equalsIgnoreCase(line.getLineType())
                    || line.getQuantity() <= 0 || line.getSkuId() == null) {
                continue;
            }
            String matchedKey = null;
            for (Map.Entry<String, Integer> entry : remainingByLot.entrySet()) {
                if (entry.getValue() < line.getQuantity()) {
                    continue;
                }
                String[] parts = entry.getKey().split("\\|", -1);
                if (!parts[0].equals(line.getSkuId().trim())) {
                    continue;
                }
                if (line.getBatchNo() != null && !line.getBatchNo().isBlank()
                        && !parts[1].equals(line.getBatchNo().trim())) {
                    continue;
                }
                if (line.getExpiryDate() != null
                        && !parts[2].equals(String.valueOf(line.getExpiryDate()))) {
                    continue;
                }
                matchedKey = entry.getKey();
                break;
            }
            if (matchedKey == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "补货批次/效期与本任务出库单不一致或超额：sku=" + line.getSkuId()
                                + " batch=" + line.getBatchNo() + " expiry=" + line.getExpiryDate()
                                + " quantity=" + line.getQuantity());
            }
            String[] parts = matchedKey.split("\\|", -1);
            line.setBatchNo(parts[1].isEmpty() ? null : parts[1]);
            line.setExpiryDate("null".equals(parts[2]) ? null : LocalDate.parse(parts[2]));
            if (line.getExpiryDate() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "出库单批次缺少实际到期日期，禁止伪造效期上架：sku=" + line.getSkuId()
                                + " batch=" + line.getBatchNo());
            }
            taskLineRepository.save(line);
            remainingByLot.merge(matchedKey, -line.getQuantity(), Integer::sum);
        }
    }

    /** 同任务已应用的 RESTOCK 行按 SKU 汇总，用于累计守恒校验（防止重复上架超额）。 */
    private Map<String, Integer> appliedRestockQtyBySku(ReplenishmentTask task) {
        Map<String, Integer> map = new LinkedHashMap<>();
        if (task.getTaskId() == null) {
            return map;
        }
        List<ReplenishmentTaskLine> lines = taskLineRepository.findByTaskIdOrderByLineIdAsc(task.getTaskId());
        if (lines == null) {
            return map;
        }
        for (ReplenishmentTaskLine line : lines) {
            if (line == null || !line.isApplied() || line.getSkuId() == null || line.getSkuId().isBlank()
                    || !RESTOCK.equalsIgnoreCase(line.getLineType()) || line.getQuantity() <= 0) {
                continue;
            }
            map.merge(line.getSkuId().trim(), line.getQuantity(), Integer::sum);
        }
        return map;
    }

    /**
     * 自提自送口径（2026-10-28 用户拍板）下的发运补齐。
     *
     * <p>口径：补货员从自己分仓领货、自己拉去上柜，没有采购/物流那套「拣货→发运→在途→签收」
     * 的两段等待。但「领货出门」必须扣一次仓库存，而该扣减只存在于
     * {@link WarehouseService#shipOutbound}。2026-10-28 把建单链路改成「建出库单后立即种现场
     * 明细」时没补这一步，后果有两条，且都只在真机上才暴露：
     * ① 出库单永远停在 DRAFT ⇒ {@link #validateOutboundBeforeComplete} 判为「未发运」⇒ 商户端
     * 「确认全部上架」被 409 拦住，补货任务根本无法完成；
     * ② 仓库存永不扣减 ⇒ 账实不符，出库单最终悬挂成孤儿单。
     *
     * <p>修法：把这一步挪到「确认上架」这一刻——仓扣减对齐真实上柜时点，任务中途取消也不会
     * 提前扣库。发运产生的在途行由随后的 {@link #receiveOutboundHandover} 成对签收，不残留。
     */
    private boolean shipForSelfPickup(Long operatorId, ReplenishmentTask task) {
        Long outboundId = task.getOutboundId();
        String status = warehouseService.getOutbound(outboundId).status();
        if (STATUS_CANCELLED.equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "出库单已作废，补货任务不可继续完成，请重新创建补货任务");
        }
        if (OUTBOUND_RECEIVED.equals(status)) {
            return false;
        }
        if (OUTBOUND_DRAFT.equals(status)) {
            warehouseService.markPicked(outboundId);
        }
        warehouseService.shipOutbound(operatorId, outboundId);
        if (!inTransitService.hasOpenForDevice(outboundId, task.getDeviceId())) {
            // 发运后仍无在途 ⇒ 出库单状态异常，宁可拦住也不能让仓库存白扣
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    ApiMessages.REPLENISHMENT_OUTBOUND_NOT_IN_TRANSIT);
        }
        return true;
    }

    private int applyPendingReplenishmentLines(
            ReplenishmentTask task, List<ReplenishmentTaskLine> pending, Long operatorId, String refId,
            boolean preservePhysical) {
        int appliedRestockQty = 0;
        // 开门柜历史行归一：旧任务行可能带着已删/残留货道号，上架时一并清掉
        boolean doorCabinet = deviceSlotService.isDoorCabinet(task.getDeviceId());
        for (ReplenishmentTaskLine line : pending) {
            if (doorCabinet && line.getSlotId() != null) {
                line.setSlotId(null);
                // 随后的 save 走 updateById，默认跳过 null ⇒ 残留货道号清不掉，须显式 SQL
                taskLineRepository.clearSlotId(line.getLineId());
            }
            if (PULL_OFF.equalsIgnoreCase(line.getLineType())) {
                applyGovernedPullOffLine(task, line, operatorId, refId);
            } else {
                inventoryLotService.applyReplenishmentLine(task.getDeviceId(), line, operatorId, refId);
            }
            if (RESTOCK.equalsIgnoreCase(line.getLineType())) {
                deviceSlotService.recordRestock(task.getDeviceId(), line.getSlotId(), preservePhysical);
                appliedRestockQty += line.getQuantity();
            }
            line.setApplied(true);
            taskLineRepository.save(line);
        }
        return appliedRestockQty;
    }

    /**
     * 第10轮批次3 下架治理落账：完成时复核封顶/责任方/去向，成本按批次实际成本
     * （未知=null），超严档单笔阈值 ¥200 或成本未知须经理审批（PULL_OFF 定义，
     * ≤¥200 带金额小额自过）；日累计防拆行：同操作人上海业务日当日已提交下架
     * （待批+已批/自过，驳回/作废不计）累计+本行 >¥200 同样走经理审批，判定在
     * ApprovalWorkflowService 按 effectiveAmountCents 落（同任务多行逐行独立事务
     * 发起，前行实例先提交、后行累计含前行）；扣柜后按去向退仓入账（携带成本）或写报损台账，
     * 库存不再无声消失。审批未过抛 409 整笔回滚、审批实例独立事务保留待批，
     * 批准后重新完成任务即可（行未 applied，不重复扣库存）。
     */
    private void applyGovernedPullOffLine(ReplenishmentTask task, ReplenishmentTaskLine line,
                                          Long operatorId, String refId) {
        String party = line.getResponsibleParty() == null ? null
                : InventoryAdjustmentService.requireResponsibleParty(line.getResponsibleParty());
        String disposition = line.getDisposition() == null ? null
                : normalizePullOffDisposition(line.getDisposition());
        if (party == null || disposition == null
                || ("RETURN_WAREHOUSE".equals(disposition)
                && (line.getReturnWarehouseId() == null || line.getReturnWarehouseId().isBlank()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "下架行缺少责任方/库存去向（退仓须填目标仓），请重新提交清单补齐治理信息：sku="
                            + line.getSkuId());
        }
        int available = pullOffAvailableQty(task.getDeviceId(), line.getSkuId(), line.getBatchNo());
        if (line.getQuantity() > available) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "下架数量超出柜内库存：sku=" + line.getSkuId() + " batch=" + line.getBatchNo()
                            + " 柜内=" + available + " 下架=" + line.getQuantity());
        }
        Long costCents = inventoryLotService.resolveDeviceBatchCostCents(
                task.getDeviceId(), line.getSkuId(), line.getBatchNo(), line.getQuantity());
        boolean needsApproval = costCents == null || costCents > 20_000L;
        if (approvalWorkflowService != null) {
            boolean approved = approvalWorkflowService.startRequiredNewTx(
                    PULL_OFF, task.getTaskId() + ":" + line.getLineId(), operatorId,
                    "柜机下架审批 任务" + task.getTaskId() + "（柜 " + task.getDeviceId()
                            + "，SKU " + line.getSkuId() + " ×" + line.getQuantity()
                            + "，成本 " + (costCents == null ? "未知（严档审批）" : costCents + " 分")
                            + "，责任方 " + party + "，去向 " + disposition + "）",
                    costCents);
            if (!approved) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "下架成本超阈值、成本未知或当日累计超¥200，已发起经理审批，批准后重新完成任务：sku=" + line.getSkuId());
            }
        } else if (needsApproval) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "下架成本超阈值或未知，须审批后落账（审批通道未接线）：sku=" + line.getSkuId());
        }
        inventoryLotService.applyReplenishmentLine(task.getDeviceId(), line, operatorId, refId);
        if ("RETURN_WAREHOUSE".equals(disposition)) {
            warehouseService.returnPullOffStock(line.getReturnWarehouseId().trim(), line.getSkuId(),
                    line.getBatchNo(), line.getProductionDate(), line.getExpiryDate(),
                    line.getQuantity(), costCents, operatorId, refId);
        } else {
            if (writeOffRepository == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "下架报损台账通道未接线，拒绝无声核销：sku=" + line.getSkuId());
            }
            com.aicabinet.trade.domain.InventoryWriteOff entry =
                    new com.aicabinet.trade.domain.InventoryWriteOff();
            entry.setDeviceId(task.getDeviceId());
            entry.setSkuId(line.getSkuId());
            entry.setBatchNo(line.getBatchNo());
            entry.setQuantity(line.getQuantity());
            entry.setReason("OTHER");
            entry.setResponsibleParty(party);
            entry.setCostCents(costCents == null ? null
                    : (int) Math.min(costCents, Integer.MAX_VALUE));
            if (costCents != null && !InventoryAdjustmentService.PARTY_NONE.equals(party)
                    && !InventoryAdjustmentService.PARTY_UNDETERMINED.equals(party)) {
                entry.setClaimAmountCents(costCents);
            }
            entry.setOperatorId(operatorId);
            entry.setCreatedAt(Instant.now());
            writeOffRepository.save(entry);
        }
        if (auditService != null) {
            auditService.appendLog(operatorId, "PULL_OFF_GOVERNANCE", PULL_OFF,
                    task.getTaskId() + ":" + line.getLineId(),
                    "device=" + task.getDeviceId() + "；sku=" + line.getSkuId()
                            + "；batch=" + line.getBatchNo() + "；数量=" + line.getQuantity()
                            + "；成本分=" + costCents + "；责任方=" + party
                            + "；去向=" + disposition
                            + ("RETURN_WAREHOUSE".equals(disposition)
                            ? "；退仓=" + line.getReturnWarehouseId() : ""));
        }
    }

    /**
     * P1-3：在途签收 + 交接收口的**唯一成对入口**——warehouse_in_transit 与
     * outbound handover 两账必须成对收口（漏一半即脏账，一致性巡检 OUTBOUND_HANDOVER 兜底）。
     * 新增签收场景一律调用本方法（或 {@link #receiveHandoverPairFull}），禁止散写两个服务方法。
     *
     * <p>CB-074：实收按 SKU 传入，未上满的差额写 {@code warehouse_outbound_line.remainder_qty}；
     * 在途照样结掉——货确实出了仓，差额是「领而未上」，不是「仍在途」。
     */
    private void receiveHandoverPair(Long outboundId, String deviceId, Map<String, Integer> receivedQtyBySku) {
        inTransitService.receiveForDevice(outboundId, deviceId);
        warehouseService.markDeviceHandoverReceived(outboundId, deviceId, receivedQtyBySku);
    }

    /** 整单全量签收：仅在「无现场明细、按出库行入柜」时使用（差额=0）。 */
    private void receiveHandoverPairFull(Long outboundId, String deviceId) {
        inTransitService.receiveForDevice(outboundId, deviceId);
        warehouseService.markDeviceHandoverReceivedFull(outboundId, deviceId);
    }

    /**
     * 出库结案：**柜机只按商户实收数量入账**，差额记在出库行 {@code remainder_qty}（领而未上）。
     *
     * <p>2026-10-28 真机事故：任务行只有「雪碧 ×2」（商户实际只上架 2 个雪碧），
     * 旧实现却把出库单上冰红茶 3、加多宝 3 的差额一并写进柜机台账，凭空多出 6 件，
     * 首页「库存偏低」从 2 变 0。根因是把「出库单上的领货量」当成了「现场实收量」。
     *
     * <p>2026-10-29 同族的另一半：旧实现此时又给整单打上「全量签收」，「领了没上」在三端查不出来，
     * 月结「上柜」列其实是领货量。现在差额落成行上的未结数量（CB-074：留在原单据行，
     * 既不自动退回分仓——退回是第二张单据；也不补记进柜机——铁律 78）。
     *
     * <p>🔴 分支判据是「任务有没有 RESTOCK 行」，不是「实收合计是否大于 0」：
     * 铁律 80 要求现场没上的货把行数量减到 0，若按合计判空就会掉进整单入柜分支，
     * 把商户如实登记的 0 反转成柜机虚增（如实记数反被罚，必然逼着现场乱填）。
     *
     * <p>仅在任务**一条 RESTOCK 行都没有**时（建单即完成等无现场明细的场景）才按出库行整单入柜。
     */
    private int receiveOutboundHandover(
            ReplenishmentTask task, Long operatorId, int appliedRestockQty, boolean preservePhysical) {
        List<ReplenishmentTaskLine> taskLines =
                taskLineRepository.findByTaskIdOrderByLineIdAsc(task.getTaskId());
        boolean hasRestockLines = taskLines.stream()
                .anyMatch(line -> RESTOCK.equalsIgnoreCase(line.getLineType()));
        // 2026-12-23 审查 M-2：整单入柜只在「一条 RESTOCK 行都没有，且任务完全没有明细、从未确认清单」
        // 时发生；只提交下架行 / 确认了空清单都属于「已核对且本次无上架」，不得回退整单入柜绕过现场实收。
        if (!hasRestockLines && taskLines.isEmpty() && task.getLinesConfirmedAt() == null) {
            int fromOutbound = restockFromOutboundLines(
                    task, operatorId, "OB-" + task.getOutboundId(), preservePhysical);
            receiveHandoverPairFull(task.getOutboundId(), task.getDeviceId());
            return fromOutbound;
        }
        receiveHandoverPair(task.getOutboundId(), task.getDeviceId(), receivedQtyBySkuOf(taskLines));
        return appliedRestockQty;
    }

    /** 已应用的 RESTOCK 行按 SKU 汇总——即商户逐项确认的实收数量（数量为 0 的行不产出实收）。 */
    private static Map<String, Integer> receivedQtyBySkuOf(List<ReplenishmentTaskLine> lines) {
        Map<String, Integer> bySku = new LinkedHashMap<>();
        for (ReplenishmentTaskLine line : lines) {
            if (!RESTOCK.equalsIgnoreCase(line.getLineType()) || !line.isApplied()) {
                continue;
            }
            if (line.getQuantity() <= 0) {
                continue;
            }
            bySku.merge(line.getSkuId(), line.getQuantity(), Integer::sum);
        }
        return bySku;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private JiangyiRestockService jiangyiRestockService;

    private ReplenishmentTaskDto finishCompletedTaskSideEffects(ReplenishmentTask task, Long taskId,
                                                               Long operatorId) {
        // CB-104 收口（V568）：任务完成 ⇒ 关联备货单 COMPLETED，不再进汇总/拣货清单。
        // 放在任务落定之后、其它副作用之前：失败只 WARN，不能让「任务已完成」被误判成失败。
        markPrepOrderCompleted(taskId, operatorId);
        completeRouteIfReady(task.getRouteId());
        // 完成补货后关闭仍占用柜机的补货开门会话，避免挡消费者
        if (sessionService != null) {
            sessionService.closeRestockSessionsForTask(taskId, "补货任务已完成，自动关闭开门会话");
        }
        // 将邑开门柜：补货完成后把现行库存同步为该层最终库存（§7.11），失败不阻断完成。
        // 🔴 R2-B7：这是厂商 HTTP，不能跑在完成事务（+任务行锁）内 —— 原先同步执行，
        // 厂商慢 ⇒ 小程序 20s 超时（任务实际已完成），重试 finalizeAlreadyCompletedTask
        // 又同步一次、再超时。改为事务提交后再投递到专用线程，返回值不再被厂商时延绑架。
        scheduleJiangyiRestockSync(task.getDeviceId());
        return toTaskDto(task);
    }

    /** 事务提交后异步执行将邑库存同步；无事务上下文时直接投递（同步在独立线程，行为一致）。 */
    private void scheduleJiangyiRestockSync(String deviceId) {
        if (jiangyiRestockService == null || deviceId == null || deviceId.isBlank()) {
            return;
        }
        Runnable push = () -> {
            try {
                jiangyiRestockService.syncAfterRestock(deviceId);
            } catch (Exception e) {
                // syncAfterRestock 自身已 catch；这里再兜一层，避免异步线程抛出后静默丢失
                log.warn("jiangyi restock sync after commit failed deviceId={}: {}", deviceId, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        jiangyiRestockSyncExecutor.submit(push);
                    } catch (RuntimeException e) {
                        log.error("jiangyi restock sync submit after commit failed deviceId={}", deviceId, e);
                    }
                }
            });
        } else {
            jiangyiRestockSyncExecutor.submit(push);
        }
    }

    /** 出库行 → 货道分配：优先沿用出库明细货道，并按当前余量截断。 */
    private List<DeviceSlotService.SlotRestockAllocation> resolveOutboundSlotAllocations(
            String deviceId, WarehouseOutboundLine ol) {
        return resolveOutboundSlotAllocations(deviceId, ol, ol.getQuantity());
    }

    private List<DeviceSlotService.SlotRestockAllocation> resolveOutboundSlotAllocations(
            String deviceId, WarehouseOutboundLine ol, int quantity) {
        if (quantity <= 0) {
            return List.of();
        }
        // 开门柜按商品备货（判据=将邑绑定）：出库行携带的旧货道号一律忽略
        if (deviceSlotService.isDoorCabinet(deviceId)) {
            return List.of();
        }
        if (ol.getSlotId() != null && !ol.getSlotId().isBlank()) {
            String slot = ol.getSlotId().trim().toUpperCase();
            int room = deviceSlotService.headroomForSlot(deviceId, slot);
            int take = Math.min(quantity, room);
            if (take <= 0) {
                return List.of();
            }
            return List.of(new DeviceSlotService.SlotRestockAllocation(slot, take));
        }
        return deviceSlotService.allocateRestockQuantity(deviceId, ol.getSkuId(), quantity);
    }

    /** 无任务明细时按出库行（含货道/容量）回写柜机，返回实际上架件数。 */
    private int restockFromOutboundLines(ReplenishmentTask task, Long operatorId, String refId,
                                         boolean preservePhysical) {
        return restockFromOutboundLines(task, operatorId, refId, Map.of(), preservePhysical);
    }

    /**
     * 按出库行上架；{@code alreadyAppliedBySku} 表示同任务已通过现场行上架的数量，按 SKU 扣减后只补差额。
     */
    private int restockFromOutboundLines(ReplenishmentTask task, Long operatorId, String refId,
                                         Map<String, Integer> alreadyAppliedBySku, boolean preservePhysical) {
        Map<String, Integer> remainingCredit = new HashMap<>();
        if (alreadyAppliedBySku != null) {
            remainingCredit.putAll(alreadyAppliedBySku);
        }
        int received = 0;
        for (var ol : warehouseService.outboundLinesForDevice(task.getOutboundId(), task.getDeviceId())) {
            if (ol.getQuantity() <= 0) {
                continue;
            }
            int need = computeOutboundRestockNeed(ol, remainingCredit);
            if (need > 0) {
                received += applyOutboundLineRestock(task, ol, need, operatorId, refId, preservePhysical);
            }
        }
        return received;
    }

    private static int computeOutboundRestockNeed(WarehouseOutboundLine ol, Map<String, Integer> remainingCredit) {
        int credit = remainingCredit.getOrDefault(ol.getSkuId(), 0);
        int need = ol.getQuantity() - credit;
        if (credit > 0) {
            remainingCredit.put(ol.getSkuId(), Math.max(0, credit - ol.getQuantity()));
        }
        return need;
    }

    private int applyOutboundLineRestock(ReplenishmentTask task, WarehouseOutboundLine ol, int need,
                                         Long operatorId, String refId, boolean preservePhysical) {
        List<DeviceSlotService.SlotRestockAllocation> allocations =
                resolveOutboundSlotAllocations(task.getDeviceId(), ol, need);
        if (allocations.isEmpty()) {
            return restockOutboundLineWithoutSlots(task, ol, need, operatorId, refId);
        }
        return restockOutboundLineWithAllocations(task, ol, allocations, operatorId, refId, preservePhysical);
    }

    private int restockOutboundLineWithoutSlots(ReplenishmentTask task, WarehouseOutboundLine ol, int need,
                                                Long operatorId, String refId) {
        // 开门柜必须走这里加库存：柜上有残留货道时 hasSkuSlots 仍为真，
        // 若只判 hasSkuSlots 会 return 0——补货完成却不加任何库存（静默丢账）
        if (deviceSlotService.isDoorCabinet(task.getDeviceId())
                || !deviceSlotService.hasSkuSlots(task.getDeviceId(), ol.getSkuId())) {
            inventoryLotService.addRestock(
                    task.getDeviceId(), ol.getSkuId(),
                    new InventoryLotService.RestockCommand(
                            ol.getBatchNo(), null, ol.getExpiryDate(), need,
                            new InventoryLotService.LotMovementRef("REPLENISH", refId, operatorId)));
            return need;
        }
        return 0;
    }

    private int restockOutboundLineWithAllocations(ReplenishmentTask task, WarehouseOutboundLine ol,
                                                   List<DeviceSlotService.SlotRestockAllocation> allocations,
                                                   Long operatorId, String refId, boolean preservePhysical) {
        int received = 0;
        for (DeviceSlotService.SlotRestockAllocation alloc : allocations) {
            inventoryLotService.addRestock(
                    task.getDeviceId(), ol.getSkuId(),
                    new InventoryLotService.RestockCommand(
                            ol.getBatchNo(), null, ol.getExpiryDate(), alloc.quantity(),
                            new InventoryLotService.LotMovementRef("REPLENISH", refId, operatorId)));
            deviceSlotService.recordRestock(task.getDeviceId(), alloc.slotCode(), preservePhysical);
            received += alloc.quantity();
        }
        return received;
    }

    /** RESTOCK：有货道按可补容量自动拆分/截断并分配货道；无货道整机落 slotId=null。 */
    private void persistRestockLines(ReplenishmentTask task, Long taskId, ReplenishmentTaskLineDto dto) {
        int qty = dto.quantity();
        // 审计 P1-17（2026-10-15）：qty≤0 明确拒绝而非静默丢弃——静默丢行会让商户以为
        // 提交成功但补货清单缺行（对不上的账）。前端已有数量钳制，此为后端兜底防线。
        if (qty <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "补货数量必须大于 0（sku=" + dto.skuId() + "）");
        }
        // 开门柜没有格子（2026-10-27 用户拍板）：该 SKU 在柜上无任何启用货道时
        // 不分配、不 400，整行落 slotId=null——与完成链 restockOutboundLineWithoutSlots
        // 同口径；旧草稿行携带的已删货道号也在此一并归零。
        // 2026-10-28 用户拍板「判据固定为将邑绑定」：开门柜**不论柜上有没有货道残留**，
        // 补货行都不绑货道（残留行只会把行绑回脏货道，再被 mp 容量门禁二次拦截）。
        if (deviceSlotService.isDoorCabinet(task.getDeviceId())
                || !deviceSlotService.hasSkuSlots(task.getDeviceId(), dto.skuId())) {
            saveRestockLine(taskId, dto, null, qty);
            return;
        }
        String slotId = dto.slotId() != null && !dto.slotId().isBlank()
                ? dto.slotId().trim().toUpperCase() : null;
        if (slotId != null) {
            deviceSlotService.validateRestockLine(task.getDeviceId(), slotId, dto.skuId(), qty);
            saveRestockLine(taskId, dto, slotId, qty);
            return;
        }
        List<DeviceSlotService.SlotRestockAllocation> allocations = deviceSlotService
                .allocateRestockQuantity(task.getDeviceId(), dto.skuId(), qty);
        if (allocations.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "商品 " + dto.skuId() + " 无可用货道容量，请调低数量或调整货道陈列");
        }
        int allocated = 0;
        for (DeviceSlotService.SlotRestockAllocation alloc : allocations) {
            deviceSlotService.validateRestockLine(
                    task.getDeviceId(), alloc.slotCode(), dto.skuId(), alloc.quantity());
            saveRestockLine(taskId, dto, alloc.slotCode(), alloc.quantity());
            allocated += alloc.quantity();
        }
        if (allocated < qty) {
            log.warn("submitTaskLines: truncated {} -> {} for sku={} task={}",
                    qty, allocated, dto.skuId(), taskId);
        }
    }

    private void saveRestockLine(Long taskId, ReplenishmentTaskLineDto dto, String slotId, int qty) {
        ReplenishmentTaskLine line = new ReplenishmentTaskLine();
        line.setTaskId(taskId);
        line.setLineType(RESTOCK);
        line.setSkuId(dto.skuId());
        line.setBatchNo(dto.batchNo());
        line.setProductionDate(dto.productionDate());
        line.setExpiryDate(dto.expiryDate());
        line.setQuantity(qty);
        line.setSlotId(slotId);
        line.setApplied(false);
        taskLineRepository.save(line);
    }

    private void completeRouteIfReady(Long routeId) {
        finalizeRouteIfReady(routeId);
    }

    /**
     * 安全取消空/卡死任务：无已上架明细即可取消（含已签到但未上架，避免空任务冻柜）。
     * 无出库或出库未交接可取消；有 SHIPPED 未签收时回仓并取消在途，不 DELETE 业务表。
     * 任务已 CANCELLED 时仍幂等收口其脏出库/在途（历史联调残留）。
     */
    @Transactional
    public ReplenishmentTaskDto cancelEmptyTask(Long operatorId, Long taskId) {
        return cancelEmptyTask(operatorId, taskId, null);
    }

    /** @param allowedDeviceIds 运营数据范围（null=全局）；范围外任务拒绝取消 */
    @Transactional
    public ReplenishmentTaskDto cancelEmptyTask(Long operatorId, Long taskId,
                                                java.util.Collection<String> allowedDeviceIds) {
        // AU-111：与 completeTask/checkIn 同款收口——任务锁 + 锁内行锁重查，
        // 杜绝「并发签到/提交与取消交错读到旧空明细」竞态。
        return runWithTaskLock(taskId, () -> doCancelEmptyTask(operatorId, taskId, allowedDeviceIds));
    }

    private ReplenishmentTaskDto doCancelEmptyTask(Long operatorId, Long taskId) {
        return doCancelEmptyTask(operatorId, taskId, null);
    }

    private static void requireTaskInScope(ReplenishmentTask task,
                                           java.util.Collection<String> allowedDeviceIds) {
        if (allowedDeviceIds != null && !allowedDeviceIds.contains(task.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该补货任务不在你的数据范围内");
        }
    }

    private ReplenishmentTaskDto doCancelEmptyTask(Long operatorId, Long taskId,
                                                   java.util.Collection<String> allowedDeviceIds) {
        ReplenishmentTask task = requireTaskForUpdate(taskId);
        requireTaskInScope(task, allowedDeviceIds);
        boolean alreadyCancelled = STATUS_CANCELLED.equals(task.getStatus());
        if (STATUS_COMPLETED.equals(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_TASK_ALREADY_COMPLETED);
        }
        // 已取消任务的脏出库收口同样过上架闸：本任务/同出库同柜兄弟任务已有
        // 已应用明细时回滚出库会把已上架货再回仓造假账，必须 fail-closed。
        assertTaskCancellableEmpty(task);
        if (task.getOutboundId() != null) {
            // 未上架可取消回滚：已签收未上柜的出库行按实收量回仓（见 WarehouseService
            // cancelOutboundForDeviceForUnappliedTask），不再因有明细/已签收取消不了。
            warehouseService.cancelOutboundForDeviceForUnappliedTask(
                    task.getOutboundId(), task.getDeviceId(), operatorId);
        } 
        if (!alreadyCancelled) {
            task.setStatus(STATUS_CANCELLED);
            task = taskRepository.save(task);
            if (sessionService != null) {
                sessionService.closeRestockSessionsForTask(taskId, "补货任务已取消，自动关闭开门会话");
            }
            finalizeRouteIfReady(task.getRouteId());
        }
        log.info("cancelEmptyTask taskId={} routeId={} deviceId={} operatorId={} alreadyCancelled={}",
                taskId, task.getRouteId(), task.getDeviceId(), operatorId, alreadyCancelled);
        return toTaskDto(task);
    }

    /**
     * 批次1运营补救：补货任务转派。此前任务派给离职/请假/停用人员后无转派入口，
     * 只能取消重建（有出库单时还取消不了）＝卡死。
     * 口径：仅开放状态（PENDING/IN_PROGRESS/历史 PLANNED）可转；终态拒绝。
     * 已签到（人在柜边、柜机冻结售卖）时转派须先解冻：清签到与行确认、关补货开门会话、
     * 状态回 PENDING，新处理人重新签到——不把旧人的签到/确认冒充新人的现场作业。
     * 已上架明细不回滚（库存真值已动），新处理人接续完成。
     *
     * @param allowedDeviceIds 运营数据范围（null=全局）；任务柜机不在范围内拒绝，防跨商户转派
     */
    @Transactional
    public ReplenishmentTaskDto reassignTask(Long operatorId, Long taskId, Long assigneeUserId,
                                            String reason, java.util.Collection<String> allowedDeviceIds) {
        if (assigneeUserId == null || assigneeUserId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "转派目标不能为空");
        }
        if (reason != null && reason.trim().length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "转派原因过长（上限 200 字）");
        }
        return runWithTaskLock(taskId, () -> {
            ReplenishmentTask task = requireTaskForUpdate(taskId);
            if (!isFulfillableStatus(task.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待执行/进行中的补货任务可转派");
            }
            if (allowedDeviceIds != null && !allowedDeviceIds.contains(task.getDeviceId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该补货任务不在你的数据范围内");
            }
            Long fromUserId = task.getAssigneeUserId();
            if (assigneeUserId.equals(fromUserId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "转派目标与当前处理人相同");
            }
            // 锁内校验目标（存在/ACTIVE/补货权限/柜机范围）：校验与改派同临界区，
            // 防「校验后目标被停用/解绑、任务仍派过去」再次卡死。
            validateReassignTarget(task, assigneeUserId);
            boolean wasCheckedIn = task.getCheckInAt() != null;
            task.setAssigneeUserId(assigneeUserId);
            if (wasCheckedIn) {
                task.setCheckInAt(null);
                task.setCheckInLat(null);
                task.setCheckInLng(null);
                task.setLinesConfirmedAt(null);
                task.setStatus(STATUS_PENDING);
                if (sessionService != null) {
                    sessionService.closeRestockSessionsForTask(taskId, "补货任务已转派，自动关闭原处理人开门会话");
                }
            }
            task = taskRepository.save(task);
            if (wasCheckedIn) {
                // updateById 忽略 null 列：改派清签到字段须显式 wrapper 清列（否则旧签到残留）
                clearReassignCheckInFields(taskId);
            }
            // 通知新处理人所在商户（与建任务同通道；内部 try/catch，通知失败不回滚转派）
            notifyTaskAssigned(task);
            log.info("reassignTask taskId={} routeId={} deviceId={} operatorId={} fromUserId={} toUserId={} wasCheckedIn={} reason={}",
                    taskId, task.getRouteId(), task.getDeviceId(), operatorId, fromUserId,
                    assigneeUserId, wasCheckedIn, reason == null ? "" : reason.trim());
            return toTaskDto(task);
        });
    }

    /**
     * 转派目标校验：存在（软删查不到）且 ACTIVE（与审批转派同口径）；有补货权限
     * （商户执行权 merchant:replenishment:request 或运营补货编辑权 ops:replenishment:edit，
     * 消费者两项皆无自然拒绝）；柜机在目标数据范围内；仅靠商户执行权时另须 FIELD 包
     * （与签到 requireDevicePack 同判据）。不禁运营转给自己（本人接手是合法补救），
     * 只禁转给当前处理人（调用方已校验）。校验闸缺注入 fail-closed。
     */
    private void validateReassignTarget(ReplenishmentTask task, Long assigneeUserId) {
        if (userInfoRepository == null || permissionService == null
                || merchantScopeService == null || merchantFeaturePackService == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "转派目标校验未就绪，请联系管理员");
        }
        UserInfo target = userInfoRepository.selectById(assigneeUserId);
        if (target == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "转派目标用户不存在");
        }
        if (!"ACTIVE".equals(target.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "转派目标账号已停用或注销，不能接收补货任务");
        }
        boolean merchantExecutor = permissionService.hasPermission(
                assigneeUserId, "merchant:replenishment:request");
        boolean opsEditor = permissionService.hasPermission(
                assigneeUserId, "ops:replenishment:edit");
        if (!merchantExecutor && !opsEditor) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "转派目标没有补货权限（需商户补货或运营补货编辑权限）");
        }
        if (!merchantScopeService.canAccessDevice(assigneeUserId, task.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "转派目标不在该柜机所属商户范围内，无法执行该任务");
        }
        if (merchantExecutor && !opsEditor) {
            try {
                merchantFeaturePackService.requireDevicePack(
                        assigneeUserId, task.getDeviceId(), MerchantFeaturePacks.FIELD);
            } catch (ResponseStatusException packDenied) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "该柜机所属商户未开通现场补货功能包，转派目标无法执行该任务");
            }
        }
    }

    /**
     * S-03：单任务「无出库单空任务」清理（仅运营批量入口用）。
     * 任务锁内复核：已有出库单的任务不在此口处理（走路线收口/正常完成），非开放状态拒绝；
     * 其余沿用 {@link #doCancelEmptyTask} 的「无已上架行才可取消」判据（fail-closed 不放宽完成校验）。
     */
    @Transactional
    public ReplenishmentTaskDto cancelNoOutboundTask(Long operatorId, Long taskId) {
        return cancelNoOutboundTask(operatorId, taskId, null);
    }

    @Transactional
    public ReplenishmentTaskDto cancelNoOutboundTask(Long operatorId, Long taskId,
                                                     java.util.Collection<String> allowedDeviceIds) {
        return runWithTaskLock(taskId, () -> {
            ReplenishmentTask task = requireTaskForUpdate(taskId);
            requireTaskInScope(task, allowedDeviceIds);
            if (task.getOutboundId() != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "任务已有出库单，不适用无出库单项清理");
            }
            if (!isFulfillableStatus(task.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待执行/进行中的任务可清理");
            }
            return doCancelEmptyTask(operatorId, taskId, allowedDeviceIds);
        });
    }

    /**
     * S-03：批量取消存量「无出库单且未上架」的开放补货任务（上线前遗留任务清理）。
     * 逐任务独立事务（经 self 代理调 {@link #cancelNoOutboundTask}，各自拿任务锁），单条失败只记入
     * failures 不阻断其余；已有出库单/已上架/终态任务由服务端逐条拒绝并回带原因。
     */
    public CancelReplenishmentTasksResult cancelNoOutboundEmptyTasks(Long operatorId, List<Long> taskIds) {
        return cancelNoOutboundEmptyTasks(operatorId, taskIds, null);
    }

    public CancelReplenishmentTasksResult cancelNoOutboundEmptyTasks(
            Long operatorId, List<Long> taskIds, java.util.Collection<String> allowedDeviceIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return new CancelReplenishmentTasksResult(0, 0, List.of(), List.of());
        }
        List<Long> targets = taskIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (targets.size() > 200) {
            // 不静默截断：运营以为全清了、实际只清前 200
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次批量最多 200 个任务");
        }
        List<Long> cancelled = new ArrayList<>();
        List<CancelReplenishmentTasksResult.Failure> failures = new ArrayList<>();
        for (Long taskId : targets) {
            try {
                self.cancelNoOutboundTask(operatorId, taskId, allowedDeviceIds);
                cancelled.add(taskId);
            } catch (ResponseStatusException e) {
                failures.add(new CancelReplenishmentTasksResult.Failure(taskId,
                        e.getReason() == null || e.getReason().isBlank() ? "取消失败" : e.getReason()));
            }
        }
        return new CancelReplenishmentTasksResult(cancelled.size(), failures.size(), cancelled, failures);
    }

    /**
     * 取消空路线：取消其下所有可空取消的开放任务；若仅剩终态则收口路线为 CANCELLED/COMPLETED。
     * 已 CANCELLED 的任务仍会尝试收口其脏出库/在途。
     */
    @Transactional
    public ReplenishmentRouteDto cancelEmptyRoute(Long operatorId, Long routeId) {
        return cancelEmptyRoute(operatorId, routeId, null);
    }

    @Transactional
    public ReplenishmentRouteDto cancelEmptyRoute(Long operatorId, Long routeId,
                                                  java.util.Collection<String> allowedDeviceIds) {
        return runWithRouteLock(routeId, () -> doCancelEmptyRoute(operatorId, routeId, allowedDeviceIds));
    }

    private ReplenishmentRouteDto doCancelEmptyRoute(Long operatorId, Long routeId,
                                                     java.util.Collection<String> allowedDeviceIds) {
        ReplenishmentRoute route = routeRepository.findByIdForUpdate(routeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.REPLENISHMENT_ROUTE_NOT_FOUND));
        List<ReplenishmentTask> tasks = taskRepository.findByRouteId(routeId);
        if (allowedDeviceIds != null) {
            // 路线无设备归属列：以其任务柜机判定；无任务路线无法证明归属，范围账号拒绝
            if (tasks.isEmpty() || tasks.stream()
                    .anyMatch(t -> !allowedDeviceIds.contains(t.getDeviceId()))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该补货路线不在你的数据范围内");
            }
        }
        if (isTerminalRouteStatus(route.getStatus())) {
            cleanupOrphanOutboundsForTasks(operatorId, tasks);
            log.info("cancelEmptyRoute orphan-cleanup routeId={} operatorId={} status={}",
                    routeId, operatorId, route.getStatus());
            return toRouteDto(route);
        }
        cancelOpenTasksOnRoute(operatorId, tasks);
        finalizeRouteIfReady(routeId);
        route = routeRepository.findById(routeId).orElse(route);
        if (!isTerminalRouteStatus(route.getStatus())) {
            route.setStatus(STATUS_CANCELLED);
            route = routeRepository.save(route);
        }
        log.info("cancelEmptyRoute routeId={} operatorId={} status={}", routeId, operatorId, route.getStatus());
        return toRouteDto(route);
    }

    private static boolean isTerminalRouteStatus(String status) {
        return STATUS_CANCELLED.equals(status) || STATUS_COMPLETED.equals(status);
    }

    /**
     * 任务是否还能被推着往前走（R20 P2-1）。
     *
     * <p>「能推进」的状态白名单而不是「不能推进」的黑名单：任务状态只有
     * PENDING / IN_PROGRESS / COMPLETED / CANCELLED 四种（字典 `replenishment_task_status`），
     * 黑名单一旦漏一种，那条路径就会把终态复活（旧代码两处都只写了 COMPLETED，
     * CANCELLED 全部漏掉）。白名单还顺带 fail-closed 掉拼错/历史脏值。
     * 与 {@code doCheckInTask} 的终态闸同口径：要复活终态必须走显式改派/重建任务。</p>
     *
     * <p>{@code PLANNED} 是路线状态（`replenishment_route_status`），任务上出现它是历史脏值；
     * 按「待处理」同义处理，不做终态。</p>
     */
    private static boolean isFulfillableStatus(String status) {
        return STATUS_PENDING.equals(status) || STATUS_IN_PROGRESS.equals(status) || PLANNED.equals(status);
    }

    private void cleanupOrphanOutboundsForTasks(Long operatorId, List<ReplenishmentTask> tasks) {
        // CONCURRENCY: 同 cancelOpenTasksOnRoute——任务逐条按 taskId 升序行锁重读后
        // 再判/回收出库，与签到/上架串行，防回收与上架并发双写库存。
        List<ReplenishmentTask> ordered = tasks.stream()
                .sorted(java.util.Comparator.comparing(ReplenishmentTask::getTaskId))
                .toList();
        for (ReplenishmentTask snapshot : ordered) {
            ReplenishmentTask task = requireTaskForUpdate(snapshot.getTaskId());
            if (task.getOutboundId() != null && !STATUS_COMPLETED.equals(task.getStatus())) {
                // 终态路线脏出库收口同过上架闸：已上架不回滚（报损/盘点处理），
                // 未上架含已签收未上柜回仓，与单任务取消同口径。
                assertTaskCancellableEmpty(task);
                warehouseService.cancelOutboundForDeviceForUnappliedTask(
                        task.getOutboundId(), task.getDeviceId(), operatorId);
            }
        }
    } 

    private void cancelOpenTasksOnRoute(Long operatorId, List<ReplenishmentTask> tasks) {
        // CONCURRENCY: 调用方 doCancelEmptyRoute 持 runWithRouteLock + 路线行 FOR UPDATE；
        // 任务逐条按 taskId 升序 findByIdForUpdate 行锁重读后再判状态/已上架/取消，
        // 与签到/上架（requireTaskForUpdate 同行锁）串行，防取消与上架并发双写库存。
        List<ReplenishmentTask> ordered = tasks.stream()
                .sorted(java.util.Comparator.comparing(ReplenishmentTask::getTaskId))
                .toList();
        for (ReplenishmentTask snapshot : ordered) {
            ReplenishmentTask task = requireTaskForUpdate(snapshot.getTaskId());
            if (STATUS_COMPLETED.equals(task.getStatus())) {
                continue;
            }
            if (STATUS_CANCELLED.equals(task.getStatus())) {
                try {
                    assertTaskCancellableEmpty(task);
                } catch (ResponseStatusException ex) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_ROUTE_CANCEL_BLOCKED);
                }
                cancelTaskOutboundIfPresent(operatorId, task);
            } else { 
                try {
                    assertTaskCancellableEmpty(task);
                } catch (ResponseStatusException ex) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_ROUTE_CANCEL_BLOCKED);
                }
                cancelTaskOutboundIfPresent(operatorId, task);
                task.setStatus(STATUS_CANCELLED);
                taskRepository.save(task);
                if (sessionService != null) {
                    sessionService.closeRestockSessionsForTask(task.getTaskId(), "补货任务已取消，自动关闭开门会话");
                }
            }
        }
    }

    private void cancelTaskOutboundIfPresent(Long operatorId, ReplenishmentTask task) {
        if (task.getOutboundId() != null) {
            // 调用方已过 assertTaskCancellableEmpty（已取消任务在路线取消内同样先过闸），
            // 未上架含已签收未上柜一律回仓回滚，与单任务取消同口径。
            warehouseService.cancelOutboundForDeviceForUnappliedTask(
                    task.getOutboundId(), task.getDeviceId(), operatorId);
        }
    } 

    private void assertTaskCancellableEmpty(ReplenishmentTask task) {
        // 已签到但尚未上架：允许取消以解除消费者冻柜（BUG-010）；已上架则禁止，
        // 已上架商品后续走报损/柜机盘点，不靠取消任务回滚库存真值。
        boolean hasApplied = taskLineRepository.findByTaskIdOrderByLineIdAsc(task.getTaskId()).stream()
                .anyMatch(ReplenishmentTaskLine::isApplied);
        if (hasApplied) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_CANCEL_NOT_EMPTY);
        }
        // 同出库单同柜的兄弟任务已上架：取消本任务会回滚共用出库行，
        // 把兄弟任务已上架的货再回仓（柜内+仓内双计），同样禁止。
        // 中危19：兄弟行必须 FOR UPDATE 行锁重读后再查 applied——此前普通读，
        // 并发上架（持兄弟任务行锁写 applied）可穿透本闸；且 CANCELLED 兄弟
        // 此前被跳过，已取消兄弟留有 applied 明细时回滚同样双计，一并阻断。
        // 兄弟按 taskId 升序取锁与路线取消同序；与并发上架串行后 applied 必可见。
        if (task.getOutboundId() != null) {
            List<ReplenishmentTask> siblings = taskRepository.findByOutboundId(task.getOutboundId())
                    .stream()
                    .filter(sibling -> sibling != null && sibling.getTaskId() != null
                            && !sibling.getTaskId().equals(task.getTaskId())
                            && task.getDeviceId() != null
                            && task.getDeviceId().equals(sibling.getDeviceId()))
                    .sorted(java.util.Comparator.comparing(ReplenishmentTask::getTaskId))
                    .toList();
            for (ReplenishmentTask snapshot : siblings) {
                ReplenishmentTask sibling = requireTaskForUpdate(snapshot.getTaskId());
                boolean siblingApplied = taskLineRepository
                        .findByTaskIdOrderByLineIdAsc(sibling.getTaskId()).stream()
                        .anyMatch(ReplenishmentTaskLine::isApplied);
                if (siblingApplied) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            ApiMessages.REPLENISHMENT_CANCEL_NOT_EMPTY);
                }
            }
        }
    } 

    /** 路线任务均终态时收口：全取消→CANCELLED；含完成→COMPLETED。 */
    private void finalizeRouteIfReady(Long routeId) {
        if (routeId == null) {
            return;
        }
        runWithRouteLock(routeId, () -> {
            doFinalizeRouteIfReady(routeId);
            return null;
        });
    }

    private void doFinalizeRouteIfReady(Long routeId) {
        List<ReplenishmentTask> routeTasks = taskRepository.findByRouteId(routeId);
        if (routeTasks.isEmpty()) {
            routeRepository.findByIdForUpdate(routeId).ifPresent(route -> {
                if (!STATUS_CANCELLED.equals(route.getStatus()) && !STATUS_COMPLETED.equals(route.getStatus())) {
                    route.setStatus(STATUS_CANCELLED);
                    routeRepository.save(route);
                }
            });
            return;
        }
        boolean allTerminal = routeTasks.stream()
                .allMatch(item -> STATUS_COMPLETED.equals(item.getStatus()) || STATUS_CANCELLED.equals(item.getStatus()));
        if (!allTerminal) {
            return;
        }
        boolean anyCompleted = routeTasks.stream().anyMatch(item -> STATUS_COMPLETED.equals(item.getStatus()));
        routeRepository.findByIdForUpdate(routeId).ifPresent(route -> {
            route.setStatus(anyCompleted ? STATUS_COMPLETED : STATUS_CANCELLED);
            routeRepository.save(route);
        });
    }

    /** 路线下出现未完成任务时，从 COMPLETED 回退为进行中（联调补任务/补签到场景） */
    private void reopenRouteIfActive(Long routeId) {
        if (routeId == null) {
            return;
        }
        runWithRouteLock(routeId, () -> {
            doReopenRouteIfActive(routeId);
            return null;
        });
    }

    private void doReopenRouteIfActive(Long routeId) {
        List<ReplenishmentTask> routeTasks = taskRepository.findByRouteId(routeId);
        boolean hasOpen = routeTasks.stream()
                .anyMatch(item -> !STATUS_COMPLETED.equals(item.getStatus()) && !STATUS_CANCELLED.equals(item.getStatus()));
        if (!hasOpen) {
            return;
        }
        routeRepository.findByIdForUpdate(routeId).ifPresent(route -> {
            if (STATUS_COMPLETED.equals(route.getStatus()) || STATUS_CANCELLED.equals(route.getStatus())) {
                route.setStatus(STATUS_IN_PROGRESS);
                routeRepository.save(route);
            }
        });
    }



    @Transactional(readOnly = true)

    public List<ReplenishmentTaskDto> myTasks(Long assigneeUserId) {
        List<ReplenishmentTask> tasks = taskRepository.findByAssigneeUserIdAndStatusIn(
                assigneeUserId, List.of(STATUS_PENDING, STATUS_IN_PROGRESS));
        Map<String, DeviceInfo> deviceMap = prefetchDevices(tasks);
        Map<Long, ReplenishmentRoute> routeMap = prefetchRoutes(tasks);
        return tasks.stream()
                .map(t -> toTaskDto(t, deviceMap, routeMap))
                .toList();
    }



    @Transactional(readOnly = true)

    public List<DeviceSkuLotDto> listDeviceLots(String deviceId) {

        return lotRepository.findByDeviceId(deviceId).stream()

                .map(this::toLotDto)

                .toList();

    }



    @Transactional(readOnly = true)
    public List<PullOffTaskDto> listOpenPullOffTasks(java.util.Collection<String> deviceIds) {
        return pullOffTaskRepository
                .findByStatusAndDeviceIdInOrderByCreatedAtDesc("OPEN", deviceIds, 500)
                .stream()
                .map(this::toPullOffDto)
                .toList();
    }

    @Transactional
    public PullOffTaskDto ensurePullOffFromLot(String lotId) {
        return ensurePullOffFromLot(lotId, null);
    }

    /** @param allowedDeviceIds 运营数据范围（null=全局）；批次柜机范围外拒绝（中危22） */
    @Transactional
    public PullOffTaskDto ensurePullOffFromLot(String lotId,
                                               java.util.Collection<String> allowedDeviceIds) {
        return toPullOffDto(inventoryLotService.ensureOpenPullOffTask(lotId, allowedDeviceIds));
    }




    @Transactional
    public ReplenishmentRouteDto createTaskFromPullOff(Long operatorId, Long pullOffTaskId,
                                                       CreateFromExpiryRequest request) {
        return createTaskFromPullOff(operatorId, pullOffTaskId, request, null);
    }

    @Transactional
    public ReplenishmentRouteDto createTaskFromPullOff(Long operatorId, Long pullOffTaskId,
                                                       CreateFromExpiryRequest request,
                                                       java.util.Collection<String> allowedDeviceIds) {
        // MA-103：行锁读「临期告警」这一行再做判-建-改。原来 findById 后判 OPEN 就建路线+任务+RESTOCK 行，
        // 并发双击 = 同一条告警双建补货任务（重复出勤、重复扣货）。锁行后第二个事务看到 RESOLVED ⇒ 409。
        // 刻意不给 pull_off_task 加 @Version：那要迁移加列，且会把「判后写」变成需要到处处理重试的乐观锁语义。
        PullOffTask pull = pullOffTaskRepository.findByIdForUpdate(pullOffTaskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "临期告警不存在"));
        if (allowedDeviceIds != null && !allowedDeviceIds.contains(pull.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该临期告警不在你的数据范围内");
        }
        if (!"OPEN".equalsIgnoreCase(pull.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该临期告警已处理");
        }
        String lineType = normalizePullOffLineType(request);
        Long assignee = request != null ? request.assigneeUserId() : null;
        PullOffTaskPlan plan = preparePullOffTaskPlan(pull, lineType);
        if (RESTOCK.equals(lineType) && !hasHomeWarehouse(pull.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "设备未绑定所属分仓，请先配置柜机所属仓并完成采购入库后再生成补货任务");
        }

        ReplenishmentRoute route = new ReplenishmentRoute();
        route.setRouteName("临期-" + pull.getDeviceId() + "-" + pull.getSkuId());
        route.setAssigneeUserId(assignee != null ? assignee : operatorId);
        route.setPlannedDate(LocalDate.now());
        route.setStatus(PLANNED);
        route = routeRepository.save(route);

        ReplenishmentTask task = new ReplenishmentTask();
        task.setRouteId(route.getRouteId());
        task.setDeviceId(pull.getDeviceId());
        task.setAssigneeUserId(route.getAssigneeUserId());
        task.setStatus(STATUS_PENDING);
        task.setNotes("from-expiry:" + pull.getTaskId()
                + (pull.getReason() != null ? " " + pull.getReason() : ""));
        task = taskRepository.save(task);
        if (RESTOCK.equals(lineType)) {
            Long outboundId = warehouseService.tryCreateOutboundFromLines(route.getRouteId(),
                    pull.getDeviceId(), route.getAssigneeUserId(),
                    java.util.Map.of(pull.getSkuId(), plan.qty()), null, "expiry restock task");
            if (outboundId == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        ApiMessages.REPLENISHMENT_WAREHOUSE_STOCK_INSUFFICIENT);
            }
            java.util.Map<String, Integer> expiryNeed = java.util.Map.of(pull.getSkuId(), plan.qty());
            warehouseService.assertOutboundCoversRequest(outboundId, pull.getDeviceId(), expiryNeed);
            task.setOutboundId(outboundId);
            task = taskRepository.save(task);
            self.generateLinesFromOutbound(outboundId);
        } else {
            persistPullOffTaskLines(task.getTaskId(), lineType, pull, plan);
        }
        notifyTaskAssigned(task);
        pull.setStatus("RESOLVED");
        pull.setResolvedAt(Instant.now());
        pullOffTaskRepository.save(pull);
        return toRouteDto(route);
    }

    public record BatchExpiryItemResult(Long taskId, boolean ok, String message, Long routeId) {}

    /**
     * 临期批量生成（B7）：勾选多行按柜合并——同柜只建一条路线 + 一个任务，
     * 行明细逐条落（PULL_OFF）或出库量按 SKU 合并（RESTOCK）；不同柜各一条。
     * 逐柜独立事务（self.createMergedExpiryRoute）：一柜失败不连坐其它柜，
     * 柜内任一行已处理则整柜回滚并逐条回原因（避免半柜生成后状态对不上）。
     * 幂等：已 RESOLVED 的告警逐条拒绝，不重复建任务。
     */
    public List<BatchExpiryItemResult> createTasksFromExpiryBatch(
            Long operatorId, List<Long> pullOffTaskIds, CreateFromExpiryRequest request,
            java.util.Collection<String> scopedDeviceIds) {
        if (pullOffTaskIds == null || pullOffTaskIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择临期行");
        }
        List<Long> ids = pullOffTaskIds.stream()
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || ids.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    ids.isEmpty() ? "请选择临期行" : "单次批量最多 100 行");
        }
        String lineType = normalizePullOffLineType(request);
        // 先按柜分组（只读查 deviceId；行锁与状态判据在逐柜事务内复核）
        Map<String, List<Long>> byDevice = new java.util.LinkedHashMap<>();
        Map<Long, String> missing = new java.util.HashMap<>();
        // 批量点查（禁逐 id selectById N+1）；分组/缺失判定仍按入参序。
        Map<Long, PullOffTask> pullById = pullOffTaskRepository.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(PullOffTask::getTaskId, p -> p, (a, b) -> a));
        for (Long id : ids) {
            var pull = pullById.get(id);
            if (pull == null) {
                missing.put(id, "临期告警不存在");
            } else {
                byDevice.computeIfAbsent(pull.getDeviceId(), k -> new java.util.ArrayList<>()).add(id);
            }
        }
        Map<Long, BatchExpiryItemResult> byId = new java.util.HashMap<>();
        missing.forEach((id, msg) -> byId.put(id, new BatchExpiryItemResult(id, false, msg, null)));
        for (var entry : byDevice.entrySet()) {
            if (scopedDeviceIds != null && !scopedDeviceIds.contains(entry.getKey())) {
                for (Long id : entry.getValue()) {
                    byId.put(id, new BatchExpiryItemResult(id, false, "不在数据范围内", null));
                }
                continue;
            }
            try {
                ReplenishmentRouteDto route = self.createMergedExpiryRoute(
                        operatorId, entry.getValue(), lineType,
                        request != null ? request.assigneeUserId() : null);
                for (Long id : entry.getValue()) {
                    byId.put(id, new BatchExpiryItemResult(id, true, "已生成", route.routeId()));
                }
            } catch (ResponseStatusException e) {
                String msg = e.getReason() == null ? "生成失败" : e.getReason();
                for (Long id : entry.getValue()) {
                    byId.put(id, new BatchExpiryItemResult(id, false, msg, null));
                }
            }
        }
        return ids.stream().map(byId::get).toList();
    }

    /** 同柜合并生成一条路线（B7）：行锁顺序按 taskId 升序，防并发批量死锁。 */
    @Transactional
    public ReplenishmentRouteDto createMergedExpiryRoute(
            Long operatorId, List<Long> pullOffTaskIds, String lineType, Long assignee) {
        List<Long> sorted = pullOffTaskIds.stream().sorted().toList();
        List<PullOffTask> pulls = new java.util.ArrayList<>();
        for (Long id : sorted) {
            PullOffTask pull = pullOffTaskRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "临期告警不存在"));
            if (!"OPEN".equalsIgnoreCase(pull.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该临期告警已处理");
            }
            pulls.add(pull);
        }
        String deviceId = pulls.get(0).getDeviceId();
        if (pulls.stream().anyMatch(p -> !java.util.Objects.equals(p.getDeviceId(), deviceId))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "合并生成须为同一柜机");
        }
        List<PullOffTaskPlan> plans = pulls.stream()
                .map(p -> preparePullOffTaskPlan(p, lineType)).toList();
        if (RESTOCK.equals(lineType) && !hasHomeWarehouse(deviceId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "设备未绑定所属分仓，请先配置柜机所属仓并完成采购入库后再生成补货任务");
        }
        ReplenishmentRoute route = new ReplenishmentRoute();
        route.setRouteName("临期-" + deviceId + "-" + pulls.size() + "行");
        route.setAssigneeUserId(assignee != null ? assignee : operatorId);
        route.setPlannedDate(LocalDate.now());
        route.setStatus(PLANNED);
        route = routeRepository.save(route);

        ReplenishmentTask task = new ReplenishmentTask();
        task.setRouteId(route.getRouteId());
        task.setDeviceId(deviceId);
        task.setAssigneeUserId(route.getAssigneeUserId());
        task.setStatus(STATUS_PENDING);
        task.setNotes("from-expiry-batch:" + sorted);
        task = taskRepository.save(task);
        if (RESTOCK.equals(lineType)) {
            Map<String, Integer> skuQty = new java.util.LinkedHashMap<>();
            for (int i = 0; i < pulls.size(); i++) {
                skuQty.merge(pulls.get(i).getSkuId(), plans.get(i).qty(), Integer::sum);
            }
            Long outboundId = warehouseService.tryCreateOutboundFromLines(route.getRouteId(),
                    deviceId, route.getAssigneeUserId(), skuQty, null, "expiry restock task");
            if (outboundId == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        ApiMessages.REPLENISHMENT_WAREHOUSE_STOCK_INSUFFICIENT);
            }
            warehouseService.assertOutboundCoversRequest(outboundId, deviceId, skuQty);
            task.setOutboundId(outboundId);
            task = taskRepository.save(task);
            self.generateLinesFromOutbound(outboundId);
        } else {
            for (int i = 0; i < pulls.size(); i++) {
                persistPullOffTaskLines(task.getTaskId(), lineType, pulls.get(i), plans.get(i));
            }
        }
        notifyTaskAssigned(task);
        for (PullOffTask pull : pulls) {
            pull.setStatus("RESOLVED");
            pull.setResolvedAt(Instant.now());
            pullOffTaskRepository.save(pull);
        }
        return toRouteDto(route);
    }

    /**
     * CB-018 ①（2026-10-09）：补货建议一键生成补货任务。原链路建议只能看
     * （GET /replenishment/suggest），运营要人工照抄到补货单——现一键转成
     * 路线（PLANNED）+ 任务（PENDING）+ RESTOCK 行（必须绑定所属分仓并生成出库单，禁止无库存草稿行）。
     * 口径与建议页一致（fillToPar=false：
     * 仅 minLevel/ROP 触发，在途已抵扣）；批次（batchNo/生产/效期）留空，
     * 由仓配出库链路回填（generateLinesFromOutbound 已支持按出库行回写）。
     * <b>P1-32（2026-12-05）已改为幂等复用</b>：同设备已有 PENDING/IN_PROGRESS 的
     * {@code from-suggest:} 任务时直接返回既有路线——原先「不做防重」会重复预留（见方法内注释）。
     */
    @Transactional
    public ReplenishmentRouteDto createTaskFromSuggestion(Long operatorId, String deviceId, Long assigneeUserId) {
        // CONCURRENCY: 同设备 from-suggest 活跃任务幂等复用；新建路线/出库分支走仓库 DRAFT 防重复占用库存，
        // 且后续不再生成无库存来源草稿行（2026-12-23 闭环）。
        String dev = deviceId == null ? "" : deviceId.trim();
        if (dev.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择设备");
        }
        // P1-32（2026-12-05）：同设备已有「建议生成」的待执行/执行中任务时**直接复用**，不再造新单。
        // 原实现显式「不做防重」：连点两次会生成两条路线 + 两份 DRAFT 出库预留，
        // available 被吃两次，真实出库时报「可用库存不足」；而清理只收空草稿，
        // 活跃路线的重复 DRAFT 不会被回收，缺口就此固化。
        // 只复用 notes=from-suggest: 开头的任务：手工建的补货任务可能是有意并行的另一条路线。
        var activeTasks = taskRepository.findByDeviceIdAndStatusIn(
                dev, List.of(STATUS_PENDING, STATUS_IN_PROGRESS));
        Map<Long, ReplenishmentRoute> activeRoutes = prefetchRoutes(activeTasks);
        for (ReplenishmentTask active : activeTasks) {
            String notes = active.getNotes();
            if (notes == null || !notes.startsWith("from-suggest:")) {
                continue;
            }
            ReplenishmentRoute existing = activeRoutes.get(active.getRouteId());
            if (existing != null) {
                log.info("createTaskFromSuggestion 复用既有任务 task={} route={} device={}",
                        active.getTaskId(), existing.getRouteId(), dev);
                return toRouteDto(existing);
            }
        }
        Map<String, Integer> skuQty = new LinkedHashMap<>();
        for (ReplenishmentSuggestDto s : warehouseService.suggestForDevice(dev)) {
            if (s.suggestQty() > 0 && s.skuId() != null && !s.skuId().isBlank()) {
                skuQty.merge(s.skuId(), s.suggestQty(), Integer::sum);
            }
        }
        if (skuQty.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.REPLENISHMENT_NO_GAP);
        }
        // 所有商品上架必须有仓库出库来源：设备须绑定分仓，且分仓有可用库存（采购/调拨入库）。
        // 无主仓或无库存一律拒绝，不再落草稿行直加柜机库存；避免先建路线/任务/通知再回滚。
        if (!hasHomeWarehouse(dev)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "设备未绑定所属分仓，请先配置柜机所属仓并完成采购入库后再生成补货任务");
        }
        ReplenishmentRoute route = new ReplenishmentRoute();
        route.setRouteName("建议-" + dev + "-" + LocalDate.now());
        // 自动建任务链路 operatorId=0（系统）⇒ 0 不落指派（留空=待派单），避免脏外键语义
        route.setAssigneeUserId(assigneeUserId != null && assigneeUserId > 0 ? assigneeUserId
                : (operatorId != null && operatorId > 0 ? operatorId : null));
        route.setPlannedDate(LocalDate.now());
        route.setStatus(PLANNED);
        route = routeRepository.save(route);

        ReplenishmentTask task = new ReplenishmentTask();
        task.setRouteId(route.getRouteId());
        task.setDeviceId(dev);
        task.setAssigneeUserId(route.getAssigneeUserId());
        task.setStatus(STATUS_PENDING);
        task.setNotes("from-suggest:" + dev);
        task = taskRepository.save(task);
        // 2026-12-23 审查：出库按建议页同一口径（fillToPar=false）的 skuQty 分配，
        // 不再走 createOutboundForRoute 的 fillToPar=true 重算导致「建议 1 件却按满货道出库」。
        Long outboundId = warehouseService.tryCreateOutboundFromLines(
                route.getRouteId(), dev, route.getAssigneeUserId(), skuQty, null, "suggestion replenishment task");
        if (outboundId == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ApiMessages.REPLENISHMENT_WAREHOUSE_STOCK_INSUFFICIENT);
        }
        warehouseService.assertOutboundCoversRequest(outboundId, dev, skuQty);
        // 高危7：必须回写 task.outbound_id 再生成明细——generateLinesFromOutbound 按
        // outbound_id 反查任务，未回写时查不到本任务，明细永不生成（与临期/要货两条
        // 同族链路一致：先 setOutboundId+save，再 generate）。
        task.setOutboundId(outboundId);
        task = taskRepository.save(task);
        self.generateLinesFromOutbound(outboundId);
        notifyTaskAssigned(task);
        return toRouteDto(route);
    }

    private boolean hasHomeWarehouse(String deviceId) {
        return deviceRepository.findById(deviceId)
                .map(d -> d.getHomeWarehouseId() != null && !d.getHomeWarehouseId().isBlank())
                .orElse(false);
    }

    private static String normalizePullOffLineType(CreateFromExpiryRequest request) {
        String lineType = request != null && request.lineType() != null
                ? request.lineType().trim().toUpperCase(java.util.Locale.ROOT)
                : "PULL_OFF";
        if (!"PULL_OFF".equals(lineType) && !RESTOCK.equals(lineType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "lineType 仅支持 PULL_OFF 或 RESTOCK");
        }
        return lineType;
    }

    private record PullOffTaskPlan(int qty, List<DeviceSlotService.SlotRestockAllocation> restockAllocs) {}

    private PullOffTaskPlan preparePullOffTaskPlan(PullOffTask pull, String lineType) {
        // 中危：临期量为 0 时不得 Math.max(1,0) 造出 1 件任务行/出库量——柜内已无此货，
        // 造 1 会虚增下架/补货并可能扣错批次。明确拒绝，由运营关闭该告警。
        if (pull.getQuantity() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "临期告警数量为 0，无法生成任务：sku=" + pull.getSkuId());
        }
        int qty = pull.getQuantity();
        List<DeviceSlotService.SlotRestockAllocation> restockAllocs = List.of();
        if (!RESTOCK.equals(lineType)) {
            return new PullOffTaskPlan(qty, restockAllocs);
        }
        // 开门柜按商品备货（判据=将邑绑定）：不要求该 SKU 绑货道，也不受货道余量限幅
        if (deviceSlotService.isDoorCabinet(pull.getDeviceId())) {
            return new PullOffTaskPlan(qty, restockAllocs);
        }
        if (!deviceSlotService.hasSkuSlots(pull.getDeviceId(), pull.getSkuId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该商品未绑定货道，无法创建补货任务；请先在货道配置中绑定 SKU");
        }
        int headroom = deviceSlotService.totalHeadroomForSku(pull.getDeviceId(), pull.getSkuId());
        if (headroom <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该商品货道已满，无法创建补货任务；请改用「下架任务」腾出库存后再补");
        }
        if (qty > headroom) {
            qty = headroom;
        }
        restockAllocs = deviceSlotService.allocateRestockQuantity(pull.getDeviceId(), pull.getSkuId(), qty);
        if (restockAllocs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该商品货道已满，无法创建补货任务；请改用「下架任务」腾出库存后再补");
        }
        return new PullOffTaskPlan(qty, restockAllocs);
    }

    private void persistPullOffTaskLines(Long taskId, String lineType, PullOffTask pull, PullOffTaskPlan plan) {
        // CONCURRENCY: 私有落行助手：仅 INSERT 新建任务行（随建任务同事务），任务状态推进在 runWithTaskLock 锁内；新建行无并发更新面
        if (RESTOCK.equals(lineType)) {
            if (plan.restockAllocs().isEmpty()) {
                // 开门柜：无货道分配 ⇒ 整行落无货道行（不能因空分配而少建行）
                ReplenishmentTaskLine line = new ReplenishmentTaskLine();
                line.setTaskId(taskId);
                line.setLineType(lineType);
                line.setSkuId(pull.getSkuId());
                line.setBatchNo(pull.getBatchNo());
                line.setQuantity(plan.qty());
                line.setApplied(false);
                taskLineRepository.save(line);
                return;
            }
            for (DeviceSlotService.SlotRestockAllocation alloc : plan.restockAllocs()) {
                ReplenishmentTaskLine line = new ReplenishmentTaskLine();
                line.setTaskId(taskId);
                line.setLineType(lineType);
                line.setSkuId(pull.getSkuId());
                line.setBatchNo(pull.getBatchNo());
                line.setQuantity(alloc.quantity());
                line.setSlotId(alloc.slotCode());
                line.setApplied(false);
                taskLineRepository.save(line);
            }
            return;
        }
        ReplenishmentTaskLine line = new ReplenishmentTaskLine();
        line.setTaskId(taskId);
        line.setLineType(lineType);
        line.setSkuId(pull.getSkuId());
        line.setBatchNo(pull.getBatchNo());
        line.setQuantity(plan.qty());
        // 第10轮批次3：系统生成下架行（效期等）默认责任方待认定 + 报损去向，
        // 完成时同走治理闸（超阈值/成本未知审批、报损台账），不无声消失。
        line.setResponsibleParty(InventoryAdjustmentService.PARTY_UNDETERMINED);
        line.setDisposition("WRITE_OFF");
        line.setApplied(false);
        taskLineRepository.save(line);
    }

    /** 补货任务指派站内信（商户端消息中心）。 */
    private void notifyTaskAssigned(ReplenishmentTask task) {
        if (task == null || task.getDeviceId() == null || task.getDeviceId().isBlank()) {
            return;
        }
        try {
            // 用柜机所属商户发信，避免运营超管 assignee 走 merchant:portal:access 导致整单回滚（BUG-014）
            String merchantId = deviceRepository.findById(task.getDeviceId())
                    .map(DeviceInfo::getMerchantId)
                    .filter(id -> id != null && !id.isBlank())
                    .orElse(null);
            if (merchantId == null) {
                return;
            }
            String deviceName = deviceRepository.findById(task.getDeviceId())
                    .map(d -> d.getDeviceName() != null ? d.getDeviceName() : task.getDeviceId())
                    .orElse(task.getDeviceId());
            notificationService.notifyMerchant(
                    merchantId,
                    "replenishment_assigned",
                    Map.of("taskId", String.valueOf(task.getTaskId()),
                            "deviceName", deviceName,
                            "time", com.aicabinet.trade.support.TimeWindows.now().toString()),
                    "REPLENISHMENT",
                    String.valueOf(task.getTaskId()));
        } catch (Exception e) {
            log.warn("replenishment notification failed task={}", task.getTaskId(), e);
        }
    }



    private DeviceInventoryDto toInventoryDto(DeviceSkuInventory inv) {
        String skuId = inv.getId() == null ? null : inv.getId().getSkuId();
        return toInventoryDto(inv, new java.util.HashMap<>(), new java.util.HashMap<>(),
                loadUnitBySku(skuId == null || skuId.isBlank() ? java.util.Set.of() : java.util.Set.of(skuId)));
    }

    /** 读面补单位（sku_catalog.unit）：查询失败回空表——单位只影响展示后缀，不能把库存读面打挂。 */
    private Map<String, String> loadUnitBySku(java.util.Collection<String> skuIds) {
        Map<String, String> units = new java.util.HashMap<>();
        if (skuCatalogMapper == null || skuIds == null || skuIds.isEmpty()) {
            return units;
        }
        try {
            for (com.aicabinet.trade.domain.SkuCatalog sku : skuCatalogMapper.selectList(
                    Wrappers.<com.aicabinet.trade.domain.SkuCatalog>lambdaQuery()
                            .in(com.aicabinet.trade.domain.SkuCatalog::getSkuId, skuIds))) {
                if (sku != null && sku.getSkuId() != null && sku.getUnit() != null && !sku.getUnit().isBlank()) {
                    units.put(sku.getSkuId(), sku.getUnit().trim());
                }
            }
        } catch (RuntimeException e) {
            return units;
        }
        return units;
    }

    private DeviceInventoryDto toInventoryDto(DeviceSkuInventory inv,
                                              Map<String, Map<String, Integer>> sellableByDevice,
                                              Map<String, java.util.Set<String>> lotSkusByDevice,
                                              Map<String, String> unitBySku) {
        String deviceId = inv.getId().getDeviceId();
        String skuId = inv.getId().getSkuId();
        // 与 DeviceSlotService.toInventoryDto / MerchantInventoryPortalService 同一条口径：
        // 只有「柜 + SKU」有批次行才走账本可售，否则回退台账 quantity。
        java.util.Set<String> lotSkus = lotSkusByDevice.computeIfAbsent(
                deviceId, inventoryLotService::lotLedgerSkuIds);
        Map<String, Integer> bySku = lotSkus.contains(skuId)
                ? sellableByDevice.computeIfAbsent(deviceId, inventoryLotService::sellableQtyBySku)
                : null;
        int qty = SkuStockLevel.sellableQty(inv, lotSkus, bySku);
        return new DeviceInventoryDto(
                deviceId, skuId,
                qty, inv.getCapacity(), inv.getLowThreshold(), inv.getUpdatedAt(),
                inv.getVersion(), inv.getLastRestockQty(), null, null,
                unitBySku == null ? null : unitBySku.get(skuId)
        );
    }



    private ReplenishmentRouteDto toRouteDto(ReplenishmentRoute route) {

        List<ReplenishmentTask> rawTasks = taskRepository.findByRouteId(route.getRouteId());
        // N+1 优化：route 已入参，直接建单条 routeMap；device 批量 prefetch。
        Map<String, DeviceInfo> deviceMap = prefetchDevices(rawTasks);
        Map<Long, ReplenishmentRoute> routeMap = Map.of(route.getRouteId(), route);
        List<ReplenishmentTaskDto> tasks = rawTasks.stream()
                .map(t -> toTaskDto(t, deviceMap, routeMap))
                .toList();

        List<RouteWaypointDto> waypoints = List.of();

        if (route.getRouteGeoJson() != null && !route.getRouteGeoJson().isBlank()) {

            try {
                waypoints = objectMapper.readValue(route.getRouteGeoJson(),
                        objectMapper.getTypeFactory().constructCollectionType(List.class, RouteWaypointDto.class));
            } catch (Exception ignored) {
                // Corrupt route geo JSON: expose route without reconstructed waypoints.
            }

        }

        return new ReplenishmentRouteDto(

                route.getRouteId(), route.getRouteName(), route.getAssigneeUserId(),

                route.getPlannedDate(), route.getStatus(), tasks, route.getCreatedAt(),

                resolveRouteDistanceM(route, tasks, waypoints), waypoints

        );

    }

    /** 路线里程：优先取规划值；缺失时按路线坐标或任务设备坐标估算（Haversine）。 */
    private Integer resolveRouteDistanceM(ReplenishmentRoute route,
                                          List<ReplenishmentTaskDto> tasks,
                                          List<RouteWaypointDto> waypoints) {
        if (route.getTotalDistanceM() != null && route.getTotalDistanceM() > 0) {
            return route.getTotalDistanceM();
        }
        double dist = waypoints != null && !waypoints.isEmpty()
                ? distanceFromWaypoints(waypoints)
                : distanceFromTaskDevices(tasks);
        return (int) Math.round(dist);
    }

    private static double distanceFromWaypoints(List<RouteWaypointDto> waypoints) {
        double dist = 0;
        for (int i = 1; i < waypoints.size(); i++) {
            RouteWaypointDto a = waypoints.get(i - 1);
            RouteWaypointDto b = waypoints.get(i);
            if ((a.latitude() != 0 || a.longitude() != 0) && (b.latitude() != 0 || b.longitude() != 0)) {
                dist += haversineMeters(a.latitude(), a.longitude(), b.latitude(), b.longitude());
            }
        }
        return dist;
    }

    private double distanceFromTaskDevices(List<ReplenishmentTaskDto> tasks) {
        // 批量点查（禁逐任务 findById N+1）；里程点序仍按任务序（含同柜重复点）。
        Set<String> deviceIds = tasks.stream()
                .map(ReplenishmentTaskDto::deviceId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
        Map<String, DeviceInfo> deviceById = deviceIds.isEmpty() ? Map.of()
                : deviceRepository.findByDeviceIdIn(deviceIds).stream()
                        .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a, b) -> a));
        java.util.List<DeviceInfo> ordered = new java.util.ArrayList<>();
        for (ReplenishmentTaskDto t : tasks) {
            if (t.deviceId() == null || t.deviceId().isBlank()) {
                continue;
            }
            DeviceInfo device = deviceById.get(t.deviceId());
            if (device != null && DeviceLocationSupport.hasCoords(device)) {
                ordered.add(device);
            }
        }
        double dist = 0;
        for (int i = 1; i < ordered.size(); i++) {
            DeviceInfo a = ordered.get(i - 1);
            DeviceInfo b = ordered.get(i);
            dist += haversineMeters(a.getLatitude(), a.getLongitude(), b.getLatitude(), b.getLongitude());
        }
        return dist;
    }



    /** 按任务 ID 取任务 DTO（自主发起补货等外部流程复用）。 */
    @Transactional(readOnly = true)
    public ReplenishmentTaskDto getTaskDto(Long taskId) {
        ReplenishmentTask task = taskRepository.findById(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "补货任务不存在"));
        return toTaskDto(task);
    }

    /**
     * N+1 优化（2026-12-10）：toTaskDto / resolveCheckInDistanceM 原逐行查 device + route。
     * 批量场景（myTasks / toRouteDto / 履约分页）先一次性 prefetch 到 Map，再传进来。
     * 单 task 调用（getTaskDto / 各完成/取消返回）委托此方法内部自动 batch。
     */
    private ReplenishmentTaskDto toTaskDto(ReplenishmentTask t,
                                           Map<String, DeviceInfo> deviceMap,
                                           Map<Long, ReplenishmentRoute> routeMap) {
        String deviceName = null;
        Boolean deviceHasCoords = null;
        DeviceInfo device = t.getDeviceId() != null ? deviceMap.get(t.getDeviceId()) : null;
        if (device != null) {
            deviceName = device.getDeviceName();
            deviceHasCoords = DeviceLocationSupport.hasCoords(device);
        }
        ReplenishmentRoute route = t.getRouteId() == null ? null : routeMap.get(t.getRouteId());
        var urgency = com.aicabinet.trade.service.support.ReplenishmentUrgency
                .assessTask(t.getPriority(), t.getDueAt(), t.getStatus(), Instant.now());
        return new ReplenishmentTaskDto(
                t.getTaskId(), t.getRouteId(), t.getDeviceId(), t.getAssigneeUserId(),
                t.getStatus(), displayNotes(t.getNotes()), t.getCompletedAt(),
                t.getCheckInAt(), t.getCheckInLat(), t.getCheckInLng(),
                resolveCheckInDistanceM(t, device),
                t.getOutboundId(), t.getCreatedAt(),
                deviceName,
                route != null ? route.getRouteName() : null,
                route != null ? route.getPlannedDate() : null,
                null,
                null,
                deviceHasCoords,
                t.getLinesConfirmedAt(),
                t.getPriority(), t.getDueAt(), urgency.rank(), urgency.label(),
                urgency.overdue(), device == null ? null : device.getRouteCode()
        );
    }

    /**
     * M-6 读侧收口：自主补货任务 notes 首行是内部创建人标记
     * （{@code self-initiated by user <id>}，去重/归属判据，见
     * MerchantReplenishmentService.selfInitiatedNotes），不得原样下发到
     * 商户端/后台列表——此前 DTO 直出 t.getNotes()，标记连同内部 userId
     * 一起泄漏到读侧。展示只留商户备注正文；无备注时返回 null（前端按无备注渲染）。
     * 落库值不变，创建人解析与去重前缀查不受影响。
     */
    static String displayNotes(String notes) {
        if (notes == null) {
            return null;
        }
        String prefix = "self-initiated by user ";
        if (!notes.startsWith(prefix)) {
            return notes;
        }
        String rest = notes.substring(prefix.length());
        int end = 0;
        while (end < rest.length() && Character.isDigit(rest.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return notes;
        }
        String tail = rest.substring(end).trim();
        if (tail.isEmpty()) {
            return null;
        }
        // 落库形态 marker + "\n备注：<正文>"：剥掉「备注：」前缀只留正文
        if (tail.startsWith("备注：")) {
            tail = tail.substring("备注：".length()).trim();
        }
        return tail.isEmpty() ? null : tail;
    }

    /** 单 task 便捷入口：内部自行 prefetch 所需 device/route 后转发到 batch 版本。 */
    private ReplenishmentTaskDto toTaskDto(ReplenishmentTask t) {
        Map<String, DeviceInfo> deviceMap = new HashMap<>();
        Map<Long, ReplenishmentRoute> routeMap = new HashMap<>();
        if (t.getDeviceId() != null) {
            deviceRepository.findById(t.getDeviceId()).ifPresent(d -> deviceMap.put(t.getDeviceId(), d));
        }
        if (t.getRouteId() != null) {
            routeRepository.findById(t.getRouteId()).ifPresent(r -> routeMap.put(t.getRouteId(), r));
        }
        return toTaskDto(t, deviceMap, routeMap);
    }

    /**
     * 批量 prefetch device：从 tasks 收集所有 device_id，一次性查回。
     * 返回 Map<device_id, DeviceInfo>；device 缺席的 key 不进 Map（toTaskDto 里 get() 为 null）。
     */
    private Map<String, DeviceInfo> prefetchDevices(java.util.Collection<ReplenishmentTask> tasks) {
        Set<String> ids = new java.util.HashSet<>();
        for (ReplenishmentTask t : tasks) {
            if (t.getDeviceId() != null) ids.add(t.getDeviceId());
        }
        if (ids.isEmpty()) return new java.util.HashMap<>();
        return deviceRepository.findByDeviceIdIn(ids).stream()
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, d -> d, (a, b) -> a, java.util.HashMap::new));
    }

    /** 批量 prefetch route：一次性查回后按 routeId 建 Map。 */
    private Map<Long, ReplenishmentRoute> prefetchRoutes(java.util.Collection<ReplenishmentTask> tasks) {
        Set<Long> ids = new java.util.HashSet<>();
        for (ReplenishmentTask t : tasks) {
            if (t.getRouteId() != null) ids.add(t.getRouteId());
        }
        if (ids.isEmpty()) return new java.util.HashMap<>();
        return routeRepository.findByRouteIdInOrderByRouteIdAsc(new java.util.ArrayList<>(ids)).stream()
                .collect(Collectors.toMap(ReplenishmentRoute::getRouteId, r -> r, (a, b) -> a, java.util.HashMap::new));
    }

    private ReplenishmentFulfillmentTaskDto toFulfillmentTaskDto(
            ReplenishmentTask task, ReplenishmentRoute route, Map<Long, Integer> unassignedByTask,
            Map<String, DeviceInfo> deviceMap, Map<Long, ReplenishmentRoute> routeMap) {
        // N+1 优化：直接用 batch 版本的 toTaskDto，不再单参内部逐行查 device/route
        ReplenishmentTaskDto base = toTaskDto(task, deviceMap, routeMap);
        String routeName = route != null ? route.getRouteName() : null;
        Long assignee;
        if (base.assigneeUserId() != null) {
            assignee = base.assigneeUserId();
        } else if (route != null) {
            assignee = route.getAssigneeUserId();
        } else {
            assignee = null;
        }
        return new ReplenishmentFulfillmentTaskDto(
                base.taskId(),
                base.routeId(),
                routeName,
                base.deviceId(),
                assignee,
                base.status(),
                base.notes(),
                base.completedAt(),
                base.checkInAt(),
                base.checkInLat(),
                base.checkInLng(),
                base.checkInDistanceM(),
                base.outboundId(),
                base.createdAt(),
                base.deviceName(),
                unassignedByTask.getOrDefault(task.getTaskId(), 0)
        );
    }

    /**
     * 取签到坐标与设备的距离米。设备从 Map 传入（N+1 优化，避免逐行查 device）。
     * 单 task 调用仍可用下方无参版本，内部自行查 device。
     */
    private Double resolveCheckInDistanceM(ReplenishmentTask t, DeviceInfo device) {
        if (t.getCheckInLat() == null || t.getCheckInLng() == null
                || device == null || device.getLatitude() == null || device.getLongitude() == null) {
            return null;
        }
        return haversineMeters(device.getLatitude(), device.getLongitude(), t.getCheckInLat(), t.getCheckInLng());
    }

    /** 单 task 便捷入口：内部查 device 后转发。 */
    private Double resolveCheckInDistanceM(ReplenishmentTask t) {
        if (t.getDeviceId() == null) return null;
        DeviceInfo device = deviceRepository.findById(t.getDeviceId()).orElse(null);
        return resolveCheckInDistanceM(t, device);
    }



    private ReplenishmentTaskLineDto toLineDto(ReplenishmentTaskLine line) {

        return new ReplenishmentTaskLineDto(

                line.getLineId(), line.getLineType(), line.getSkuId(), resolveSkuName(line.getSkuId()), line.getBatchNo(),

                line.getProductionDate(), line.getExpiryDate(), line.getQuantity(),

                line.getSlotId(), line.isApplied(),

                line.getResponsibleParty(), line.getDisposition(), line.getReturnWarehouseId()

        );

    }

    /**
     * 明细展示商品名：名称+规格（如东鹏特饮250ml），与要货明细 formatReplenRequestProduct 口径一致；
     * 目录缺失时回落编码。
     */
    private String resolveSkuName(String skuId) {
        if (skuId == null || skuId.isBlank()) return null;
        var catalog = skuCatalogMapper.selectById(skuId);
        if (catalog == null) return skuId;
        String display = SkuDisplayNames.of(catalog);
        return display != null ? display : skuId;
    }



    private DeviceSkuLotDto toLotDto(DeviceSkuLot lot) {

        return new DeviceSkuLotDto(

                lot.getLotId(), lot.getDeviceId(), lot.getSkuId(), lot.getBatchNo(),

                lot.getProductionDate(), lot.getExpiryDate(), lot.getQuantity(),

                lot.getSlotId(), lot.getStatus()

        );

    }



    private PullOffTaskDto toPullOffDto(PullOffTask task) {
        // 开门柜无货道行 ⇒ totalHeadroomForSku 恒 0，照它禁用 RESTOCK 会给出假的「货道已满」
        // （后端 preparePullOffTaskPlan 对开门柜明确不设货道余量闸）。判据单源，别在这另立。
        boolean doorCabinet = deviceSlotService.isDoorCabinet(task.getDeviceId());
        int headroom = 0;
        if (!doorCabinet) {
            try {
                headroom = deviceSlotService.totalHeadroomForSku(task.getDeviceId(), task.getSkuId());
            } catch (Exception ignored) {
                headroom = 0;
            }
        }
        return new PullOffTaskDto(
                task.getTaskId(), task.getDeviceId(), task.getSkuId(), task.getLotId(),
                task.getBatchNo(), task.getQuantity(), task.getReason(), task.getStatus(),
                task.getCreatedAt(), Math.max(0, headroom), doorCabinet
        );
    }

    private ReplenishmentTask requireTaskForUpdate(Long taskId) {
        return taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        ApiMessages.REPLENISHMENT_TASK_NOT_FOUND));
    }

    static String replenishmentTaskLockKey(Long taskId) {
        return "replenishment:task:" + taskId;
    }

    static String replenishmentRouteLockKey(Long routeId) {
        return "replenishment:route:" + routeId;
    }

    private <T> T runWithRouteLock(Long routeId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(replenishmentRouteLockKey(routeId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "补货路线处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(replenishmentRouteLockKey(routeId));
        }
    }

    private <T> T runWithTaskLock(Long taskId, java.util.function.Supplier<T> action) {
        String lockKey = replenishmentTaskLockKey(taskId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "补货任务处理中，请稍后重试");
        }
        // 补货任务临界区含开门下发等待，可能超 60s 租约：心跳续租防锁过期双跑
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                distributedLockService.startHeartbeat(lockKey, 60);
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            // 接缝审查（第10轮）：与批次2 InventoryLot/Session 同口径——事务内延后到
            // afterCompletion 再停心跳+解锁；stopHeartbeat+unlock() 仅续租 60s，
            // 外层事务超 60s 时锁在提交前到期被第二笔接管。
            distributedLockService.unlockAfterTransaction(lockKey, heartbeat);
        }
    }

    /** updateById 忽略 null 列：改派清签到 4 列显式 wrapper 落库。 */
    private void clearReassignCheckInFields(Long taskId) {
        taskRepository.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<ReplenishmentTask>lambdaUpdate()
                        .eq(ReplenishmentTask::getTaskId, taskId)
                        .set(ReplenishmentTask::getCheckInAt, null)
                        .set(ReplenishmentTask::getCheckInLat, null)
                        .set(ReplenishmentTask::getCheckInLng, null)
                        .set(ReplenishmentTask::getLinesConfirmedAt, null)
                        .set(ReplenishmentTask::getStatus, STATUS_PENDING));
    }
}

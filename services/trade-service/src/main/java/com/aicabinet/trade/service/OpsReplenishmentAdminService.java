package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 运营补货 / 柜机库存货道 / 效期（含权限校验）；自原 OpsCommercialFacade 按域抽出。
 */
@Service
public class OpsReplenishmentAdminService {
    private static final String PERM_OPS_REPLENISHMENT_LIST = "ops:replenishment:list";
    private static final String PERM_OPS_REPLENISHMENT_EDIT = "ops:replenishment:edit";
    private static final String PERM_OPS_DEVICE_LIST = "ops:device:list";
    private static final String PERM_OPS_DEVICE_EDIT = "ops:device:edit";

    private final PermissionService permissionService;
    private final ReplenishmentService replenishmentService;
    private final InventoryOpsService inventoryOpsService;
    private final DeviceSlotService deviceSlotService;
    private final MerchantReplenishmentService merchantReplenishmentService;
    private final MerchantScopeService merchantScopeService;
    private final InventoryAdjustmentService inventoryAdjustmentService;
    private final InventoryLotService inventoryLotService;
    private final DeviceSkuInventoryMapper inventoryRepository;

    public OpsReplenishmentAdminService(PermissionService permissionService,
                                        ReplenishmentService replenishmentService,
                                        InventoryOpsService inventoryOpsService,
                                        DeviceSlotService deviceSlotService,
                                        MerchantReplenishmentService merchantReplenishmentService,
                                        MerchantScopeService merchantScopeService,
                                        InventoryAdjustmentService inventoryAdjustmentService,
                                        InventoryLotService inventoryLotService,
                                        DeviceSkuInventoryMapper inventoryRepository) {
        this.permissionService = permissionService;
        this.replenishmentService = replenishmentService;
        this.inventoryOpsService = inventoryOpsService;
        this.deviceSlotService = deviceSlotService;
        this.merchantReplenishmentService = merchantReplenishmentService;
        this.merchantScopeService = merchantScopeService;
        this.inventoryAdjustmentService = inventoryAdjustmentService;
        this.inventoryLotService = inventoryLotService;
        this.inventoryRepository = inventoryRepository;
    }

    public List<DeviceInventoryDto> listInventory(Long operatorId, String deviceId, boolean lowStockOnly) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        return replenishmentService.listInventory(
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId), lowStockOnly);
    }

    @Transactional
    public DeviceInventoryDto upsertInventory(Long operatorId, UpsertDeviceInventoryRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        // N-01 邻接（2026-11-17）：deviceId 在 body ⇒ OpsDeviceScopeInterceptor 看不见；
        // 台账直写改的是库存真值（影响短缺计算与后续出库），跨商户写等于改别人的账。
        // requireDeviceFilter 自带「空值跳过」，把「缺 deviceId ⇒ 400」的优先级留在下游校验里。
        merchantScopeService.requireDeviceFilter(operatorId, body.deviceId());
        if (body.deviceId() != null && !body.deviceId().isBlank()
                && body.skuId() != null && !body.skuId().isBlank()) {
            if (body.quantity() == null) {
                // 2026-12-23 边界防呆：未传 quantity ≠ 目标 0；只更新容量/阈值，不触发调库。
                DeviceSkuInventory current = inventoryRepository
                        .findById(new DeviceSkuInventoryId(body.deviceId(), body.skuId())).orElse(null);
                int currentQty = current != null
                        && inventoryLotService.hasLotForSku(body.deviceId(), body.skuId())
                        ? inventoryLotService.sellableQuantity(body.deviceId(), body.skuId())
                        : (current == null ? 0 : current.getQuantity());
                DeviceInventoryDto effective = new DeviceInventoryDto(
                        body.deviceId(), body.skuId(), currentQty, body.capacity(), body.lowThreshold(),
                        body.updatedAt(), current == null ? body.inventoryVersion() : current.getVersion(),
                        body.lastRestockQty(), body.skuName(), body.imageUrl(), body.unit());
                return replenishmentService.upsertInventory(operatorId, effective);
            }
            // m-1：与 AdminDashboardService 共用同一份「正向→盘盈单 / 负向→pullOff / 持平不动」口径
            // V600：运营库存编辑页无责任方字段，负向调库统一记 UNDETERMINED（待认定）
            InventoryAdjustmentService.ManualTargetResult target =
                    InventoryAdjustmentService.applyManualTargetQuantity(
                            body.deviceId(), body.skuId(), body.quantity(),
                            InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY, operatorId,
                            "REPL-INV-ADJ-", inventoryAdjustmentService, inventoryLotService, inventoryRepository,
                            InventoryAdjustmentService.PARTY_UNDETERMINED);
            if (target.pendingApproval() || target.quantityAfter() != target.quantityBefore()) {
                DeviceSkuInventory latest = target.inventory();
                // M-9：requestGains/pullOff 后已由统一入口回读最新行，取最新 version 保存元数据，
                // 不再拿前端旧 version 做 CAS（避免 409 连带回滚盘盈单）。
                long freshVersion = latest == null ? body.inventoryVersion() : latest.getVersion();
                DeviceInventoryDto saved = replenishmentService.upsertInventory(operatorId,
                        new DeviceInventoryDto(body.deviceId(), body.skuId(), target.quantityAfter(),
                                body.capacity(), body.lowThreshold(), body.updatedAt(), freshVersion,
                                body.lastRestockQty(), body.skuName(), body.imageUrl(), body.unit()));
                return new DeviceInventoryDto(saved.deviceId(), saved.skuId(), saved.quantity(),
                        saved.capacity(), saved.lowThreshold(), saved.updatedAt(), saved.inventoryVersion(),
                        saved.lastRestockQty(), saved.skuName(), saved.imageUrl(), saved.unit(),
                        target.pendingApproval(), target.pendingApprovalDocNo());
            }
        }
        return replenishmentService.upsertInventory(operatorId,
                body.toDeviceInventoryDto(body.quantity() == null ? 0 : body.quantity()));
    }

    public List<ReplenishmentRouteDto> listRoutes(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        return replenishmentService.listRoutes(merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    public PageResult<ReplenishmentRouteDto> listRoutesPage(
            Long operatorId, String deviceId, int page, int size) {
        return listRoutesPage(operatorId, deviceId, null, page, size);
    }

    public PageResult<ReplenishmentRouteDto> listRoutesPage(
            Long operatorId, String deviceId, String keyword, int page, int size) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        return replenishmentService.listRoutesPage(
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId), keyword, page, size);
    }

    public PageResult<ReplenishmentFulfillmentTaskDto> listFulfillmentTasksPage(
            Long operatorId, String deviceId, String status, String keyword,
            boolean unassignedOnly, int page, int size) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        return replenishmentService.listFulfillmentTasksPage(
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId), status, keyword,
                unassignedOnly, page, size);
    }

    public ReplenishmentOpsSummaryDto replenishmentSummary(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        // KPI pendingTaskCount 与履约列表 chip 同设备范围下推（全局 null 不限）。
        return replenishmentService.opsSummary(merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    public ReplenishmentRouteDto planRoute(Long operatorId, PlanRouteRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        // N-01 邻接（2026-11-17）：planRoute 的 deviceIds 在 body 里，且会为这些柜机建路线+任务。
        // 越权一台即整体拒绝，**不做静默裁剪**：悄悄去掉别人的柜机会让运营以为已派单。
        requireAllDeviceAccess(operatorId, body.deviceIds());
        return replenishmentService.planAndCreateRoute(operatorId, body);
    }

    public ReplenishmentRouteDto createRoute(Long operatorId, ReplenishmentRouteDto body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        if (body != null && body.tasks() != null) {
            requireAllDeviceAccess(operatorId,
                    body.tasks().stream().map(ReplenishmentTaskDto::deviceId).toList());
        }
        return replenishmentService.createRoute(operatorId, body);
    }

    /** 任务级入口数据范围闸：按任务所属柜机校验，不只靠权限码。 */
    private void requireTaskAccess(Long operatorId, Long taskId) {
        merchantScopeService.requireDeviceAccess(operatorId,
                replenishmentService.getTaskDto(taskId).deviceId());
    }

    public ReplenishmentTaskDto completeTask(Long operatorId, Long taskId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        requireTaskAccess(operatorId, taskId);
        return replenishmentService.completeTask(operatorId, taskId);
    }

    /** 批次1运营补救：转派卡死补货任务（数据范围下传服务层在锁内复核）。 */
    public ReplenishmentTaskDto reassignTask(Long operatorId, Long taskId, Long assigneeUserId,
                                             String reason) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        return replenishmentService.reassignTask(operatorId, taskId, assigneeUserId, reason,
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    public ReplenishmentTaskDto cancelEmptyTask(Long operatorId, Long taskId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        return replenishmentService.cancelEmptyTask(operatorId, taskId,
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    /** S-03：批量清理上线前遗留的「无出库单且未上架」开放任务（逐任务校验，部分失败不阻断）。 */
    public CancelReplenishmentTasksResult cancelNoOutboundTasks(Long operatorId, List<Long> taskIds) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        return replenishmentService.cancelNoOutboundEmptyTasks(operatorId, taskIds,
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    public ReplenishmentRouteDto cancelEmptyRoute(Long operatorId, Long routeId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        return replenishmentService.cancelEmptyRoute(operatorId, routeId,
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    public List<ReplenishmentTaskLineDto> submitTaskLines(Long operatorId, Long taskId,
                                                          SubmitReplenishmentLinesRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        requireTaskAccess(operatorId, taskId);
        return replenishmentService.submitTaskLines(operatorId, taskId, body);
    }

    public List<ReplenishmentTaskLineDto> listTaskLines(Long operatorId, Long taskId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        requireTaskAccess(operatorId, taskId);
        return replenishmentService.listTaskLines(taskId);
    }

    public List<DeviceSkuLotDto> listDeviceLots(Long operatorId, String deviceId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        return replenishmentService.listDeviceLots(deviceId);
    }

    public List<PullOffTaskDto> listExpiryAlerts(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        return replenishmentService.listOpenPullOffTasks(
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    public PageResult<PullOffTaskDto> listExpiryAlertsPage(Long operatorId, String deviceId, int page, int size) {
        return listExpiryAlertsPage(operatorId, deviceId, null, page, size);
    }

    public PageResult<PullOffTaskDto> listExpiryAlertsPage(Long operatorId, String deviceId, String keyword,
                                                           int page, int size) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        return replenishmentService.listOpenPullOffTasksPage(
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId), keyword, page, size);
    }

    public PullOffTaskDto ensureExpiryAlert(Long operatorId, String lotId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        // 中危22：此前只验权限不验数据范围，范围外运营可对任意柜批次建临期任务
        // 并改 lot 状态；下推范围集合到批次层在状态变更前校验 lot.deviceId。
        return replenishmentService.ensurePullOffFromLot(lotId,
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    public ReplenishmentRouteDto createTaskFromExpiry(Long operatorId, Long pullOffTaskId,
                                                     CreateFromExpiryRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        return replenishmentService.createTaskFromPullOff(operatorId, pullOffTaskId, body,
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }

    /**
     * 临期批量生成（B7）：数据范围集合（告警列表同口径 pushdown，null=全量可见）
     * 下传服务层，越权柜整柜逐条拒绝、不进生成，其余同柜合并。
     */
    public List<ReplenishmentService.BatchExpiryItemResult> createTasksFromExpiryBatch(
            Long operatorId, List<Long> taskIds, CreateFromExpiryRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        return replenishmentService.createTasksFromExpiryBatch(operatorId, taskIds, body,
                merchantScopeService.pushdownDeviceIds(operatorId, null));
    }


    /** CB-018 ①：补货建议一键生成补货任务（写操作，与计划补货同权限码）。 */
    public ReplenishmentRouteDto createTaskFromSuggestion(Long operatorId, String deviceId, Long assigneeUserId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        // N-01 邻接（2026-11-17）：deviceId 在 body ⇒ 拦截器看不见；此入口会为指定柜机
        // 生成路线+补货任务并指派给某个人（跨商户派单＝让别人的人去开别人的柜）。
        merchantScopeService.requireDeviceFilter(operatorId, deviceId);
        return replenishmentService.createTaskFromSuggestion(operatorId, deviceId, assigneeUserId);
    }

    /** 批量形态（route deviceIds / 组织柜机清单）：逐台过闸，越权一台即拒绝。 */
    private void requireAllDeviceAccess(Long operatorId, java.util.Collection<String> deviceIds) {
        if (deviceIds == null) {
            return;
        }
        for (String deviceId : deviceIds) {
            // 中危：批量清单里的空 deviceId 不得靠 requireDeviceFilter 空跳过放行——
            // 下游会建出无柜机任务/路线。空值明确 400（单值入口空参由下游必填校验兜底）。
            if (deviceId == null || deviceId.isBlank()) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "deviceId 必填");
            }
            merchantScopeService.requireDeviceAccess(operatorId, deviceId.trim());
        }
    }

    public List<ReplenishmentTaskDto> myReplenishmentTasks(Long userId) {
        permissionService.requireOperator(userId);
        return replenishmentService.myTasks(userId);
    }

    public List<ReplenishmentSuggestDto> replenishmentSuggest(Long operatorId, String deviceId) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_LIST);
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        return replenishmentService.suggestForDevice(deviceId);
    }

    public ReplenishmentTaskDto checkInTask(Long operatorId, Long taskId, ReplenishmentCheckInRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        requireTaskAccess(operatorId, taskId);
        return replenishmentService.checkInTask(operatorId, taskId, body);
    }

    public WriteOffDto writeOff(Long operatorId, WriteOffRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        return inventoryOpsService.writeOff(operatorId, body);
    }

    public DeviceInventoryDto stocktakeAdjust(Long operatorId, StocktakeAdjustRequest body) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPLENISHMENT_EDIT);
        var outcome = inventoryOpsService.stocktakeAdjust(operatorId, body);
        var inv = outcome.inventory();
        return new DeviceInventoryDto(
                inv.getId().getDeviceId(),
                inv.getId().getSkuId(),
                inv.getQuantity(),
                inv.getCapacity(),
                inv.getLowThreshold(),
                inv.getUpdatedAt(),
                inv.getVersion(),
                inv.getLastRestockQty(),
                null, null, null,
                outcome.pendingApproval(),
                outcome.pendingApprovalDocNo()
        );
    }

    public DeviceDetailDto deviceDetail(Long operatorId, String deviceId) {
        permissionService.requirePermission(operatorId, PERM_OPS_DEVICE_LIST);
        return deviceSlotService.getDeviceDetail(operatorId, deviceId);
    }

}

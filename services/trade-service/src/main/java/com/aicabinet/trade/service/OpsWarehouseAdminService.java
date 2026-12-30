package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 运营仓储 / 进出库 / 在途（含权限校验）；自原 OpsCommercialFacade 按域抽出。
 * <p>
 * {@code shipWarehouseOutbound} 仍触发补货行生成。
 */
@Service
public class OpsWarehouseAdminService {
    private static final String PERM_OPS_REPLENISHMENT_LIST = "ops:replenishment:list";
    private static final String PERM_OPS_REPLENISHMENT_EDIT = "ops:replenishment:edit";

    private final PermissionService permissionService;
    private final WarehouseService warehouseService;
    private final ReplenishmentService replenishmentService;
    private final InTransitService inTransitService;
    private final WarehouseMonthlyCloseService monthlyCloseService;
    private final MerchantScopeService merchantScopeService;
    private final WarehouseInboundApprovalService warehouseInboundApprovalService;

    public OpsWarehouseAdminService(PermissionService permissionService,
                                    WarehouseService warehouseService,
                                    ReplenishmentService replenishmentService,
                                    InTransitService inTransitService,
                                    WarehouseMonthlyCloseService monthlyCloseService,
                                    MerchantScopeService merchantScopeService,
                                    WarehouseInboundApprovalService warehouseInboundApprovalService) {
        this.permissionService = permissionService;
        this.warehouseService = warehouseService;
        this.replenishmentService = replenishmentService;
        this.inTransitService = inTransitService;
        this.monthlyCloseService = monthlyCloseService;
        this.merchantScopeService = merchantScopeService;
        this.warehouseInboundApprovalService = warehouseInboundApprovalService;
    }

    public List<WarehouseDto> listWarehouses(Long operatorId) {
        requireWarehouseRead(operatorId);
        return listWarehousesPage(operatorId, null, 0, 500).items();
    }

    public PageResult<WarehouseDto> listWarehousesPage(
            Long operatorId, String keyword, int page, int size) {
        requireWarehouseRead(operatorId);
        Collection<String> scope = pushdownWarehouseIds(operatorId);
        if (scope == null) {
            return warehouseService.listWarehousesPage(keyword, page, size);
        }
        // 审计 2026-12 §11 P2 #8：仓库档案列表对非全局账号做**仓库范围下推**。
        // 2026-12-06：改为 Mapper 层 IN 下推（check-inmemory-paging 门禁拦 subList
        // 内存分页；且「取前 500 再过滤」会让 total 在仓库数超限时失真——铁律 85）。
        return warehouseService.listWarehousesPage(keyword, page, size, scope);
    }

    public WarehouseDto upsertWarehouse(Long operatorId, String warehouseId, UpsertWarehouseRequest body) {
        requireWarehouseWrite(operatorId);
        // 审计 2026-12 §11 P2 #8：仓档案写也过范围闸——指定仓号必须落在数据范围内；
        // 新建仓（无仓号）是全局动作，仅 admin 可做（deny-by-default，同 MerchantScopeService 口径）。
        Collection<String> upsertScope = pushdownWarehouseIds(operatorId);
        if (upsertScope != null) {
            String wh = warehouseId == null ? "" : warehouseId.trim();
            if (wh.isEmpty() || !upsertScope.contains(wh)) {
                throw forbidden();
            }
        }
        // operatorId 继续下传：负责人变更要落 admin_audit_log 的前后值（CB-070 第 4 点），
        // 旧写法在这里把操作人丢了 ⇒ 审计连「谁改的」都答不了。
        return warehouseService.upsertWarehouse(
                operatorId,
                warehouseId,
                body.warehouseName(),
                body.address(),
                body.status(),
                body.resolvedManagerUserIds(),
                body.operationMode(),
                body.merchantId(),
                body.lineLeaderUserId());
    }

    public List<WarehouseInventoryDto> warehouseInventory(Long operatorId, String warehouseId) {
        requireWarehouseRead(operatorId);
        requireWarehouseInScope(operatorId, warehouseId);
        return warehouseService.listInventory(warehouseId);
    }

    public PageResult<WarehouseInventoryDto> warehouseInventoryPage(
            Long operatorId, String warehouseId, String keyword, int page, int size) {
        requireWarehouseRead(operatorId);
        requireWarehouseInScope(operatorId, warehouseId);
        return warehouseService.listInventoryPage(warehouseId, keyword, page, size);
    }

    /**
     * V320 仓库侧近效期预警（缺口 #6）。
     *
     * <p>🔴 走 {@code requireWarehouseRead} —— 与既有 {@code warehouseInventoryPage}
     * 保持同一套权限口径。
     */
    public PageResult<WarehouseExpiryAlertDto> warehouseExpiryAlertsPage(
            Long operatorId, String warehouseId, Integer daysAhead, int page, int size) {
        return warehouseExpiryAlertsPage(operatorId, warehouseId, null, daysAhead, page, size);
    }

    public PageResult<WarehouseExpiryAlertDto> warehouseExpiryAlertsPage(
            Long operatorId, String warehouseId, String keyword, Integer daysAhead, int page, int size) {
        requireWarehouseRead(operatorId);
        // 空白仓 = 范围内全部仓（下推集合），指名仓仍须在范围内；此前空白对范围账号直接 403，
        // 页面默认「全部仓库」一进来就失败。keyword 只在范围内收窄，不放宽范围。
        if (warehouseId != null && !warehouseId.isBlank()) {
            requireWarehouseInScope(operatorId, warehouseId);
            return warehouseService.listExpiryAlertsPage(warehouseId, null, keyword, daysAhead, page, size);
        }
        return warehouseService.listExpiryAlertsPage(
                null, pushdownWarehouseIds(operatorId), keyword, daysAhead, page, size);
    }

    public List<WarehouseMovementDto> warehouseMovements(Long operatorId, String warehouseId) {
        requireWarehouseRead(operatorId);
        requireWarehouseInScope(operatorId, warehouseId);
        return warehouseService.listMovements(warehouseId);
    }

    public PageResult<WarehouseMovementDto> warehouseMovementsPage(
            Long operatorId, String warehouseId, String keyword, int page, int size) {
        requireWarehouseRead(operatorId);
        requireWarehouseInScope(operatorId, warehouseId);
        return warehouseService.listMovementsPage(warehouseId, keyword, page, size);
    }

    public WarehouseMonthlyCloseDto warehouseMonthlyClose(Long operatorId, String warehouseId, String yearMonth) {
        requireWarehouseRead(operatorId);
        requireWarehouseInScope(operatorId, warehouseId);
        return monthlyCloseService.closeSheet(warehouseId, yearMonth);
    }

    /** 月结「上柜」列的柜机下钻明细；读权限与月结表同档。 */
    public List<WarehouseMonthlyCloseRestockLineDto> warehouseMonthlyCloseRestockDetail(
            Long operatorId, String warehouseId, String yearMonth) {
        requireWarehouseRead(operatorId);
        requireWarehouseInScope(operatorId, warehouseId);
        return monthlyCloseService.restockDetail(warehouseId, yearMonth);
    }

    /** 其他入库：提交后只生成待审批单，审批通过才落库存（2026-12-23）。 */
    public WarehouseInboundApprovalDto warehouseInbound(Long operatorId, WarehouseInboundRequest body) {
        requireWarehouseWrite(operatorId);
        // 审计 2026-12 §11 P2 #8：入库是写动作，请求体里的仓号也必须过范围闸
        // （N-06 同款理由：body 带仓号 ⇒ 拦截器看不见，服务入口是唯一可钉的地方）。
        requireWarehouseInScope(operatorId, body.warehouseId());
        return warehouseInboundApprovalService.submitManualInbound(operatorId, body);
    }

    /** 入库到货位：提交后只生成待审批单，审批通过才落货位/总仓库存（2026-12-23）。 */
    public WarehouseInboundApprovalDto binInbound(Long operatorId, BinInboundRequest body) {
        permissionService.requirePermission(operatorId, "ops:warehouse:edit");
        requireWarehouseInScope(operatorId, body.warehouseId());
        return warehouseInboundApprovalService.submitBinInbound(operatorId, body);
    }

    /** 入库调整单列表：读权限 + 仓范围下推；指名仓号须在范围内（越权 403）。 */
    public PageResult<WarehouseInboundApprovalDto> listWarehouseInboundAdjustments(
            Long operatorId, String warehouseId, String status, String kind,
            String keyword, int page, int size) {
        requireWarehouseRead(operatorId);
        String wh = warehouseId == null ? "" : warehouseId.trim();
        if (!wh.isEmpty()) {
            requireWarehouseInScope(operatorId, wh);
        }
        return warehouseInboundApprovalService.listPage(
                pushdownWarehouseIds(operatorId), wh.isEmpty() ? null : wh,
                status, kind, keyword, page, size);
    }

    /** 入库审批前只读明细（盲批闭合）：权限与范围闸同 review。 */
    public WarehouseInboundApprovalDetailDto warehouseInboundApprovalDetail(
            Long operatorId, String docNo) {
        permissionService.requireAnyPermission(operatorId, "ops:warehouse:edit", "ops:approval:list");
        requireWarehouseInScope(operatorId, warehouseInboundApprovalService.warehouseIdOf(docNo));
        return warehouseInboundApprovalService.detail(docNo);
    }

    /** 仓库手工入库审批：通过后落库存、驳回不改库存；范围闸先按单据归属仓判定。 */
    public WarehouseInboundApprovalDto reviewWarehouseInboundAdjustment(
            Long operatorId, String docNo, boolean approve, String remark) {
        return reviewWarehouseInboundAdjustment(operatorId, docNo, approve, remark, false);
    }

    /** selfReviewConfirmed 透传入库审批自审确认通道，权限/范围闸同单条 review。 */
    public WarehouseInboundApprovalDto reviewWarehouseInboundAdjustment(
            Long operatorId, String docNo, boolean approve, String remark,
            boolean selfReviewConfirmed) {
        // 默认审批节点挂 ops:approval:list（V591）：提交权限与审批权限分离，任一可审批
        permissionService.requireAnyPermission(operatorId, "ops:warehouse:edit", "ops:approval:list");
        requireWarehouseInScope(operatorId, warehouseInboundApprovalService.warehouseIdOf(docNo));
        return warehouseInboundApprovalService.review(operatorId, docNo, approve, remark,
                selfReviewConfirmed);
    }

    public List<WarehouseOutboundDto> listWarehouseOutbounds(Long operatorId) {
        requireWarehouseRead(operatorId);
        List<WarehouseOutboundDto> all = warehouseService.listOutbounds();
        // 审计 2026-12 §11 P2 #8：跨仓全量列表对范围账号按仓过滤（内存过滤，同 listWarehousesPage 的理由）。
        Collection<String> scope = pushdownWarehouseIds(operatorId);
        if (scope == null) {
            return all;
        }
        return all.stream()
                .filter(o -> o.warehouseId() != null && scope.contains(o.warehouseId().trim()))
                .toList();
    }

    public PageResult<WarehouseOutboundDto> listWarehouseOutboundsPage(
            Long operatorId, String keyword, String warehouseId, int page, int size) {
        return listWarehouseOutboundsPage(operatorId, keyword, warehouseId, null, page, size);
    }

    /** D28-B5：status 可选，出库状态筛选走服务端。 */
    public PageResult<WarehouseOutboundDto> listWarehouseOutboundsPage(
            Long operatorId, String keyword, String warehouseId, String status, int page, int size) {
        requireWarehouseRead(operatorId);
        // 审计 2026-12 §11 P2 #8：出库单列表按仓号过范围闸。非全局账号必须指名范围内仓号
        // （下游 WarehouseService.listOutboundsPage 不支持仓号集合谓词，本轮不改它，
        // 空仓号 = 跨仓全量，对范围账号直接 403，不给「全平台出库单」的横向遍历面）。
        requireWarehouseInScope(operatorId, warehouseId);
        return warehouseService.listOutboundsPage(keyword, warehouseId, status, page, size);
    }

    public WarehouseOutboundDto getWarehouseOutbound(Long operatorId, Long outboundId) {
        requireWarehouseRead(operatorId);
        WarehouseOutboundDto outbound = warehouseService.getOutbound(outboundId);
        requireWarehouseInScope(operatorId, outbound.warehouseId());
        return outbound;
    }

    public WarehouseOutboundDto pickWarehouseOutbound(Long operatorId, Long outboundId) {
        requireWarehouseWrite(operatorId);
        requireOutboundInScope(operatorId, outboundId);
        return warehouseService.markPicked(outboundId);
    }

    public WarehouseOutboundDto shipWarehouseOutbound(Long operatorId, Long outboundId) {
        requireWarehouseWrite(operatorId);
        requireOutboundInScope(operatorId, outboundId);
        WarehouseOutboundDto result = warehouseService.shipOutbound(operatorId, outboundId);
        replenishmentService.generateLinesFromOutbound(outboundId);
        return result;
    }

    public WarehouseOutboundDto cancelUnreceivedWarehouseOutbound(Long operatorId, Long outboundId) {
        requireWarehouseWrite(operatorId);
        requireOutboundInScope(operatorId, outboundId);
        return warehouseService.cancelUnreceivedOutbound(outboundId, operatorId);
    }

    public WarehouseStaleCleanupResultDto cleanupStaleWarehouseOutbounds(Long operatorId) {
        requireWarehouseWrite(operatorId);
        // 审计 2026-12 §11 P2 #8：滞留出库单清理是跨仓全局动作，仅 admin 可做。
        if (pushdownWarehouseIds(operatorId) != null) {
            throw forbidden();
        }
        return warehouseService.cleanupStaleOutbounds(operatorId);
    }

    public List<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransit(Long operatorId, String deviceId) {
        requireWarehouseRead(operatorId);
        return inTransitService.listInTransit(
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId));
    }

    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            Long operatorId, String deviceId, int page, int size) {
        return listInTransitPage(operatorId, deviceId, false, page, size);
    }

    /** D28-B5：overdueOnly 可选，超时筛选走服务端（口径 24h，见 InTransitService）。 */
    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            Long operatorId, String deviceId, boolean overdueOnly, int page, int size) {
        return listInTransitPage(operatorId, deviceId, overdueOnly, null, page, size);
    }

    /** outboundId 下钻版（工作台在途超时告警行带 outboundId）。 */
    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            Long operatorId, String deviceId, boolean overdueOnly, Long outboundId,
            int page, int size) {
        return listInTransitPage(operatorId, deviceId, overdueOnly, outboundId, null, page, size);
    }

    public PageResult<com.aicabinet.common.dto.WarehouseInTransitDto> listInTransitPage(
            Long operatorId, String deviceId, boolean overdueOnly, Long outboundId,
            String keyword, int page, int size) {
        requireWarehouseRead(operatorId);
        return inTransitService.listInTransitPage(
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId), overdueOnly,
                outboundId, keyword, page, size);
    }

    private void requireWarehouseRead(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, "ops:warehouse:list", PERM_OPS_REPLENISHMENT_LIST);
    }

    private void requireWarehouseWrite(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, "ops:warehouse:edit", "ops:warehouse:import", PERM_OPS_REPLENISHMENT_EDIT);
    }

    /**
     * 审计 2026-12 §11 P2 #8（成因）：仓库域此前只有权限判定（requireWarehouseRead/Write），
     * 无商户/仓库数据范围下推——有仓库权限的非 admin 账号能读/动**全平台所有仓**的库存、
     * 流水与月结。补货域 C43/C44 已确立 {@code pushdownDeviceIds} 范式，本域照同一范式收口。
     *
     * <p>范围判据：仓表（warehouse）无 merchant_id，经 {@code device_info.home_warehouse_id}
     * 反推——账号可见设备（商户范围 ∩ 货柜范围，即 {@link MerchantScopeService#allowedDevices}）
     * 名下出现过的仓号集合。这与 {@code WarehouseService.validateWarehouseManagerCandidate}
     * 的「仓↔商户」关联口径一致，不引入第二套映射。
     *
     * <p>契约与 {@code pushdownDeviceIds} 一致：{@code null} = admin 全局不限；
     * 空集 = 零范围（deny-by-default，什么都不给看）；非空 = 限定仓集合。
     *
     * <p>🔴 不物化「不限」为全量仓号集合：新仓不会隐身，也省几千占位符（同 pushdownDeviceIds 的理由）。
     *
     * <p>2026-12-12：对月结单列表开放（同源判据唯一真源）——域受限账号的「全部仓库」= 我管的全部仓库
     * （范围下推），不是全平台；指名仓号仍必须在范围内。
     */
    public Collection<String> pushdownWarehouseIds(Long operatorId) {
        if (merchantScopeService.isGlobalScope(operatorId)) {
            return null;
        }
        return merchantScopeService.allowedDevices(operatorId).stream()
                .map(DeviceInfo::getHomeWarehouseId)
                .filter(w -> w != null && !w.isBlank())
                .map(String::trim)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * 指名仓号的读/写必须落在数据范围内：范围外或未指名（空白仓号会走
     * {@code WarehouseService.resolveWarehouseId} 的默认仓回退，回退到哪个仓无法预判）
     * 一律 403 fail-closed，不静默裁剪——空结果是「这仓没数据」，403 是「这仓不归你」。
     *
     * <p>公开给 Controller 复用：月结单端点（{@code /warehouse/close-sheets/**}）不经过本服务，
     * 先按 closeId 取归属仓号再过这一道闸，不另写第二套范围逻辑。
     */
    public void requireWarehouseInScope(Long operatorId, String warehouseId) {
        Collection<String> scope = pushdownWarehouseIds(operatorId);
        if (scope == null) {
            return;
        }
        String wh = warehouseId == null ? "" : warehouseId.trim();
        if (wh.isEmpty() || !scope.contains(wh)) {
            throw forbidden();
        }
    }

    /** 出库单按单号定位的读/写：先取单据归属仓，再过范围闸（越权即 403，不泄露单据内容）。 */
    private void requireOutboundInScope(Long operatorId, Long outboundId) {
        WarehouseOutboundDto outbound = warehouseService.getOutbound(outboundId);
        requireWarehouseInScope(operatorId, outbound.warehouseId());
    }

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
    }
}

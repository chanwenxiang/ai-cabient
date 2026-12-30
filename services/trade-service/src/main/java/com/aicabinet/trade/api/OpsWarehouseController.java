package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.OpsWarehouseAdminService;
import com.aicabinet.trade.service.OpsCsvExportService;
import com.aicabinet.trade.service.WarehouseBinService;
import com.aicabinet.trade.service.WarehouseMonthlyCloseSheetService;
import com.aicabinet.trade.service.WarehouseStocktakeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 仓库盘点 / 货位 / 进出库 / 在途（从 {@link OpsCommercialController} 按域抽出；URL 不变）。
 * <p>
 * 主数据与出库编排经 {@link OpsWarehouseAdminService}（ship 会触发补货行生成）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsWarehouseController {

    private static final String BIZ_STOCKTAKE = "WAREHOUSE_STOCKTAKE";
    private static final String BIZ_WAREHOUSE_BIN = "WAREHOUSE_BIN";
    private static final String BIZ_WAREHOUSE = "WAREHOUSE";
    private static final String BIZ_WAREHOUSE_OUTBOUND = "WAREHOUSE_OUTBOUND";
    private static final String BIZ_WAREHOUSE_CLOSE_SHEET = "WAREHOUSE_CLOSE_SHEET";

    private final WarehouseStocktakeService warehouseStocktakeService;
    private final WarehouseBinService warehouseBinService;
    private final OpsCsvExportService csvExportService;
    private final OpsWarehouseAdminService warehouseAdminService;
    private final WarehouseMonthlyCloseSheetService monthlyCloseSheetService;
    private final AdminAuditService auditService;

    /** 任务A统一展示回填（可选注入：不改构造器签名，手工构造的单测走占位名兜底）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public OpsWarehouseController(WarehouseStocktakeService warehouseStocktakeService,
                                  WarehouseBinService warehouseBinService,
                                  OpsCsvExportService csvExportService,
                                  OpsWarehouseAdminService warehouseAdminService,
                                  WarehouseMonthlyCloseSheetService monthlyCloseSheetService,
                                  AdminAuditService auditService) {
        this.warehouseStocktakeService = warehouseStocktakeService;
        this.warehouseBinService = warehouseBinService;
        this.csvExportService = csvExportService;
        this.warehouseAdminService = warehouseAdminService;
        this.monthlyCloseSheetService = monthlyCloseSheetService;
        this.auditService = auditService;
    }

    // --- 整仓盘点 ---
    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/stocktakes")
    public ApiResponse<PageResult<StocktakeDto>> stocktakes(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(warehouseStocktakeService.listPage(
                operatorId(request), status, warehouseId, q, page, size));
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/stocktakes")
    public ApiResponse<StocktakeDto> createStocktake(
            HttpServletRequest request,
            @Valid @RequestBody CreateStocktakeRequest body) {
        Long operatorId = operatorId(request);
        StocktakeDto created = warehouseStocktakeService.create(operatorId, body);
        auditService.appendLog(operatorId, "STOCKTAKE_CREATE", BIZ_STOCKTAKE,
                String.valueOf(created == null ? null : created.stocktakeId()), "仓库=" + (created == null ? "无返回" : created.warehouseId()));
        return ApiResponse.ok(created);
    }

    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/stocktakes/{stocktakeId}")
    public ApiResponse<StocktakeDto> stocktakeDetail(
            HttpServletRequest request,
            @PathVariable Long stocktakeId) {
        return ApiResponse.ok(warehouseStocktakeService.get(operatorId(request), stocktakeId));
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PutMapping("/warehouse/stocktakes/{stocktakeId}/lines/{lineId}")
    public ApiResponse<StocktakeLineDto> updateStocktakeLine(
            HttpServletRequest request,
            @PathVariable Long stocktakeId,
            @PathVariable Long lineId,
            @Valid @RequestBody UpdateStocktakeLineRequest body) {
        Long operatorId = operatorId(request);
        StocktakeLineDto updated = warehouseStocktakeService.updateLine(
                operatorId, stocktakeId, lineId, body);
        auditService.appendLog(operatorId, "STOCKTAKE_LINE_UPDATE", BIZ_STOCKTAKE,
                String.valueOf(stocktakeId), "行=" + lineId);
        return ApiResponse.ok(updated);
    }

    /** 盘盈加行：账外实物补录（零库存仓盘盈入口，见 WarehouseStocktakeService）。 */
    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/stocktakes/{stocktakeId}/surplus-lines")
    public ApiResponse<StocktakeLineDto> addStocktakeSurplusLine(
            HttpServletRequest request,
            @PathVariable Long stocktakeId,
            @RequestBody WarehouseStocktakeService.SurplusLineRequest body) {
        Long operatorId = operatorId(request);
        StocktakeLineDto added = warehouseStocktakeService.addSurplusLine(
                operatorId, stocktakeId, body);
        auditService.appendLog(operatorId, "STOCKTAKE_SURPLUS_LINE_ADD", BIZ_STOCKTAKE,
                String.valueOf(stocktakeId),
                "行=" + (added == null ? "无返回" : added.lineId()));
        return ApiResponse.ok(added);
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/stocktakes/{stocktakeId}/complete")
    public ApiResponse<StocktakeDto> completeStocktake(
            HttpServletRequest request,
            @PathVariable Long stocktakeId) {
        Long operatorId = operatorId(request);
        StocktakeDto done = warehouseStocktakeService.complete(operatorId, stocktakeId);
        auditService.appendLog(operatorId, "STOCKTAKE_COMPLETE", BIZ_STOCKTAKE,
                String.valueOf(stocktakeId), "状态=" + (done == null ? "无返回" : done.status()));
        return ApiResponse.ok(done);
    }

    @RequiresPermissions("ops:warehouse:edit")
    /** P2-6：完成并过账（全行实盘校验 + 差异全量过账，一个动作）。 */
    @PostMapping("/warehouse/stocktakes/{stocktakeId}/complete-and-adjust")
    public ApiResponse<StocktakeDto> completeAndAdjustStocktake(
            HttpServletRequest request, @PathVariable("stocktakeId") Long stocktakeId) {
        Long operatorId = operatorId(request);
        StocktakeDto done = warehouseStocktakeService.completeAndAdjust(operatorId, stocktakeId);
        auditService.appendLog(operatorId, "STOCKTAKE_COMPLETE_AND_ADJUST", BIZ_STOCKTAKE,
                String.valueOf(stocktakeId), "完成并过账（差异全量过账）");
        return ApiResponse.ok(done);
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/stocktakes/{stocktakeId}/adjust")
    public ApiResponse<StocktakeDto> adjustStocktake(
            HttpServletRequest request,
            @PathVariable Long stocktakeId,
            @RequestBody(required = false) AdjustStocktakeRequest body) {
        Long operatorId = operatorId(request);
        StocktakeDto adjusted = warehouseStocktakeService.adjust(operatorId, stocktakeId, body);
        auditService.appendLog(operatorId, "STOCKTAKE_ADJUST", BIZ_STOCKTAKE,
                String.valueOf(stocktakeId), "差异过账");
        return ApiResponse.ok(adjusted);
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/stocktakes/{stocktakeId}/cancel")
    public ApiResponse<StocktakeDto> cancelStocktake(
            HttpServletRequest request,
            @PathVariable Long stocktakeId) {
        Long operatorId = operatorId(request);
        StocktakeDto cancelled = warehouseStocktakeService.cancel(operatorId, stocktakeId);
        auditService.appendLog(operatorId, "STOCKTAKE_CANCEL", BIZ_STOCKTAKE,
                String.valueOf(stocktakeId), "状态=" + (cancelled == null ? "无返回" : cancelled.status()));
        return ApiResponse.ok(cancelled);
    }

    // --- 货位管理 ---
    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/bins")
    public ApiResponse<List<WarehouseBinDto>> bins(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId) {
        return ApiResponse.ok(warehouseBinService.listBins(operatorId(request), warehouseId));
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PutMapping("/warehouse/bins")
    public ApiResponse<WarehouseBinDto> upsertBin(
            HttpServletRequest request,
            @Valid @RequestBody UpsertWarehouseBinRequest body) {
        Long operatorId = operatorId(request);
        WarehouseBinDto saved = warehouseBinService.upsertBin(operatorId, body);
        auditService.appendLog(operatorId, "WAREHOUSE_BIN_UPSERT", BIZ_WAREHOUSE_BIN,
                String.valueOf(saved == null ? null : saved.binId()), "仓库=" + (saved == null ? "无返回" : saved.warehouseId()) + " 货位=" + (saved == null ? "无返回" : saved.binCode()));
        return ApiResponse.ok(saved);
    }

    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/bins/stock")
    public ApiResponse<PageResult<DisplayEnrichedDtos.WarehouseBinStockEnriched>> binStock(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) Long binId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichBinStock(warehouseBinService.listBinStockPage(
                operatorId(request), warehouseId, binId, q, page, size))); 
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/bins/stock/inbound")
    public ApiResponse<WarehouseInboundApprovalDto> binInbound(
            HttpServletRequest request,
            @Valid @RequestBody BinInboundRequest body) {
        Long operatorId = operatorId(request);
        WarehouseInboundApprovalDto created = warehouseAdminService.binInbound(operatorId, body);
        auditService.appendLog(operatorId, "WAREHOUSE_BIN_INBOUND", BIZ_WAREHOUSE_BIN,
                body.binCode(), "提交审批 单号=" + created.docNo() + " SKU=" + body.skuId()
                        + " 批次=" + body.batchNo() + " 数量=" + body.quantity());
        return ApiResponse.ok(created);
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/bins/stock/move")
    public ApiResponse<Void> binMove(
            HttpServletRequest request,
            @Valid @RequestBody BinMoveRequest body) {
        Long operatorId = operatorId(request);
        warehouseBinService.moveBetweenBins(operatorId, body);
        auditService.appendLog(operatorId, "WAREHOUSE_BIN_MOVE", BIZ_WAREHOUSE_BIN,
                String.valueOf(body.fromBinId()) + "->" + body.toBinId(),
                "SKU=" + body.skuId() + " 批次=" + body.batchNo() + " 数量=" + body.quantity());
        return ApiResponse.ok(null);
    }


    // --- 仓库主数据 / 进出库 / 在途 ---
    // 采购建单/打印采购单要选/显示仓库名，采购角色此前必 403 只能显示仓库编号
    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list", "ops:procurement:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/list")
    public ApiResponse<PageResult<WarehouseDto>> warehouses(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(warehouseAdminService.listWarehousesPage(operatorId(request), q, page, size));
    }

    @RequiresPermissions(value = {"ops:warehouse:export", "ops:warehouse:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/warehouse/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportWarehouse(
            HttpServletRequest request,
            @RequestParam(name = "tab", defaultValue = "warehouses") String tab,
            @RequestParam(name = "warehouseId", required = false) String warehouseId,
            @RequestParam(name = "status", required = false) String status) {
        byte[] csv = csvExportService.exportWarehouseCsv(operatorId(request), tab, warehouseId, status);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"warehouse-" + tab + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:warehouse:import", "ops:replenishment:edit"}, logical = RequiresPermissions.Logical.OR)
    @PutMapping("/warehouse/{warehouseId}")
    public ApiResponse<WarehouseDto> upsertWarehouse(
            HttpServletRequest request,
            @PathVariable String warehouseId,
            @Valid @RequestBody UpsertWarehouseRequest body) {
        Long operatorId = operatorId(request);
        WarehouseDto saved = warehouseAdminService.upsertWarehouse(operatorId, warehouseId, body);
        auditService.appendLog(operatorId, "WAREHOUSE_UPSERT", BIZ_WAREHOUSE,
                warehouseId, "名称=" + (saved == null ? "无返回" : saved.warehouseName()));
        return ApiResponse.ok(saved);
    }

    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/inventory")
    public ApiResponse<PageResult<DisplayEnrichedDtos.WarehouseInventoryEnriched>> warehouseInventory(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichWarehouseInventory(warehouseAdminService.warehouseInventoryPage(operatorId(request), warehouseId, q, page, size)));
    }

    /**
     * V320 仓库侧近效期预警（缺口 #6）。
     *
     * <p>🔴 系统原有的 {@code expiryAlerts} 走 {@code PullOffTask}，只覆盖**设备侧**。
     * 仓库侧此前完全没有 ⇒ 仓库里的货到期了没人知道。
     *
     * <p>含**已过期**批次（{@code daysRemaining} 为负），否则过期那批永远查不出来。
     */
    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/expiry-alerts")
    public ApiResponse<PageResult<DisplayEnrichedDtos.WarehouseExpiryEnriched>> warehouseExpiryAlerts(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(name = "daysAhead", required = false) Integer daysAhead,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichWarehouseExpiry(warehouseAdminService.warehouseExpiryAlertsPage(
                operatorId(request), warehouseId, q, daysAhead, page, size))); 
    }

    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/movements")
    public ApiResponse<PageResult<DisplayEnrichedDtos.WarehouseMovementEnriched>> warehouseMovements(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichMovements(warehouseAdminService.warehouseMovementsPage(operatorId(request), warehouseId, q, page, size)));
    }

    /** 分仓月结一张表：应有/实盘/上柜件数，与结算 GMV 分开。 */
    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/monthly-close")
    public ApiResponse<WarehouseMonthlyCloseDto> warehouseMonthlyClose(
            HttpServletRequest request,
            @RequestParam String warehouseId,
            @RequestParam(required = false) String yearMonth) {
        return ApiResponse.ok(warehouseAdminService.warehouseMonthlyClose(
                operatorId(request), warehouseId, yearMonth));
    }

    /** 月结「上柜」列下钻：这一列的件数分别装进了哪台柜、出自哪张出库单。 */
    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/monthly-close/restock-detail")
    public ApiResponse<List<WarehouseMonthlyCloseRestockLineDto>> warehouseMonthlyCloseRestockDetail(
            HttpServletRequest request,
            @RequestParam String warehouseId,
            @RequestParam(required = false) String yearMonth) {
        return ApiResponse.ok(warehouseAdminService.warehouseMonthlyCloseRestockDetail(
                operatorId(request), warehouseId, yearMonth));
    }

    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:warehouse:import", "ops:replenishment:edit"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/warehouse/inbound")
    public ApiResponse<WarehouseInboundApprovalDto> warehouseInbound(
            HttpServletRequest request,
            @Valid @RequestBody WarehouseInboundRequest body) {
        Long operatorId = operatorId(request);
        WarehouseInboundApprovalDto created = warehouseAdminService.warehouseInbound(operatorId, body);
        auditService.appendLog(operatorId, "WAREHOUSE_INBOUND", BIZ_WAREHOUSE,
                created.docNo(), "提交审批 仓库=" + created.warehouseId() + " " + created.summary());
        return ApiResponse.ok(created);
    }

    /** 入库调整单列表（历史单据查询；此前只有详情/审批无列表）。 */
    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/inbound-adjustments")
    public ApiResponse<PageResult<WarehouseInboundApprovalDto>> warehouseInboundAdjustments(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String kind,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(warehouseAdminService.listWarehouseInboundAdjustments(
                operatorId(request), warehouseId, status, kind, q, page, size));
    }

    /** 入库审批前只读明细（盲批闭合）：前端拉不到明细则取消审批。 */
    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/inbound-adjustments/{docNo}")
    public ApiResponse<WarehouseInboundApprovalDetailDto> warehouseInboundAdjustmentDetail(
            HttpServletRequest request,
            @PathVariable String docNo) {
        return ApiResponse.ok(warehouseAdminService.warehouseInboundApprovalDetail(
                operatorId(request), docNo));
    }

    /** 仓库手工入库审批（其他入库 / 入库到货位）：通过后按提交快照落库存，驳回不改库存。 */
    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @PostMapping("/warehouse/inbound-adjustments/{docNo}/review")
    public ApiResponse<WarehouseInboundApprovalDto> reviewWarehouseInboundAdjustment(
            HttpServletRequest request,
            @PathVariable String docNo,
            @RequestBody ReviewInventoryAdjustmentRequest body) {
        if (body == null || body.approve() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "approve 必填");
        }
        return ApiResponse.ok(warehouseAdminService.reviewWarehouseInboundAdjustment(
                operatorId(request), docNo, body.approve(), body.effectiveRemark(),
                Boolean.TRUE.equals(body.selfReviewConfirmed())));
    }

    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/outbounds")
    public ApiResponse<PageResult<DisplayEnrichedDtos.WarehouseOutboundEnriched>> warehouseOutbounds(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "warehouseId", required = false) String warehouseId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichOutbounds(warehouseAdminService.listWarehouseOutboundsPage(
                operatorId(request), q, warehouseId, status, page, size)));
    }

    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/outbounds/{outboundId}")
    public ApiResponse<DisplayEnrichedDtos.WarehouseOutboundEnriched> warehouseOutbound(
            HttpServletRequest request,
            @PathVariable Long outboundId) {
        return ApiResponse.ok(display().enrichOutbound(warehouseAdminService.getWarehouseOutbound(operatorId(request), outboundId)));
    }

    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:warehouse:import", "ops:replenishment:edit"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/warehouse/outbounds/{outboundId}/pick")
    public ApiResponse<DisplayEnrichedDtos.WarehouseOutboundEnriched> pickOutbound(
            HttpServletRequest request,
            @PathVariable Long outboundId) {
        Long operatorId = operatorId(request);
        WarehouseOutboundDto picked = warehouseAdminService.pickWarehouseOutbound(operatorId, outboundId);
        auditService.appendLog(operatorId, "WAREHOUSE_OUTBOUND_PICK", BIZ_WAREHOUSE_OUTBOUND,
                String.valueOf(outboundId), "状态=" + (picked == null ? "无返回" : picked.status()));
        return ApiResponse.ok(display().enrichOutbound(picked));
    }

    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:warehouse:import", "ops:replenishment:edit"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/warehouse/outbounds/{outboundId}/ship")
    public ApiResponse<DisplayEnrichedDtos.WarehouseOutboundEnriched> shipOutbound(
            HttpServletRequest request,
            @PathVariable Long outboundId) {
        Long operatorId = operatorId(request);
        WarehouseOutboundDto shipped = warehouseAdminService.shipWarehouseOutbound(operatorId, outboundId);
        auditService.appendLog(operatorId, "WAREHOUSE_OUTBOUND_SHIP", BIZ_WAREHOUSE_OUTBOUND,
                String.valueOf(outboundId), "状态=" + (shipped == null ? "无返回" : shipped.status()));
        return ApiResponse.ok(display().enrichOutbound(shipped));
    }

    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:warehouse:import", "ops:replenishment:edit"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/warehouse/outbounds/{outboundId}/cancel-unreceived")
    public ApiResponse<DisplayEnrichedDtos.WarehouseOutboundEnriched> cancelUnreceivedOutbound(
            HttpServletRequest request,
            @PathVariable Long outboundId) {
        Long operatorId = operatorId(request);
        WarehouseOutboundDto cancelled = warehouseAdminService.cancelUnreceivedWarehouseOutbound(operatorId, outboundId);
        auditService.appendLog(operatorId, "WAREHOUSE_OUTBOUND_CANCEL_UNRECEIVED", BIZ_WAREHOUSE_OUTBOUND,
                String.valueOf(outboundId), "状态=" + (cancelled == null ? "无返回" : cancelled.status()));
        return ApiResponse.ok(display().enrichOutbound(cancelled));
    }

    /** 一键清理空草稿 / 终态路线未发运草稿 / 终态路线未签收且无已完成任务的 SHIPPED（安全 cancel-unreceived，不硬删）。 */
    @RequiresPermissions(value = {"ops:warehouse:edit", "ops:warehouse:import", "ops:replenishment:edit"}, logical = RequiresPermissions.Logical.OR)
    @PostMapping("/warehouse/outbounds/cleanup-stale")
    public ApiResponse<WarehouseStaleCleanupResultDto> cleanupStaleOutbounds(HttpServletRequest request) {
        Long operatorId = operatorId(request);
        WarehouseStaleCleanupResultDto cleaned = warehouseAdminService.cleanupStaleWarehouseOutbounds(operatorId);
        auditService.appendLog(operatorId, "WAREHOUSE_OUTBOUND_CLEANUP_STALE", BIZ_WAREHOUSE_OUTBOUND,
                "batch", "结果=" + String.valueOf(cleaned));
        return ApiResponse.ok(cleaned);
    }

    @RequiresPermissions(value = {"ops:warehouse:list", "ops:replenishment:list"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/warehouse/in-transit")
    public ApiResponse<PageResult<DisplayEnrichedDtos.WarehouseInTransitEnriched>> warehouseInTransit(
            HttpServletRequest request,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "overdueOnly", required = false) Boolean overdueOnly,
            @RequestParam(name = "outboundId", required = false) Long outboundId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichInTransit(warehouseAdminService.listInTransitPage(
                operatorId(request), deviceId, Boolean.TRUE.equals(overdueOnly), outboundId, q, page, size))); 
    }
    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }

    // --- 仓库月结单（V327，E7；两步法 CB-017：生成草稿→审批锁单→逐行处置）---
    // 🔴 范围闸：本段端点直连 WarehouseMonthlyCloseSheetService，不经 OpsWarehouseAdminService，
    //   此前只判权限码不判仓库范围——持 ops:warehouse:list/edit 的域受限账号可读全平台月结单
    //   （含 18 列财务 xlsx）、并对他人仓的月结单 approve/改行/CLAIM 索赔。
    //   统一复用 warehouseAdminService.requireWarehouseInScope（仓范围判据的唯一真源）。

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/close-sheets/generate")
    public ApiResponse<com.aicabinet.common.dto.WarehouseCloseSheetDto> generateCloseSheet(
            HttpServletRequest request,
            @RequestBody GenerateCloseSheetRequest body) {
        Long operatorId = operatorId(request);
        warehouseAdminService.requireWarehouseInScope(operatorId, body.warehouseId());
        var sheet = monthlyCloseSheetService.generateSheet(operatorId, body.warehouseId(), body.yearMonth());
        auditService.appendLog(operatorId, "CLOSE_SHEET_GENERATE", BIZ_WAREHOUSE_CLOSE_SHEET,
                String.valueOf(sheet == null ? null : sheet.closeId()), "仓库=" + body.warehouseId() + " 月=" + body.yearMonth());
        return ApiResponse.ok(sheet);
    }

    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets")
    public ApiResponse<PageResult<com.aicabinet.common.dto.WarehouseCloseSheetDto>> closeSheets(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        Long operatorId = operatorId(request); 
        // 2026-12-12：范围账号的「全部仓库」= 我管的全部仓库（范围下推，Mapper IN），不是全平台；
        // 指名仓号仍必须在范围内（越权 403，判据仍是 requireWarehouseInScope 单一真源）。
        // 旧口径「空仓号即 403」会让财务/补货员在页面上什么都看不到，与业务不符。
        String wh = warehouseId == null ? "" : warehouseId.trim();
        java.util.Collection<String> scope = warehouseAdminService.pushdownWarehouseIds(operatorId);
        if (scope == null) {
            return ApiResponse.ok(monthlyCloseSheetService.listSheets(wh.isEmpty() ? null : wh, q, status, page, size));
        }
        if (!wh.isEmpty()) {
            warehouseAdminService.requireWarehouseInScope(operatorId, wh);
            return ApiResponse.ok(monthlyCloseSheetService.listSheets(wh, q, status, page, size));
        }
        return ApiResponse.ok(monthlyCloseSheetService.listSheetsInScope(scope, q, status, page, size));
    }

    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets/{closeId}")
    public ApiResponse<com.aicabinet.common.dto.WarehouseCloseSheetDto> closeSheetDetail(
            HttpServletRequest request,
            @PathVariable Long closeId) {
        requireCloseSheetInScope(operatorId(request), closeId);
        return ApiResponse.ok(monthlyCloseSheetService.getSheet(closeId));
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/close-sheets/{closeId}/approve")
    public ApiResponse<com.aicabinet.common.dto.WarehouseCloseSheetDto> approveCloseSheet(
            HttpServletRequest request,
            @PathVariable Long closeId) {
        Long operatorId = operatorId(request);
        requireCloseSheetInScope(operatorId, closeId);
        var sheet = monthlyCloseSheetService.approve(operatorId, closeId);
        auditService.appendLog(operatorId, "CLOSE_SHEET_APPROVE", BIZ_WAREHOUSE_CLOSE_SHEET,
                String.valueOf(closeId), "审批锁单 状态=" + (sheet == null ? "无返回" : sheet.status()));
        return ApiResponse.ok(sheet);
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/close-sheets/{closeId}/void")
    public ApiResponse<com.aicabinet.common.dto.WarehouseCloseSheetDto> voidCloseSheet(
            HttpServletRequest request,
            @PathVariable Long closeId,
            @RequestBody(required = false) java.util.Map<String, String> body) {
        Long operatorId = operatorId(request);
        requireCloseSheetInScope(operatorId, closeId);
        String reason = body == null ? null : body.get("reason");
        var sheet = monthlyCloseSheetService.voidSheet(operatorId, closeId, reason);
        auditService.appendLog(operatorId, "CLOSE_SHEET_VOID", BIZ_WAREHOUSE_CLOSE_SHEET,
                String.valueOf(closeId), "作废月结单 理由=" + reason);
        return ApiResponse.ok(sheet);
    }

    /** 差异处置（CB-017 两步法第二步）：CLAIM 进索赔台账 / NORMAL_LOSS 正常损耗 / SURPLUS 盘盈待查。 */
    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/warehouse/close-sheets/{closeId}/lines/{lineId}/disposition")
    public ApiResponse<com.aicabinet.common.dto.WarehouseCloseSheetDto> disposeCloseLine(
            HttpServletRequest request,
            @PathVariable Long closeId,
            @PathVariable Long lineId,
            @RequestBody DisposeLineRequest body) {
        Long operatorId = operatorId(request);
        requireCloseSheetInScope(operatorId, closeId);
        var sheet = monthlyCloseSheetService.disposeLine(
                operatorId, closeId, lineId, body.disposition(),
                body.responsibleParty(), body.claimNo());
        auditService.appendLog(operatorId, "CLOSE_SHEET_LINE_DISPOSITION", BIZ_WAREHOUSE_CLOSE_SHEET,
                String.valueOf(closeId), "行=" + lineId + " 处置=" + body.disposition()
                        + (body.claimNo() == null ? "" : " 索赔号=" + body.claimNo()));
        return ApiResponse.ok(sheet);
    }

    /** 草稿阶段行编辑（V348）：实盘修正 / 摇机损耗·费用抵扣手工补录 / 行备注；null=不改。 */
    @RequiresPermissions("ops:warehouse:edit")
    @PatchMapping("/warehouse/close-sheets/{closeId}/lines/{lineId}")
    public ApiResponse<com.aicabinet.common.dto.WarehouseCloseSheetDto> updateCloseLine(
            HttpServletRequest request,
            @PathVariable Long closeId,
            @PathVariable Long lineId,
            @RequestBody UpdateCloseLineRequest body) {
        Long operatorId = operatorId(request);
        requireCloseSheetInScope(operatorId, closeId);
        var sheet = monthlyCloseSheetService.updateLine(
                operatorId, closeId, lineId,
                body.countedQty(), body.rockLossQty(), body.feeDeductQty(), body.lineRemark());
        auditService.appendLog(operatorId, "CLOSE_SHEET_LINE_UPDATE", BIZ_WAREHOUSE_CLOSE_SHEET,
                String.valueOf(closeId), "行=" + lineId + " 实盘=" + body.countedQty()
                        + " 摇机损耗=" + body.rockLossQty() + " 费用抵扣=" + body.feeDeductQty());
        return ApiResponse.ok(sheet);
    }

    /** 财务 18 列导出（V348）：对齐财务现行 Excel（xlsx，金额=元）。 */
    // 安全路2：月结单导出须专门导出码 + 列表码双查，不再只凭列表码。
    @RequiresPermissions(value = {"ops:warehouse:list", "ops:warehouse:export"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping("/warehouse/close-sheets/{closeId}/export")
    public ResponseEntity<byte[]> exportCloseSheet(HttpServletRequest request, @PathVariable Long closeId) {
        requireCloseSheetInScope(operatorId(request), closeId);
        byte[] xlsx = monthlyCloseSheetService.exportXlsx(closeId);
        String filename = "monthly-close-" + closeId + ".xlsx";
        return ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + filename + "\"")
                .contentType(org.springframework.http.MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    /** 重算漂移核对：审批后底层数据是否又变动（不一致前端亮红）。 */
    @RequiresPermissions("ops:warehouse:list")
    @GetMapping("/warehouse/close-sheets/{closeId}/drift")
    public ApiResponse<java.util.Map<String, Object>> closeSheetDrift(
            HttpServletRequest request, @PathVariable Long closeId) {
        requireCloseSheetInScope(operatorId(request), closeId);
        return ApiResponse.ok(monthlyCloseSheetService.recalcDrift(closeId));
    }

    /**
     * 月结单按 closeId 定位的读/写：先取单据归属仓，再过仓库范围闸
     * （越权即 403，不泄露单据内容；单据不存在由 sheetWarehouseId 抛 404）。
     */
    private void requireCloseSheetInScope(Long operatorId, Long closeId) {
        warehouseAdminService.requireWarehouseInScope(
                operatorId, monthlyCloseSheetService.sheetWarehouseId(closeId));
    }

    public record GenerateCloseSheetRequest(String warehouseId, String yearMonth) {}

    public record DisposeLineRequest(String disposition, String responsibleParty, String claimNo) {}

    public record UpdateCloseLineRequest(Integer countedQty, Integer rockLossQty,
                                         Integer feeDeductQty, String lineRemark) {}
}

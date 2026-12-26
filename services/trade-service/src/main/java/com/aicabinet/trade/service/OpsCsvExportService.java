package com.aicabinet.trade.service;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.domain.RiskEvent;
import com.aicabinet.trade.domain.UserBlacklist;
import com.aicabinet.trade.mapper.RiskEventMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

@Service
public class OpsCsvExportService {

    /** 安全路2：导出交付上限 5000 行（ExportGuardAspect 封顶）；本层多取 1 行探截断，
     *  切面见 5001 行才如实标 X-Export-Truncated=true，只取恰好 5000 会假报未截断（第15轮）。 */
    static final int EXPORT_MAX_ROWS = 5000;
    static final int EXPORT_QUERY_LIMIT = EXPORT_MAX_ROWS + 1;

    private final PermissionService permissionService;
    private final RiskEventMapper riskEventRepository;
    private final UserBlacklistMapper blacklistRepository;
    private final ReplenishmentService replenishmentService;
    private final MerchantReplenishmentService merchantReplenishmentService;
    private final WarehouseService warehouseService;
    private final ProcurementService procurementService;
    private final MerchantScopeService merchantScopeService;
    /** 仓范围单一真源：导出与列表必须同源，域受限账号不得靠导出绕过范围闸。 */
    private final OpsWarehouseAdminService warehouseAdminService;

    public OpsCsvExportService(PermissionService permissionService,
                               RiskEventMapper riskEventRepository,
                               UserBlacklistMapper blacklistRepository,
                               ReplenishmentService replenishmentService,
                               MerchantReplenishmentService merchantReplenishmentService,
                               WarehouseService warehouseService,
                               ProcurementService procurementService,
                               MerchantScopeService merchantScopeService,
                               OpsWarehouseAdminService warehouseAdminService) {
        this.permissionService = permissionService;
        this.riskEventRepository = riskEventRepository;
        this.blacklistRepository = blacklistRepository;
        this.replenishmentService = replenishmentService;
        this.merchantReplenishmentService = merchantReplenishmentService;
        this.warehouseService = warehouseService;
        this.procurementService = procurementService;
        this.merchantScopeService = merchantScopeService;
        this.warehouseAdminService = warehouseAdminService;
    }

    /**
     * 风控事件导出：设备范围下推（`null`=不限，空集=导空表）。
     *
     * <p>R23X C43 同族：导出面此前压根不看范围——域受限账号一次拿走**全平台** 5000 条事件，
     * 比列表泄漏更严重（不翻页、不计数、直接落盘）。导出口的范围判据必须与列表同源。
     *
     * <p>审计 2026-12 §11（权限缺陷 #4）：导出此前只查 {@code ops:risk:export}——单授导出码
     * （没有列表码）的角色可绕过 {@code ops:risk:list} 导出全平台事件。导出是列表的超集，
     * 两个码必须同时具备（PermissionService 无 requireAll，故两次 requirePermission）。
     */
    public byte[] exportRiskEventsCsv(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:risk:export");
        permissionService.requirePermission(operatorId, "ops:risk:list");
        java.util.Collection<String> deviceIds = merchantScopeService.pushdownDeviceIds(operatorId, null);
        var page = riskEventRepository.findAllByOrderByCreatedAtDesc(
                deviceIds, PageRequest.of(0, EXPORT_QUERY_LIMIT));
        StringBuilder sb = new StringBuilder("eventId,userId,deviceId,eventType,severity,detail,createdAt\n");
        for (RiskEvent e : page.getContent()) {
            sb.append(e.getEventId()).append(',')
                    .append(e.getUserId() == null ? "" : e.getUserId()).append(',')
                    .append(csv(e.getDeviceId())).append(',')
                    .append(csv(e.getEventType())).append(',')
                    .append(csv(e.getSeverity())).append(',')
                    .append(csv(e.getDetail())).append(',')
                    .append(csv(String.valueOf(e.getCreatedAt()))).append('\n');
        }
        return bytes(sb);
    }

    /** 黑名单导出：同 {@link #exportRiskEventsCsv}——导出码 + 列表码（{@code ops:risk:blacklist}）二者必须同时具备。 */
    public byte[] exportBlacklistCsv(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:risk:export");
        permissionService.requirePermission(operatorId, "ops:risk:blacklist");
        StringBuilder sb = new StringBuilder("userId,reason,source,expiresAt,createdAt\n");
        // 安全路2：原 findAll() 无上限全表拖取；改分页查询封顶，与风控事件导出同口径。
        for (UserBlacklist b : blacklistRepository.searchPage(0, EXPORT_QUERY_LIMIT).getRecords()) {
            sb.append(b.getUserId()).append(',')
                    .append(csv(b.getReason())).append(',')
                    .append(csv(b.getSource())).append(',')
                    .append(csv(String.valueOf(b.getExpiresAt()))).append(',')
                    .append(csv(String.valueOf(b.getCreatedAt()))).append('\n');
        }
        return bytes(sb);
    }

    public byte[] exportReplenishmentRoutesCsv(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:replenishment:export");
        permissionService.requirePermission(operatorId, "ops:replenishment:list");
        StringBuilder sb = new StringBuilder("routeId,routeName,deviceCount,plannedDate,status,createdAt\n");
        for (ReplenishmentRouteDto r : cap(replenishmentService.listRoutes(
                merchantScopeService.pushdownDeviceIds(operatorId, null)))) {
            int devices = r.tasks() == null ? 0 : r.tasks().size();
            sb.append(r.routeId()).append(',')
                    .append(csv(r.routeName())).append(',')
                    .append(devices).append(',')
                    .append(csv(String.valueOf(r.plannedDate()))).append(',')
                    .append(csv(r.status())).append(',')
                    .append(csv(String.valueOf(r.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    /**
     * D28-B3：{@code warehouseId}/{@code status} 可选——批次库存/库存流水此前恒导「默认仓」
     * （listInventory(null) 被后端兜底）、出库单不认页面筛选 ⇒ 运营可能拿到另一个仓的全量文件。
     * null/空白＝沿用旧口径（默认仓 / 不过滤）。
     */
    public byte[] exportWarehouseCsv(Long operatorId, String tab, String warehouseId, String status) {
        permissionService.requirePermission(operatorId, "ops:warehouse:export");
        permissionService.requirePermission(operatorId, "ops:warehouse:list");
        String key = tab == null || tab.isBlank() ? "warehouses" : tab.trim().toLowerCase();
        return switch (key) {
            case "warehouses" -> exportWarehousesCsv(operatorId);
            case "suppliers" -> exportSuppliersCsv(operatorId);
            case "purchase" -> exportPurchaseOrdersCsv(operatorId);
            case "returns" -> exportPurchaseReturnsCsv(operatorId);
            case "inventory" -> exportWarehouseInventoryCsv(operatorId, warehouseId);
            case "outbounds" -> exportWarehouseOutboundsCsv(operatorId, warehouseId, status);
            case "movements" -> exportWarehouseMovementsCsv(operatorId, warehouseId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsupported warehouse export tab");
        };
    }

    private byte[] exportWarehousesCsv(Long operatorId) {
        requireWarehouseRead(operatorId);
        StringBuilder sb = new StringBuilder("warehouseId,warehouseName,address,status,createdAt\n");
        // 范围判据与列表同源（OpsWarehouseAdminService.listWarehouses 内做范围下推）。
        // 原先直读 warehouseService.listWarehouses() 不下推范围 ⇒ 域受限账号一次导出全平台仓档案。
        for (WarehouseDto w : cap(warehouseAdminService.listWarehouses(operatorId))) {
            sb.append(csv(w.warehouseId())).append(',')
                    .append(csv(w.warehouseName())).append(',')
                    .append(csv(w.address())).append(',')
                    .append(csv(w.status())).append(',')
                    .append(csv(String.valueOf(w.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportSuppliersCsv(Long operatorId) {
        StringBuilder sb = new StringBuilder("supplierId,supplierName,contactName,contactPhone,status,createdAt\n");
        for (SupplierDto s : cap(procurementService.listSuppliers(operatorId))) {
            sb.append(csv(s.supplierId())).append(',')
                    .append(csv(s.supplierName())).append(',')
                    .append(csv(s.contactName())).append(',')
                    .append(csv(s.contactPhone())).append(',')
                    .append(csv(s.status())).append(',')
                    .append(csv(String.valueOf(s.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportPurchaseOrdersCsv(Long operatorId) {
        StringBuilder sb = new StringBuilder("purchaseOrderId,refNo,supplierId,warehouseId,status,createdAt\n");
        for (PurchaseOrderDto o : cap(procurementService.listPurchaseOrders(operatorId))) {
            sb.append(o.purchaseOrderId()).append(',')
                    .append(csv(o.refNo())).append(',')
                    .append(csv(o.supplierId())).append(',')
                    .append(csv(o.warehouseId())).append(',')
                    .append(csv(o.status())).append(',')
                    .append(csv(String.valueOf(o.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportPurchaseReturnsCsv(Long operatorId) {
        StringBuilder sb = new StringBuilder("returnId,purchaseOrderId,supplierId,warehouseId,status,createdAt\n");
        for (PurchaseReturnDto r : cap(procurementService.listPurchaseReturns(operatorId))) {
            sb.append(r.returnId()).append(',')
                    .append(r.purchaseOrderId()).append(',')
                    .append(csv(r.supplierId())).append(',')
                    .append(csv(r.warehouseId())).append(',')
                    .append(csv(r.status())).append(',')
                    .append(csv(String.valueOf(r.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportWarehouseInventoryCsv(Long operatorId, String warehouseId) {
        requireWarehouseRead(operatorId);
        StringBuilder sb = new StringBuilder("inventoryId,warehouseId,skuId,batchNo,quantity,expiryDate\n");
        // 范围闸在 warehouseInventory 内：指名范围外仓、或空白仓号（会被后端兜底成默认仓）一律 403，
        // 不再出现「运营拿到另一个仓的全量文件」。
        for (WarehouseInventoryDto i : cap(warehouseAdminService.warehouseInventory(operatorId, warehouseId))) {
            sb.append(i.inventoryId()).append(',')
                    .append(csv(i.warehouseId())).append(',')
                    .append(csv(i.skuId())).append(',')
                    .append(csv(i.batchNo())).append(',')
                    .append(i.quantity()).append(',')
                    .append(csv(String.valueOf(i.expiryDate()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportWarehouseOutboundsCsv(Long operatorId, String warehouseId, String status) {
        requireWarehouseRead(operatorId);
        // 出库单没有「按仓集合」的读方法（列表侧同样要求指名范围内仓号），故显式过范围闸再读。
        warehouseAdminService.requireWarehouseInScope(operatorId, warehouseId);
        StringBuilder sb = new StringBuilder("outboundId,warehouseId,routeId,status,assigneeUserId,createdAt,shippedAt\n");
        for (WarehouseOutboundDto o : cap(warehouseService.listOutbounds(warehouseId, status))) {
            sb.append(o.outboundId()).append(',')
                    .append(csv(o.warehouseId())).append(',')
                    .append(o.routeId() == null ? "" : o.routeId()).append(',')
                    .append(csv(o.status())).append(',')
                    .append(o.assigneeUserId() == null ? "" : o.assigneeUserId()).append(',')
                    .append(csv(String.valueOf(o.createdAt()))).append(',')
                    .append(csv(String.valueOf(o.shippedAt()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportWarehouseMovementsCsv(Long operatorId, String warehouseId) {
        requireWarehouseRead(operatorId);
        StringBuilder sb = new StringBuilder(
                "\uFEFFmovementId,warehouseId,skuId,batchNo,movementType,deltaQty,refType,refId,operatorId,createdAt\n");
        // 范围闸在 warehouseMovements 内（同 warehouseInventory 口径）。
        for (WarehouseMovementDto m : cap(warehouseAdminService.warehouseMovements(operatorId, warehouseId))) {
            sb.append(m.movementId()).append(',')
                    .append(csv(m.warehouseId())).append(',')
                    .append(csv(m.skuId())).append(',')
                    .append(csv(m.batchNo())).append(',')
                    .append(csv(m.movementType())).append(',')
                    .append(m.deltaQty()).append(',')
                    .append(csv(m.refType())).append(',')
                    .append(csv(m.refId())).append(',')
                    .append(m.operatorId() == null ? "" : m.operatorId()).append(',')
                    .append(csv(String.valueOf(m.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    /** 探行封顶：保留上限+1 行交给 ExportGuardAspect 切到交付上限并标截断；
     *  此前此处先切到恰好 5000，切面永远标未截断（第15轮）。源列表若已被上游
     *  列表服务封顶，此处仍无从探知，属残留（见第15轮报告）。 */
    static <T> java.util.List<T> cap(java.util.Collection<T> rows) {
        if (rows == null || rows.isEmpty()) {
            return java.util.List.of();
        }
        if (rows.size() <= EXPORT_QUERY_LIMIT) {
            return rows instanceof java.util.List<T> list ? list : new java.util.ArrayList<>(rows);
        }
        return rows.stream().limit(EXPORT_QUERY_LIMIT).toList();
    }

    private void requireWarehouseRead(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, "ops:warehouse:list", "ops:replenishment:list");
    }

    private static byte[] bytes(StringBuilder sb) {
        // 第19轮C面：统一带 UTF-8 BOM——此前仅 movements 表头有 BOM，其余导出
        // 中文内容（仓名/供应商/风控详情）在 Excel/WPS 按本地编码打开乱码，
        // 与 OpsReportExportService / 前端 toCsv 口径不一致。
        String text = sb.toString();
        if (!text.startsWith("\uFEFF")) {
            text = "\uFEFF" + text;
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String csv(String value) {
        // S3/审计 P1-7：统一走 CsvCells——补公式注入中和（含商户提现导出）
        return com.aicabinet.trade.support.CsvCells.escape(value);
    }
}

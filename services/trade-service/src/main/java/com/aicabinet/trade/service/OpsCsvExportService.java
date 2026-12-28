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
        // 列集与前端选中导出同序（admin risk-admin-guards RISK_EVENT_EXPORT_HEADERS）；
        // 此前英文表头+裸英文码且缺处置列，与页面/选中导出三套口径。
        StringBuilder sb = new StringBuilder(
                "事件ID,用户ID,设备ID,类型,级别,详情,处置状态,处置备注,处置时间,处置操作人,创建时间\n");
        for (RiskEvent e : page.getContent()) {
            sb.append(e.getEventId()).append(',')
                    .append(e.getUserId() == null ? "" : e.getUserId()).append(',')
                    .append(csv(e.getDeviceId())).append(',')
                    .append(csv(riskEventTypeLabel(e.getEventType()))).append(',')
                    .append(csv(riskSeverityLabel(e.getSeverity()))).append(',')
                    // 自由文本：detail 可能嵌手机号/openid/邮箱/税号，落盘前脱敏+转义
                    .append(csvText(e.getDetail())).append(',')
                    .append(csv(dispositionLabel(e.getDispositionStatus()))).append(',')
                    .append(csvText(e.getDispositionNote())).append(',')
                    .append(csv(instantText(e.getDispositionAt()))).append(',')
                    .append(csv(dispositionOperatorText(e))).append(',')
                    .append(csv(instantText(e.getCreatedAt()))).append('\n');
        }
        return bytes(sb);
    }

    /** 黑名单导出：同 {@link #exportRiskEventsCsv}——导出码 + 列表码（{@code ops:risk:blacklist}）二者必须同时具备。 */
    public byte[] exportBlacklistCsv(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:risk:export");
        permissionService.requirePermission(operatorId, "ops:risk:blacklist");
        // 列集与前端选中导出同序（RISK_BLACKLIST_EXPORT_HEADERS）
        StringBuilder sb = new StringBuilder("用户ID,原因,来源,到期时间,加入时间\n");
        // 安全路2：原 findAll() 无上限全表拖取；改分页查询封顶，与风控事件导出同口径。
        for (UserBlacklist b : blacklistRepository.searchPage(0, EXPORT_QUERY_LIMIT).getRecords()) {
            sb.append(b.getUserId()).append(',')
                    // 自由文本：reason 同风控 detail，落盘前脱敏+转义
                    .append(csvText(b.getReason())).append(',')
                    .append(csv(blacklistSourceLabel(b.getSource()))).append(',')
                    // 到期为空 = 永久（与列表口径一致），不导空值误判为数据缺失
                    .append(csv(b.getExpiresAt() == null ? "永久"
                            : b.getExpiresAt().isAfter(java.time.Instant.now())
                                    ? instantText(b.getExpiresAt())
                                    : "已到期 " + instantText(b.getExpiresAt()))).append(',')
                    .append(csv(instantText(b.getCreatedAt()))).append('\n');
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
                    .append(csvText(r.routeName())).append(',')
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
                    .append(csvText(w.warehouseName())).append(',')
                    .append(csvText(w.address())).append(',')
                    .append(csv(w.status())).append(',')
                    .append(csv(w.createdAt() == null ? "" : String.valueOf(w.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportSuppliersCsv(Long operatorId) {
        StringBuilder sb = new StringBuilder("supplierId,supplierName,contactName,contactPhone,status,createdAt\n");
        for (SupplierDto s : cap(procurementService.listSuppliers(operatorId))) {
            sb.append(csv(s.supplierId())).append(',')
                    .append(csvText(s.supplierName())).append(',')
                    // 脱敏车道：CSV 落盘不带联系人明文（列表 DTO 亦已后端脱敏，此处再兜底）
                    .append(csv(com.aicabinet.common.util.SensitiveMask.name(s.contactName()))).append(',')
                    .append(csv(com.aicabinet.common.util.PhoneMask.mask(s.contactPhone()))).append(',')
                    .append(csv(s.status())).append(',')
                    .append(csv(String.valueOf(s.createdAt()))).append('\n');
        }
        return bytes(sb);
    }

    private byte[] exportPurchaseOrdersCsv(Long operatorId) {
        StringBuilder sb = new StringBuilder("purchaseOrderId,refNo,supplierId,supplierName,warehouseId,warehouseName,status,totalAmountCents,createdAt\n");
        for (PurchaseOrderDto o : cap(procurementService.listPurchaseOrders(operatorId))) {
            long totalCents = o.lines() == null ? 0L : o.lines().stream()
                    .mapToLong(l -> (long) l.orderedQty() * l.unitCostCents()).sum();
            sb.append(o.purchaseOrderId()).append(',')
                    .append(csv(o.refNo())).append(',')
                    .append(csv(o.supplierId())).append(',')
                    .append(csvText(o.supplierName())).append(',')
                    .append(csv(o.warehouseId())).append(',')
                    .append(csvText(o.warehouseName())).append(',')
                    .append(csv(o.status())).append(',')
                    .append(totalCents).append(',')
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
        StringBuilder sb = new StringBuilder("inventoryId,warehouseId,skuId,batchNo,quantity,productionDate,expiryDate\n");
        // 范围闸在 warehouseInventory 内：指名范围外仓、或空白仓号（会被后端兜底成默认仓）一律 403，
        // 不再出现「运营拿到另一个仓的全量文件」。
        for (WarehouseInventoryDto i : cap(warehouseAdminService.warehouseInventory(operatorId, warehouseId))) {
            sb.append(i.inventoryId()).append(',')
                    .append(csv(i.warehouseId())).append(',')
                    .append(csv(i.skuId())).append(',')
                    .append(csv(i.batchNo())).append(',')
                    .append(i.quantity()).append(',')
                    .append(csv(i.productionDate() == null ? "" : String.valueOf(i.productionDate()))).append(',')
                    .append(csv(i.expiryDate() == null ? "" : String.valueOf(i.expiryDate()))).append('\n');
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

    // ── 风控导出中文标签：与 shared-dict risk_event_type / risk_severity 及前端
    // dispositionLabel / blacklistSourceLabel 同口径；未知码显「未知」，不裸显英文码。
    // 新增事件类型时三处同步（shared-dict、此处、RiskControlService 写入点）。

    static String riskEventTypeLabel(String code) {
        if (code == null || code.isBlank()) {
            return "未知";
        }
        return switch (code) {
            case "MULTI_DEVICE" -> "多设备异常";
            case "HIGH_FREQUENCY" -> "高频开门";
            case "DISPUTE_SPIKE" -> "争议激增";
            case "PAYMENT_FAIL" -> "支付失败聚集";
            case "BLACKLIST_HIT" -> "黑名单命中";
            case "MALICIOUS_OPEN" -> "高频恶意开门";
            case "DISPUTE_CREATED" -> "用户发起争议";
            case "DISPUTE_REJECTED" -> "争议裁决驳回";
            case "DISPUTE_DEGRADED" -> "争议降级";
            case "DISPUTE_BLACKLIST_REVIEW" -> "待确认拉黑";
            case "DISPUTE_BLACKLIST_CONFIRMED" -> "确认拉黑";
            case "FREQUENT_DISPUTE" -> "频繁发起争议";
            case "UNPAID_ORDER" -> "欠款订单";
            case "UNPAID_TIER_RESTRICTED" -> "欠款限制开柜";
            case "BLACKLIST_ADD" -> "人工加入黑名单";
            case "BLACKLIST_REMOVE" -> "移出黑名单";
            case "BLACKLIST_AUTO" -> "自动加入黑名单";
            case "FRAUD" -> "欺诈嫌疑";
            case "ABNORMAL" -> "异常行为";
            default -> "未知";
        };
    }

    static String riskSeverityLabel(String code) {
        if (code == null || code.isBlank()) {
            return "暂无";
        }
        return switch (code) {
            case "INFO" -> "提示";
            case "WARN" -> "警告";
            case "BLOCK" -> "已拦截";
            case "HIGH" -> "高风险";
            case "CRITICAL" -> "严重";
            default -> "未知";
        };
    }

    static String dispositionLabel(String code) {
        if (code == null || code.isBlank()) {
            return "待处置";
        }
        return switch (code) {
            case "OPEN" -> "待处置";
            case "AUTO_CLEARED" -> "自动结清";
            case "ACKED" -> "已确认";
            default -> "未知";
        };
    }

    static String blacklistSourceLabel(String code) {
        if (code == null || code.isBlank()) {
            return "暂无";
        }
        return switch (code) {
            case "MANUAL" -> "人工";
            case "AUTO" -> "自动";
            default -> "未知";
        };
    }

    private static String dispositionOperatorText(RiskEvent e) {
        if (e.getDispositionOperatorId() != null) {
            return String.valueOf(e.getDispositionOperatorId());
        }
        return "ACKED".equals(e.getDispositionStatus()) ? "系统" : "";
    }

    private static String instantText(java.time.Instant value) {
        return value == null ? "" : value.toString();
    }

    /** 自由文本列（名称/地址/原因/详情）：嵌入 PII 脱敏后再转义，见 CsvCells.escapeFreeText。 */
    private static String csvText(String value) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(value);
    }
}

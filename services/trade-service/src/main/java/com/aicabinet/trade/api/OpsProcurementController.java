package com.aicabinet.trade.api;

import com.aicabinet.common.dto.*;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.ProcurementService;
import com.aicabinet.trade.service.PurchaseReturnSourceService;
import com.aicabinet.trade.service.PurchaseSuggestionService;
import com.aicabinet.trade.service.SupplierPayableService;
import com.aicabinet.trade.service.SupplierReconciliationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 采购 / 供应商 / 应付（从 {@link OpsCommercialController} 按域抽出；URL 不变）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsProcurementController {

    private final ProcurementService procurementService;
    private final PurchaseReturnSourceService purchaseReturnSourceService;
    private final PurchaseSuggestionService purchaseSuggestionService;
    private final SupplierPayableService supplierPayableService;
    private final SupplierReconciliationService supplierReconciliationService;
    private final AdminAuditService auditService;

    public OpsProcurementController(ProcurementService procurementService,
                                    PurchaseReturnSourceService purchaseReturnSourceService,
                                    PurchaseSuggestionService purchaseSuggestionService,
                                    SupplierPayableService supplierPayableService,
                                    SupplierReconciliationService supplierReconciliationService,
                                    AdminAuditService auditService) {
        this.procurementService = procurementService;
        this.purchaseReturnSourceService = purchaseReturnSourceService;
        this.purchaseSuggestionService = purchaseSuggestionService;
        this.supplierPayableService = supplierPayableService;
        this.supplierReconciliationService = supplierReconciliationService;
        this.auditService = auditService;
    }

    // --- 采购 / 供应商 / 应付 ---
    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/suppliers")
    public ApiResponse<PageResult<SupplierDto>> suppliers(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(procurementService.listSuppliersPage(operatorId(request), q, page, size));
    }

    @RequiresPermissions("ops:procurement:edit")
    @PutMapping("/suppliers/{supplierId}")
    public ApiResponse<SupplierDto> upsertSupplier(
            HttpServletRequest request,
            @PathVariable String supplierId,
            @RequestBody SupplierDto body) {
        // 证照四字段必须透传：旧 8 参构造把它们置 null，service 判「未提供」保留存量，
        // 前端录入的证照号/有效期被静默丢弃却回成功，收货证照闸永远补不上。
        SupplierDto merged = new SupplierDto(
                supplierId,
                body.supplierName(),
                body.contactName(),
                body.contactPhone(),
                body.status(),
                body.paymentTermsDays(),
                body.creditLimitCents(),
                body.createdAt(),
                body.businessLicenseNo(),
                body.foodBusinessLicenseNo(),
                body.licenseValidUntil(),
                body.licenseImageUrl(),
                null
        );
        SupplierDto saved = procurementService.upsertSupplier(operatorId(request), merged);
        auditService.appendLog(operatorId(request), "SUPPLIER_UPSERT", "SUPPLIER", supplierId,
                "name=" + (saved == null ? null : saved.supplierName()));
        return ApiResponse.ok(saved);
    }

    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/purchase-orders")
    public ApiResponse<PageResult<PurchaseOrderDto>> purchaseOrders(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "warehouseId", required = false) String warehouseId,
            @RequestParam(name = "returnableOnly", defaultValue = "false") boolean returnableOnly,
            @RequestParam(name = "excludeTestRef", defaultValue = "false") boolean excludeTestRef,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(procurementService.listPurchaseOrdersPage(
                operatorId(request), q, warehouseId, returnableOnly, excludeTestRef, page, size));
    }

    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/purchase-orders/{purchaseOrderId}/return-sources")
    public ApiResponse<List<PurchaseReturnSourceDto>> purchaseReturnSources(
            HttpServletRequest request,
            @PathVariable Long purchaseOrderId) {
        return ApiResponse.ok(purchaseReturnSourceService.listSources(
                operatorId(request), purchaseOrderId));
    }

    // 批次B 盲批闭合：审批收件箱内联审批前要拉明细，审批人可能只有 edit/approval:list 无 list
    @RequiresPermissions(value = {"ops:procurement:list", "ops:procurement:edit", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/purchase-orders/{purchaseOrderId}")
    public ApiResponse<PurchaseOrderDto> purchaseOrder(
            HttpServletRequest request,
            @PathVariable Long purchaseOrderId) {
        return ApiResponse.ok(procurementService.getPurchaseOrder(operatorId(request), purchaseOrderId));
    }

    /**
     * 供应商月度对账单（V326，E3 缺口 #8；行业公式与数据基础依据见
     * {@code docs/COMPETITOR_BENCHMARK.md} CB-016）。
     *
     * <p>只读聚合，不动任何资金。{@code month} 格式 {@code yyyy-MM}。
     */
    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/procurement/reconciliation")
    public ApiResponse<SupplierReconciliationDto> supplierReconciliation(
            HttpServletRequest request,
            @RequestParam String supplierId,
            @RequestParam String month) {
        return ApiResponse.ok(supplierReconciliationService.monthlyReconciliation(
                operatorId(request), supplierId, month));
    }

    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/procurement/suggestions")
    public ApiResponse<PageResult<PurchaseSuggestionDto>> purchaseSuggestions(
            HttpServletRequest request,
            @RequestParam(required = false) String warehouseId,
            @RequestParam(required = false) Integer leadTimeDays,
            @RequestParam(required = false) Integer coverageDays,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(purchaseSuggestionService.suggestPage(
                operatorId(request),
                warehouseId,
                leadTimeDays == null ? 0 : leadTimeDays,
                coverageDays == null ? 0 : coverageDays,
                q,
                page,
                size));
    }

    @RequiresPermissions("ops:procurement:edit")
    @PostMapping("/purchase-orders")
    public ApiResponse<PurchaseOrderDto> createPurchaseOrder(
            HttpServletRequest request,
            @Valid @RequestBody CreatePurchaseOrderRequest body) {
        return ApiResponse.ok(procurementService.createPurchaseOrder(operatorId(request), body));
    }

    // MA-105：原来 OR{ops:procurement:edit, ops:finance:view}，而服务端 requireWarehouseWrite
    // 只认 ops:procurement:edit ⇒ finance:view 分支过门后必 403（fail-closed 无越权面，但误导配置者）。
    // 拍板收窄注解：不给「只读财务码」 advertise 一个它永远做不到的写动作。
    @RequiresPermissions("ops:procurement:edit")
    @PostMapping("/purchase-orders/{purchaseOrderId}/review")
    public ApiResponse<PurchaseOrderDto> reviewPurchaseOrder(
            HttpServletRequest request,
            @PathVariable Long purchaseOrderId,
            @RequestBody java.util.Map<String, Object> body) {
        boolean approve = body != null && Boolean.TRUE.equals(body.get("approve"));
        String remark = body != null && body.get("remark") != null ? String.valueOf(body.get("remark")) : null;
        // 超管提交人自审二次确认标记，缺省 false 保持禁自审
        boolean selfReviewConfirmed = body != null && Boolean.TRUE.equals(body.get("selfReviewConfirmed"));
        String selfReviewReason = body != null && body.get("selfReviewReason") != null
                ? String.valueOf(body.get("selfReviewReason")).trim() : null;
        // 自审独立理由优先作为审批备注下传（引擎以 remark 兼作自审理由留痕）
        String effectiveRemark = selfReviewConfirmed
                && selfReviewReason != null && !selfReviewReason.isBlank()
                ? selfReviewReason : remark;
        return ApiResponse.ok(procurementService.reviewPurchaseOrder(
                operatorId(request), purchaseOrderId, approve, effectiveRemark, selfReviewConfirmed));
    }

    /** 作废采购单（待审批/已创建且未收货）；body {reason} 必填，理由进审计。 */
    @RequiresPermissions("ops:procurement:edit")
    @PostMapping("/purchase-orders/{purchaseOrderId}/cancel")
    public ApiResponse<PurchaseOrderDto> cancelPurchaseOrder(
            HttpServletRequest request,
            @PathVariable Long purchaseOrderId,
            @RequestBody(required = false) java.util.Map<String, Object> body) {
        String reason = body != null && body.get("reason") != null
                ? String.valueOf(body.get("reason")).trim() : null;
        if (reason == null || reason.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "作废理由不能为空");
        }
        return ApiResponse.ok(procurementService.cancelPurchaseOrder(
                operatorId(request), purchaseOrderId, reason));
    }

    @RequiresPermissions("ops:procurement:edit")
    @PostMapping("/purchase-orders/{purchaseOrderId}/receive")
    public ApiResponse<PurchaseOrderDto> receivePurchaseOrder(
            HttpServletRequest request,
            @PathVariable Long purchaseOrderId,
            @Valid @RequestBody ReceivePurchaseOrderRequest body) {
        return ApiResponse.ok(procurementService.receivePurchaseOrder(operatorId(request), purchaseOrderId, body));
    }

    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/purchase-returns")
    public ApiResponse<PageResult<PurchaseReturnDto>> purchaseReturns(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "warehouseId", required = false) String warehouseId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(procurementService.listPurchaseReturnsPage(
                operatorId(request), q, warehouseId, page, size));
    }

    @RequiresPermissions("ops:procurement:edit")
    @PostMapping("/purchase-returns")
    public ApiResponse<PurchaseReturnDto> createPurchaseReturn(
            HttpServletRequest request,
            @Valid @RequestBody CreatePurchaseReturnRequest body) {
        return ApiResponse.ok(procurementService.createPurchaseReturn(operatorId(request), body));
    }

    @RequiresPermissions("ops:procurement:edit")
    @PostMapping("/purchase-returns/{returnId}/void")
    public ApiResponse<PurchaseReturnDto> voidPurchaseReturn(
            HttpServletRequest request,
            @PathVariable Long returnId,
            @RequestBody(required = false) java.util.Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        return ApiResponse.ok(procurementService.voidPurchaseReturn(operatorId(request), returnId, reason));
    }

    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/suppliers/payables")
    public ApiResponse<PageResult<SupplierPayableDto>> payables(
            HttpServletRequest request,
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false, defaultValue = "false") boolean overdueOnly,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(supplierPayableService.listPayablesPage(
                operatorId(request), supplierId, status, overdueOnly, q, page, size)); 
    }

    @RequiresPermissions("ops:procurement:list")
    @GetMapping("/suppliers/payables/summary")
    public ApiResponse<List<SupplierPayableSummaryDto>> payableSummary(
            HttpServletRequest request,
            @RequestParam(required = false) String supplierId) {
        return ApiResponse.ok(supplierPayableService.summary(operatorId(request), supplierId));
    }

    @RequiresPermissions("ops:procurement:edit")
    @PostMapping("/suppliers/payables/{payableId}/pay")
    public ApiResponse<SupplierPayableDto> payPayable(
            HttpServletRequest request,
            @PathVariable Long payableId,
            @Valid @RequestBody PaySupplierRequest body) {
        SupplierPayableDto dto = supplierPayableService.pay(operatorId(request), payableId, body);
        // S9 P2：应付付款是资金动作，成功路径必须留痕（SupplierPayableService 自身无审计）
        auditService.appendLog(operatorId(request), "SUPPLIER_PAYABLE_PAY", "SUPPLIER_PAYABLE",
                String.valueOf(payableId), "status=" + (dto == null ? "null" : dto.status()));
        return ApiResponse.ok(dto);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

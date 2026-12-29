package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.InvoiceRequestDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.service.InvoiceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v2/ops/admin/invoices")
public class InvoiceAdminController {

    private final InvoiceService invoiceService;

    /** 任务A统一展示回填（可选注入：不改构造器签名，手工构造的单测走占位名兜底）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public InvoiceAdminController(InvoiceService invoiceService) {
        this.invoiceService = invoiceService;
    }

    @RequiresPermissions(value = {"ops:invoice:list", "ops:finance:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping
    public ApiResponse<PageResult<DisplayEnrichedDtos.UserEnriched<InvoiceRequestDto>>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Long op = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichInvoices(invoiceService.listForOpsPage(op, status, keyword, page, size))); 
    }

    @RequiresPermissions("ops:invoice:edit")
    @PostMapping("/{invoiceId}/issue")
    public ApiResponse<DisplayEnrichedDtos.UserEnriched<InvoiceRequestDto>> issue(
            HttpServletRequest request,
            @PathVariable Long invoiceId) {
        Long op = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichInvoice(invoiceService.issue(op, invoiceId)));
    }

    /** V604：确认票面已交付（ISSUED 仅为受理语义，交付后才置 DELIVERED）。 */
    @RequiresPermissions("ops:invoice:edit")
    @PostMapping("/{invoiceId}/deliver")
    public ApiResponse<DisplayEnrichedDtos.UserEnriched<InvoiceRequestDto>> deliver(
            HttpServletRequest request,
            @PathVariable Long invoiceId) {
        Long op = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichInvoice(invoiceService.deliver(op, invoiceId)));
    }

    /** V618（C11）：确认红冲完成（终态），之后用户可按剩余金额重新申请开票。 */
    @RequiresPermissions("ops:invoice:edit")
    @PostMapping("/{invoiceId}/red-flush")
    public ApiResponse<DisplayEnrichedDtos.UserEnriched<InvoiceRequestDto>> redFlush(
            HttpServletRequest request,
            @PathVariable Long invoiceId) {
        Long op = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(display().enrichInvoice(invoiceService.confirmRedFlush(op, invoiceId)));
    }

    @RequiresPermissions("ops:invoice:edit")
    @PostMapping("/{invoiceId}/reject")
    public ApiResponse<DisplayEnrichedDtos.UserEnriched<InvoiceRequestDto>> reject(
            HttpServletRequest request,
            @PathVariable Long invoiceId,
            @RequestBody(required = false) Map<String, String> body) {
        Long op = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        String reason = body == null ? null : body.get("reason");
        return ApiResponse.ok(display().enrichInvoice(invoiceService.reject(op, invoiceId, reason)));
    }

    @RequiresPermissions(value = {"ops:invoice:list", "ops:finance:view"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/tax-profile")
    public ApiResponse<com.aicabinet.common.dto.MerchantTaxProfileDto> taxForOrder(
            HttpServletRequest request,
            @RequestParam String orderId) {
        Long op = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(invoiceService.taxProfileForOrder(op, orderId));
    }
}

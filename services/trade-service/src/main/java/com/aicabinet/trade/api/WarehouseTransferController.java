package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.CreateWarehouseTransferRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.WarehouseTransferDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.api.dto.DisplayEnrichedDtos;
import com.aicabinet.trade.service.WarehouseTransferService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping("/api/v2/ops/admin/warehouse/transfers")
public class WarehouseTransferController {

    private final WarehouseTransferService transferService;

    /** 任务A统一展示回填（可选注入：不改构造器签名，手工构造的单测走占位名兜底）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

    private com.aicabinet.trade.support.DisplayEnrichmentService display() {
        return displayEnrichmentService != null ? displayEnrichmentService
                : com.aicabinet.trade.support.DisplayEnrichmentService.fallback();
    }

    public WarehouseTransferController(WarehouseTransferService transferService) {
        this.transferService = transferService;
    }

    @RequiresPermissions(value = {"ops:warehouse:list", "ops:warehouse:edit"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping
    public ApiResponse<PageResult<DisplayEnrichedDtos.WarehouseTransferEnriched>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(display().enrichTransfers(transferService.listPage(operatorId(request), status, q, page, size))); 
    }

    @RequiresPermissions(value = {"ops:warehouse:list", "ops:warehouse:edit"}, logical = RequiresPermissions.Logical.OR)
    @GetMapping("/{transferId}")
    public ApiResponse<DisplayEnrichedDtos.WarehouseTransferEnriched> detail(HttpServletRequest request, @PathVariable Long transferId) {
        return ApiResponse.ok(display().enrichTransfer(transferService.get(operatorId(request), transferId)));
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping
    public ApiResponse<DisplayEnrichedDtos.WarehouseTransferEnriched> create(
            HttpServletRequest request,
            @Valid @RequestBody CreateWarehouseTransferRequest body) {
        return ApiResponse.ok(display().enrichTransfer(transferService.create(operatorId(request), body)));
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/{transferId}/ship")
    public ApiResponse<DisplayEnrichedDtos.WarehouseTransferEnriched> ship(HttpServletRequest request, @PathVariable Long transferId) {
        return ApiResponse.ok(display().enrichTransfer(transferService.ship(operatorId(request), transferId)));
    }

    /**
     * V314/C10：收货。必须逐行登记各行本次实收/损耗/退回（增量）；
     * 未收齐单据转 PARTIALLY_RECEIVED，剩余继续在途，可再次收货。
     * <p>不传 body/缺行一律 400（2026-12-24 拍板），不存在「全部到齐」隐式收货。
     */
    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/{transferId}/receive")
    public ApiResponse<DisplayEnrichedDtos.WarehouseTransferEnriched> receive(HttpServletRequest request, @PathVariable Long transferId,
                                                     @RequestBody(required = false) WarehouseTransferService.ReceiveCommand command) {
        return ApiResponse.ok(display().enrichTransfer(transferService.receive(operatorId(request), transferId, command)));
    }

    @RequiresPermissions("ops:warehouse:edit")
    @PostMapping("/{transferId}/cancel")
    public ApiResponse<DisplayEnrichedDtos.WarehouseTransferEnriched> cancel(HttpServletRequest request, @PathVariable Long transferId) {
        return ApiResponse.ok(display().enrichTransfer(transferService.cancel(operatorId(request), transferId)));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.OpsPrepOrderBatchResultDto;
import com.aicabinet.common.dto.OpsPrepOrderBatchUpdateRequest;
import com.aicabinet.common.dto.OpsPrepOrderDetailDto;
import com.aicabinet.common.dto.OpsPrepOrderDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.OpsPrepOrderAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * 运营后台备货单管理（CB-104 后台页）：
 * 待确认/已生成列表（关键词后端筛选）、详情、批量修改商品、导出（与列表同口径）。
 *
 * <p>权限码与后端校验对齐：list=ops:prep-order:list、edit=ops:prep-order:edit、
 * export=ops:prep-order:export（导出同时要求 list，与其他导出端点同口径）。</p>
 */
@RestController
@RequestMapping("/api/v2/ops/admin/prep-orders")
public class OpsPrepOrderController {

    private final OpsPrepOrderAdminService prepOrderAdminService;

    public OpsPrepOrderController(OpsPrepOrderAdminService prepOrderAdminService) {
        this.prepOrderAdminService = prepOrderAdminService;
    }

    @RequiresPermissions("ops:prep-order:list")
    @GetMapping
    public ApiResponse<PageResult<OpsPrepOrderDto>> list(
            HttpServletRequest request,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(prepOrderAdminService.list(
                operatorId(request), status, keyword, page, size));
    }

    @RequiresPermissions("ops:prep-order:list")
    @GetMapping("/{prepOrderId}")
    public ApiResponse<OpsPrepOrderDetailDto> detail(
            HttpServletRequest request, @PathVariable Long prepOrderId) {
        return ApiResponse.ok(prepOrderAdminService.detail(operatorId(request), prepOrderId));
    }

    @RequiresPermissions("ops:prep-order:edit")
    @PostMapping("/batch-update-items")
    public ApiResponse<OpsPrepOrderBatchResultDto> batchUpdateItems(
            HttpServletRequest request,
            @RequestBody OpsPrepOrderBatchUpdateRequest body) {
        return ApiResponse.ok(prepOrderAdminService.batchUpdateItems(operatorId(request), body));
    }

    @RequiresPermissions(value = {"ops:prep-order:export", "ops:prep-order:list"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/export", produces = "text/csv")
    public ResponseEntity<byte[]> export(
            HttpServletRequest request,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "keyword", required = false) String keyword) {
        byte[] csv = prepOrderAdminService.exportCsv(operatorId(request), status, keyword);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"prep-orders.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

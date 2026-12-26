package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.InventoryAdjustmentDto;
import com.aicabinet.common.dto.ReviewInventoryAdjustmentRequest;
import com.aicabinet.common.dto.VerifyGainExpiryRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.InventoryAdjustmentService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * 库存盘盈调整单（2026-12-23）：列表 + 审批（通过后生成盘盈凭据批次并入可售库存）。
 */
@RestController
@RequestMapping("/api/v2/ops/admin/inventory-adjustments")
public class InventoryAdjustmentController {

    private final InventoryAdjustmentService inventoryAdjustmentService;

    public InventoryAdjustmentController(InventoryAdjustmentService inventoryAdjustmentService) {
        this.inventoryAdjustmentService = inventoryAdjustmentService;
    }

    @RequiresPermissions(value = {"ops:replenishment:list", "ops:device:list", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping
    public ApiResponse<List<InventoryAdjustmentDto>> listInventoryAdjustments(
            HttpServletRequest request,
            @RequestParam(required = false) String deviceId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.ok(inventoryAdjustmentService.list(operatorId(request), deviceId, status, limit));
    }

    /** 审批前查看调整单明细（前后值/原因/凭证），待办内联审批据此展示，避免盲批。 */
    @RequiresPermissions(value = {"ops:replenishment:list", "ops:device:list", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @GetMapping("/{docNo}")
    public ApiResponse<List<InventoryAdjustmentDto>> getInventoryAdjustment(
            HttpServletRequest request, @PathVariable String docNo) {
        return ApiResponse.ok(inventoryAdjustmentService.getByDocNo(operatorId(request), docNo));
    }

    @RequiresPermissions(value = {"ops:replenishment:edit", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @PostMapping("/{docNo}/review")
    public ApiResponse<List<InventoryAdjustmentDto>> reviewInventoryAdjustment(
            HttpServletRequest request,
            @PathVariable String docNo,
            @RequestBody ReviewInventoryAdjustmentRequest body) {
        if (body == null || body.approve() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "approve 必填");
        }
        return ApiResponse.ok(inventoryAdjustmentService.review(
                operatorId(request), docNo, body.approve(), body.effectiveRemark(),
                Boolean.TRUE.equals(body.selfReviewConfirmed())));
    }

    @RequiresPermissions(value = {"ops:replenishment:edit", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @PostMapping("/{docNo}/withdraw")
    public ApiResponse<List<InventoryAdjustmentDto>> withdrawInventoryAdjustment(
            HttpServletRequest request, @PathVariable String docNo) {
        return ApiResponse.ok(inventoryAdjustmentService.withdraw(operatorId(request), docNo));
    }

    /** C9：BLOCKED 待核盘盈批次录入实际效期后放行（前端待接：审批列表对 expiryVerifiedAt=null 的已批盘盈单展示核实入口）。 */
    @RequiresPermissions(value = {"ops:replenishment:edit", "ops:approval:list"},
            logical = RequiresPermissions.Logical.OR)
    @PostMapping("/{docNo}/verify-expiry")
    public ApiResponse<List<InventoryAdjustmentDto>> verifyGainExpiry(
            HttpServletRequest request,
            @PathVariable String docNo,
            @RequestBody VerifyGainExpiryRequest body) {
        if (body == null || body.expiryDate() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expiryDate 必填（实际到期日期）");
        }
        return ApiResponse.ok(inventoryAdjustmentService.verifyGainExpiry(
                operatorId(request), docNo, body.productionDate(), body.expiryDate()));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

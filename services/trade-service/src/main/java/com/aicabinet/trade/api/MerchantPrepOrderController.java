package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.MerchantPrepOrderDetailDto;
import com.aicabinet.common.dto.MerchantPrepOrderDto;
import com.aicabinet.common.dto.MerchantPrepOrderSaveRequest;
import com.aicabinet.common.dto.MerchantPrepSummaryDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.MerchantPrepOrderService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 商户备货单（CB-104，V567）。
 *
 * <p>两段式：生成 = DRAFT 备货单（可改量/加品/移除）；锁定才建补货任务与出库；撤销整单作废。
 */
@RestController
@RequestMapping("/api/v2/merchant/prep-orders")
public class MerchantPrepOrderController {

    private final MerchantPrepOrderService prepOrderService;

    public MerchantPrepOrderController(MerchantPrepOrderService prepOrderService) {
        this.prepOrderService = prepOrderService;
    }

    /** 一键生成（按柜）：同柜已有 DRAFT 时幂等返回原单 */
    @RequiresPermissions("merchant:replenishment:request")
    @PostMapping("/generate")
    public ApiResponse<MerchantPrepOrderDetailDto> generatePrepOrder(
            HttpServletRequest request,
            @RequestParam("deviceId") String deviceId) {
        return ApiResponse.ok(prepOrderService.generate(userId(request), deviceId));
    }

    /** 列表：status 为空返回全部；前端「待确认」用 DRAFT、「已生成」用 LOCKED */
    @RequiresPermissions("merchant:replenishment:view")
    @GetMapping
    public ApiResponse<com.aicabinet.common.dto.MerchantPrepOrderListDto> listPrepOrders(
            HttpServletRequest request,
            @RequestParam(name = "status", required = false) String status) {
        return ApiResponse.ok(prepOrderService.list(userId(request), status));
    }

    /**
     * 跨单按商品汇总（CB-104「汇总」）：数据范围内全部未撤销单按 SKU 合并，供拣货与清单图片。
     * 路径用字面量 `/summary`（精确匹配优先于 `/{prepOrderId}`），不会撞上按 id 取详情。
     *
     * <p>2026-12-15 审查 P2：{@code merchantId} 可选——传入时按所选组织收窄（与备货单列表页
     * 的组织筛选同口径）；不传仍是数据范围全集。
     */
    @RequiresPermissions("merchant:replenishment:view")
    @GetMapping("/summary")
    public ApiResponse<MerchantPrepSummaryDto> summarizePrepOrders(
            HttpServletRequest request,
            @RequestParam(name = "merchantId", required = false) String merchantId) {
        return ApiResponse.ok(prepOrderService.summary(userId(request), merchantId));
    }

    @RequiresPermissions("merchant:replenishment:view")
    @GetMapping("/{prepOrderId}")
    public ApiResponse<MerchantPrepOrderDetailDto> getPrepOrderDetail(
            HttpServletRequest request,
            @PathVariable Long prepOrderId) {
        return ApiResponse.ok(prepOrderService.detail(userId(request), prepOrderId));
    }

    /** 保存（全量）：改确认值 / 加品 / 批量移除，仅 DRAFT 可改 */
    @RequiresPermissions("merchant:replenishment:request")
    @PutMapping("/{prepOrderId}/items")
    public ApiResponse<MerchantPrepOrderDetailDto> savePrepOrderItems(
            HttpServletRequest request,
            @PathVariable Long prepOrderId,
            @RequestBody MerchantPrepOrderSaveRequest body) {
        return ApiResponse.ok(prepOrderService.save(userId(request), prepOrderId, body));
    }

    /** 锁定：建补货任务与出库（复用 selfInitiateTask），重复锁定幂等 */
    @RequiresPermissions("merchant:replenishment:request")
    @PostMapping("/{prepOrderId}/lock")
    public ApiResponse<MerchantPrepOrderDetailDto> lockPrepOrder(
            HttpServletRequest request,
            @PathVariable Long prepOrderId) {
        return ApiResponse.ok(prepOrderService.lock(userId(request), prepOrderId));
    }

    public record BatchLockRequest(List<Long> prepOrderIds) {}

    public record BatchItemResult(Long id, boolean ok, String message) {}

    /**
     * 批量锁定（B5）：逐单走单条 lock（数据范围/状态机/幂等与单条一致——重复锁定
     * 幂等返回），失败逐条回原因不连坐，单次上限 50 单。
     */
    @RequiresPermissions("merchant:replenishment:request")
    @PostMapping("/batch-lock")
    public ApiResponse<List<BatchItemResult>> batchLockPrepOrders(
            HttpServletRequest request, @RequestBody BatchLockRequest body) {
        List<Long> ids = body == null || body.prepOrderIds() == null ? List.of()
                : body.prepOrderIds().stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || ids.size() > 50) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    ids.isEmpty() ? "请选择要锁定的备货单" : "单次批量最多 50 单");
        }
        Long userId = userId(request);
        List<BatchItemResult> results = new java.util.ArrayList<>();
        for (Long id : ids) {
            try {
                prepOrderService.lock(userId, id);
                results.add(new BatchItemResult(id, true, "已锁定"));
            } catch (org.springframework.web.server.ResponseStatusException e) {
                results.add(new BatchItemResult(id, false,
                        e.getReason() == null ? "锁定失败" : e.getReason()));
            }
        }
        return ApiResponse.ok(results);
    }

    /** 撤销：DRAFT 直接作废；LOCKED 先取消补货任务（已开始会 409） */
    @RequiresPermissions("merchant:replenishment:request")
    @PostMapping("/{prepOrderId}/cancel")
    public ApiResponse<MerchantPrepOrderDetailDto> cancelPrepOrder(
            HttpServletRequest request,
            @PathVariable Long prepOrderId) {
        return ApiResponse.ok(prepOrderService.cancel(userId(request), prepOrderId));
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

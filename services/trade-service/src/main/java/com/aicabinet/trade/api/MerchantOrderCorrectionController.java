package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.MerchantOrderCorrectionDto;
import com.aicabinet.common.dto.OrderCorrectionActionRequest;
import com.aicabinet.common.dto.OrderCorrectionExtraRefundRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.MerchantOrderCorrectionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 商户订单纠错面（④）：额外退款 / 关单 / 未付催缴 / 黑名单 / 纠错明细。
 *
 * <p>权限双查：本控制器注解 + 服务层 requirePermission + 设备数据范围；
 * 所有写操作要求 confirm=true 与 clientRequestNo 幂等键，并落纠错台账 + 审计。
 */
@RestController
@RequestMapping("/api/v2/ops/admin/order-corrections")
public class MerchantOrderCorrectionController {

    private final MerchantOrderCorrectionService service;

    public MerchantOrderCorrectionController(MerchantOrderCorrectionService service) {
        this.service = service;
    }

    @RequiresPermissions("ops:order-correction:list")
    @GetMapping
    public ApiResponse<PageResult<MerchantOrderCorrectionDto>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String orderId,
            @RequestParam(required = false) String merchantId,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.list(operator(request), orderId, merchantId, type, state,
                page, size));
    }

    @RequiresPermissions("ops:order-correction:refund")
    @PostMapping("/{orderId}/extra-refund")
    public ApiResponse<MerchantOrderCorrectionDto> extraRefund(
            HttpServletRequest request, @PathVariable String orderId,
            @Valid @RequestBody OrderCorrectionExtraRefundRequest body) {
        return ApiResponse.ok(service.extraRefund(operator(request), orderId, body));
    }

    @RequiresPermissions("ops:order:cancel")
    @PostMapping("/{orderId}/close")
    public ApiResponse<MerchantOrderCorrectionDto> closeOrder(
            HttpServletRequest request, @PathVariable String orderId,
            @Valid @RequestBody OrderCorrectionActionRequest body) {
        return ApiResponse.ok(service.closeOrder(operator(request), orderId, body));
    }

    @RequiresPermissions("ops:order:remind")
    @PostMapping("/{orderId}/remind")
    public ApiResponse<MerchantOrderCorrectionDto> remindUnpaid(
            HttpServletRequest request, @PathVariable String orderId,
            @Valid @RequestBody OrderCorrectionActionRequest body) {
        return ApiResponse.ok(service.remindUnpaid(operator(request), orderId, body));
    }

    @RequiresPermissions("ops:risk:blacklist")
    @PostMapping("/{orderId}/blacklist")
    public ApiResponse<MerchantOrderCorrectionDto> blacklistUser(
            HttpServletRequest request, @PathVariable String orderId,
            @Valid @RequestBody OrderCorrectionActionRequest body) {
        return ApiResponse.ok(service.blacklistUser(operator(request), orderId, body));
    }

    private static Long operator(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

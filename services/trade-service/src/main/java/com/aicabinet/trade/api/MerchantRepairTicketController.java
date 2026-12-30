package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.MerchantRepairTicketCancelRequest;
import com.aicabinet.common.dto.MerchantRepairTicketCreateRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.RepairTicketDetailDto;
import com.aicabinet.common.dto.RepairTicketDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.RepairTicketService;
import com.aicabinet.trade.support.MerchantPortalGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商户端维修申请（V665）：商户提交后落同一 repair_ticket（source=MERCHANT），
 * 运营在后台维修工单页按来源筛选并沿用指派/状态流转处理。
 * 先过门户统一闸（拒全局态/未绑商户），再按 merchant:repair:* 权限码与
 * 商户设备 scope 收窄（service 层同码复核，不另设隐藏门）。
 */
@RestController
@RequestMapping("/api/v2/merchant/repair-tickets")
public class MerchantRepairTicketController {

    private final RepairTicketService repairTicketService;
    private final MerchantPortalGuard merchantPortalGuard;
    private final AdminAuditService auditService;

    public MerchantRepairTicketController(RepairTicketService repairTicketService,
                                          MerchantPortalGuard merchantPortalGuard,
                                          AdminAuditService auditService) {
        this.repairTicketService = repairTicketService;
        this.merchantPortalGuard = merchantPortalGuard;
        this.auditService = auditService;
    }

    @RequiresPermissions("merchant:repair:request")
    @PostMapping
    public ApiResponse<RepairTicketDto> create(HttpServletRequest request,
                                               @Valid @RequestBody MerchantRepairTicketCreateRequest body) {
        Long userId = userId(request);
        merchantPortalGuard.requireAccess(userId);
        RepairTicketDto created = repairTicketService.createForMerchant(
                userId, body.deviceId(), body.title(), body.faultType(),
                body.priority(), body.remark(), body.idempotencyKey());
        auditService.appendLog(userId, "MERCHANT_REPAIR_TICKET_CREATE", "REPAIR_TICKET",
                created == null ? null : String.valueOf(created.ticketId()),
                "设备=" + body.deviceId() + " 标题=" + body.title()
                        + " 故障类型=" + body.faultType() + " 优先级=" + body.priority());
        return ApiResponse.ok(created);
    }

    @RequiresPermissions("merchant:repair:view")
    @GetMapping
    public ApiResponse<PageResult<RepairTicketDto>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String merchantId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        Long userId = userId(request);
        merchantPortalGuard.requireAccess(userId);
        return ApiResponse.ok(repairTicketService.listForMerchant(
                userId, status, merchantId, page, size));
    }

    @RequiresPermissions("merchant:repair:view")
    @GetMapping("/{ticketId}")
    public ApiResponse<RepairTicketDetailDto> detail(HttpServletRequest request,
                                                     @PathVariable long ticketId) {
        Long userId = userId(request);
        merchantPortalGuard.requireAccess(userId);
        return ApiResponse.ok(repairTicketService.detailForMerchant(userId, ticketId));
    }

    @RequiresPermissions("merchant:repair:request")
    @PostMapping("/{ticketId}/cancel")
    public ApiResponse<RepairTicketDto> cancel(HttpServletRequest request,
                                               @PathVariable long ticketId,
                                               @Valid @RequestBody MerchantRepairTicketCancelRequest body) {
        Long userId = userId(request);
        merchantPortalGuard.requireAccess(userId);
        RepairTicketDto cancelled = repairTicketService.cancelForMerchant(
                userId, ticketId, body.reason());
        auditService.appendLog(userId, "MERCHANT_REPAIR_TICKET_CANCEL", "REPAIR_TICKET",
                String.valueOf(ticketId),
                "deviceId=" + (cancelled == null ? "" : cancelled.deviceId())
                        + ",reason=" + body.reason());
        return ApiResponse.ok(cancelled);
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

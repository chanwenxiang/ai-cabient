package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.MerchantIncidentAlertDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.MerchantDeviceIncidentNotifyService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 商户 P0 事件告警确认回执（V626）：商户在小程序看到离线/停售告警后确认，
 * 确认即停补报与短信兜底。范围校验在服务层（柜机须在商户 FIELD 范围内）。
 */
@RestController
@RequestMapping("/api/v2/merchant/incident-alerts")
public class MerchantIncidentAlertController {

    private final MerchantDeviceIncidentNotifyService incidentNotifyService;
    private final AdminAuditService auditService;

    public MerchantIncidentAlertController(MerchantDeviceIncidentNotifyService incidentNotifyService,
                                           AdminAuditService auditService) {
        this.incidentNotifyService = incidentNotifyService;
        this.auditService = auditService;
    }

    @RequiresPermissions("merchant:alerts:view")
    @GetMapping
    public ApiResponse<List<MerchantIncidentAlertDto>> active(HttpServletRequest request) {
        return ApiResponse.ok(incidentNotifyService.listActiveForUser(userId(request)));
    }

    @RequiresPermissions("merchant:alerts:view")
    @PostMapping("/{deviceId}/{alertType}/ack")
    public ApiResponse<Map<String, Object>> ack(HttpServletRequest request,
                                                @PathVariable String deviceId,
                                                @PathVariable String alertType) {
        boolean acked = incidentNotifyService.ackIncident(userId(request), deviceId, alertType);
        auditService.appendLog(userId(request), "MERCHANT_INCIDENT_ACK", "MERCHANT_INCIDENT",
                deviceId + ":" + alertType, "acked=" + acked);
        return ApiResponse.ok(Map.of("acked", acked));
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

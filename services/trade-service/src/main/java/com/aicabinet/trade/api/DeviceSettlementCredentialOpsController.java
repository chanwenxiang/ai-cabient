package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.DeviceSettlementCredentialService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 设备结算凭据覆盖率/缺失清单（V595 一机一密启用对账，2026-12-24）。
 *
 * <p>与单机签发接口（DeviceSettlementCredentialController，
 * /api/v2/ops/admin/devices/{deviceId}/settlement-credential）配套：
 * 本接口列出尚无 ACTIVE 单机凭据的非退役设备，即仍只能走 fleet 回退、
 * 待逐机签发并注入转发方（jiangyi-gateway / device-service
 * DEVICE_SETTLEMENT_SECRETS）的清单。permission 与凭据状态查询一致
 * （ops:device:list）；响应永不含 secret/盐/hash。</p>
 */
@RestController
@RequestMapping("/api/v2/ops/admin/settlement-credentials")
public class DeviceSettlementCredentialOpsController {

    private final DeviceSettlementCredentialService credentialService;

    public DeviceSettlementCredentialOpsController(
            DeviceSettlementCredentialService credentialService) {
        this.credentialService = credentialService;
    }

    /** 缺失清单：totalDevices/activeCount/missingCount + missing[]（deviceId 升序）。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping("/missing")
    public ApiResponse<Map<String, Object>> missing() {
        DeviceSettlementCredentialService.CredentialCoverage coverage =
                credentialService.coverage();
        List<Map<String, Object>> missing = coverage.missing().stream()
                .map(m -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("deviceId", m.deviceId());
                    row.put("deviceName", m.deviceName() == null ? "" : m.deviceName());
                    row.put("lifecycleStatus",
                            m.lifecycleStatus() == null ? "" : m.lifecycleStatus());
                    row.put("credentialStatus", m.credentialStatus());
                    return row;
                })
                .toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("totalDevices", coverage.totalDevices());
        body.put("activeCount", coverage.activeCount());
        body.put("missingCount", missing.size());
        body.put("missing", missing);
        return ApiResponse.ok(body);
    }
}

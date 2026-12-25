package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.DeviceSettlementCredentialService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * 设备结算凭据签发/轮换/吊销/状态（P2 一机一密兼容层，2026-12-24）：
 * edge-results / door-event / gravity-deltas 三个结算驱动型内部端点的单机凭据。
 * permission 口径与设备 HTTP/MQTT 凭据一致（ops:device:edit / ops:device:list）。
 *
 * <p>明文 secret 仅在签发响应返回一次（SOP：注入该柜机对应的端侧/转发方配置后
 * 不可再取；表里只存盐+哈希）。与 http-credential 是两把不同的 secret，勿混用。</p>
 */
@RestController
@RequestMapping("/api/v2/ops/admin/devices/{deviceId}/settlement-credential")
public class DeviceSettlementCredentialController {

    private static final String BIZ_DEVICE_SETTLEMENT_CREDENTIAL = "DEVICE_SETTLEMENT_CREDENTIAL";

    private final DeviceSettlementCredentialService credentialService;
    private final AdminAuditService auditService;

    public DeviceSettlementCredentialController(DeviceSettlementCredentialService credentialService,
                                                AdminAuditService auditService) {
        this.credentialService = credentialService;
        this.auditService = auditService;
    }

    /**
     * 签发/轮换：明文 secret 仅本次响应可见。轮换必须显式 {@code {"mode":"rotate"}}，
     * 否则撞上已有生效凭据一律 409（L-09 同语义，见 DeviceSettlementCredentialService）。
     */
    @RequiresPermissions("ops:device:edit")
    @PostMapping
    public ApiResponse<Map<String, Object>> issue(HttpServletRequest request,
                                                  @PathVariable String deviceId,
                                                  @RequestBody(required = false) Map<String, String> body) {
        Long operatorId = operatorId(request);
        boolean explicitRotate = body != null && "rotate".equalsIgnoreCase(body.get("mode"));
        DeviceSettlementCredentialService.IssuedCredential issued =
                credentialService.issue(deviceId, operatorId, explicitRotate);
        auditService.appendLog(operatorId, "DEVICE_SETTLEMENT_CREDENTIAL_ISSUE",
                BIZ_DEVICE_SETTLEMENT_CREDENTIAL, deviceId, explicitRotate ? "轮换" : "签发");
        // 响应体含明文 secret：走 HTTPS/内网；日志与审计均不落 secret。
        return ApiResponse.ok(Map.of(
                "deviceId", issued.deviceId(),
                "secret", issued.secret(),
                "issuedAt", issued.issuedAt().toString()));
    }

    /** 吊销：状态置 REVOKED、盐与 hash 清空，单机凭据即刻失效（共享 key 回退不受影响）。 */
    @RequiresPermissions("ops:device:edit")
    @DeleteMapping
    public ApiResponse<Map<String, Object>> revoke(HttpServletRequest request,
                                                   @PathVariable String deviceId,
                                                   @RequestParam(name = "reason", required = false) String reason) {
        Long operatorId = operatorId(request);
        boolean revoked = credentialService.revoke(deviceId, operatorId, reason);
        auditService.appendLog(operatorId, "DEVICE_SETTLEMENT_CREDENTIAL_REVOKE",
                BIZ_DEVICE_SETTLEMENT_CREDENTIAL, deviceId,
                revoked ? "已吊销；原因=" + (reason == null ? "" : reason) : "重复吊销（无变化）");
        return ApiResponse.ok(Map.of("deviceId", deviceId, "revoked", revoked));
    }

    /** 状态查询：永不返回明文 secret、盐或 hash。 */
    @RequiresPermissions("ops:device:list")
    @GetMapping
    public ApiResponse<Map<String, Object>> status(@PathVariable String deviceId) {
        DeviceSettlementCredentialService.CredentialStatus s = credentialService.status(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "该设备尚未签发结算凭据"));
        return ApiResponse.ok(Map.of(
                "deviceId", s.deviceId(),
                "status", s.status(),
                "issuedAt", String.valueOf(s.issuedAt()),
                "rotatedAt", String.valueOf(s.rotatedAt()),
                "revokedAt", String.valueOf(s.revokedAt()),
                "revokeReason", s.revokeReason() == null ? "" : s.revokeReason()));
    }

    private static Long operatorId(HttpServletRequest request) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        if (operatorId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未认证");
        }
        return operatorId;
    }
}

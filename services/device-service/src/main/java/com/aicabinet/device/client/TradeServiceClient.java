package com.aicabinet.device.client;

import com.aicabinet.common.constants.InternalApiConstants;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.common.http.OutboundHttp;
import com.aicabinet.common.security.DeviceSettlementCredentialProvider;
import com.aicabinet.common.security.InternalApiProperties;
import com.aicabinet.common.security.SettlementCredentialProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Component
public class TradeServiceClient {

    private static final Logger log = LoggerFactory.getLogger(TradeServiceClient.class);

    private final RestClient restClient;
    private final InternalApiProperties internalApiProperties;
    private final DeviceSettlementCredentialProvider settlementCredentials;

    @Autowired
    public TradeServiceClient(@Value("${aicabinet.trade-service.url:http://localhost:8080}") String baseUrl,
                              InternalApiProperties internalApiProperties,
                              SettlementCredentialProperties settlementCredentialProperties) {
        // R20-10（2026-11-12）：原先 RestClient.builder() 无超时，而 notifyDoorEvent 是在
        // Paho MQTT 回调线程里同步调用（失败还重试 3 次）——trade 抖动时回调线程被网络等待挂住，
        // 消息不 ACK，全设备门磁积压。S1（2026-11-12）：2s / 5s 的「回调线程档」定义在
        // OutboundHttp.callbackThreadRpc()，档位比普通内部 RPC 更紧是刻意的。
        this.restClient = OutboundHttp.callbackThreadRpc().baseUrl(baseUrl).build();
        this.internalApiProperties = internalApiProperties;
        this.settlementCredentials = new DeviceSettlementCredentialProvider(settlementCredentialProperties);
    }

    /** 存量构造形态（无单机凭据配置）：结算端点恒走 fleet 回退，单测/兼容用。 */
    public TradeServiceClient(String baseUrl, InternalApiProperties internalApiProperties) {
        this(baseUrl, internalApiProperties, SettlementCredentialProperties.empty());
    }

    /** 本进程结算调用 fleet 回退累计（凭据缺失设备数次，运维对账用）。 */
    public long settlementFleetFallbackCount() {
        return settlementCredentials.fleetFallbackCount();
    }

    /** 本进程观测到的结算凭据缺失设备集合（运维对账用）。 */
    public java.util.Set<String> settlementCredentialMissingDeviceIds() {
        return settlementCredentials.missingDeviceIds();
    }

    public void notifyDoorEvent(DoorEventRequest request) {
        log.info("notify door event session={} device={} state={} gravity={}",
                request.sessionId(), request.deviceId(), request.doorState(),
                request.gravityDeltasJson() != null ? "yes" : "no");

        // V595 一机一密：按 body deviceId 带单机凭据头（已注入时 trade 优先校验、
        // 失败 401 不回退）；未注入只带 fleet key 回退并 WARN 计数（逐机迁移）。
        // 头在重试环外组装：回退计数按逻辑调用计一次，不按重试次数放大。
        Map<String, String> credentialHeaders = settlementCredentials.headersFor(
                request.deviceId(), "/internal/v1/sessions/door-event");
        RuntimeException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                restClient.post()
                        .uri("/internal/v1/sessions/door-event")
                        .header(InternalApiConstants.API_KEY_HEADER, internalApiProperties.key())
                        .headers(headers -> credentialHeaders.forEach(headers::set))
                        .body(request)
                        .retrieve()
                        .body(new ParameterizedTypeReference<ApiResponse<SessionDto>>() {});
                return;
            } catch (RuntimeException e) {
                last = e;
                log.warn("notify door event failed attempt={}/3 session={}: {}",
                        attempt, request.sessionId(), e.toString());
                if (attempt < 3) {
                    try {
                        Thread.sleep(200L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        }
        throw last != null ? last : new IllegalStateException("notify door event failed");
    }

    public void notifyHeartbeat(String deviceId, String appVersion, String firmwareVersion) {
        notifyHeartbeat(deviceId, appVersion, firmwareVersion, null);
    }

    public void notifyHeartbeat(String deviceId, String appVersion, String firmwareVersion, Integer currentTempC) {
        notifyHeartbeat(deviceId, appVersion, firmwareVersion, currentTempC, null, null, null);
    }

    public void notifyHeartbeat(String deviceId, String appVersion, String firmwareVersion, Integer currentTempC,
                                Double humidityPct, Double voltageV, Double powerW) {
        restClient.post()
                .uri("/internal/v1/devices/{deviceId}/heartbeat", deviceId)
                .header(InternalApiConstants.API_KEY_HEADER, internalApiProperties.key())
                .body(new HeartbeatBody(appVersion, firmwareVersion, currentTempC,
                        humidityPct, voltageV, powerW))
                .retrieve()
                .toBodilessEntity();
    }

    public void notifyHeartbeat(String deviceId) {
        notifyHeartbeat(deviceId, null, null);
    }

    /** 柜机是否已在 trade 注册（B-22）。trade 不可达时返回 false，避免向未知设备发令。 */
    public boolean deviceExists(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return false;
        }
        try {
            ApiResponse<Map<String, Object>> body = restClient.get()
                    .uri("/internal/v1/devices/{deviceId}/exists", deviceId)
                    .header(InternalApiConstants.API_KEY_HEADER, internalApiProperties.key())
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<Map<String, Object>>>() {});
            if (body == null || body.data() == null) {
                return false;
            }
            Object exists = body.data().get("exists");
            return Boolean.TRUE.equals(exists) || "true".equalsIgnoreCase(String.valueOf(exists));
        } catch (RuntimeException e) {
            log.warn("device exists check failed deviceId={}: {}", deviceId, e.toString());
            return false;
        }
    }

    /**
     * H54：OPEN_DOOR 命令 ACK 超时，通知 trade 立即把会话置为失败（不等 trade 侧 90s 兜底）。
     * 抛出异常由调用方（DeviceCommandTracker）捕获并仅记 warn。
     */
    public void openDoorFailed(String sessionId, String reason) {
        restClient.post()
                .uri("/internal/v1/sessions/{sessionId}/open-failed", sessionId)
                .header(InternalApiConstants.API_KEY_HEADER, internalApiProperties.key())
                .body(new OpenDoorFailedBody(reason))
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * 迟到成功 ACK 转争议（2026-12-24 拍板）：trade 侧建争议单人工处置。
     * 抛出异常由调用方捕获并回落运营告警。
     */
    public void lateAck(String sessionId, String commandId, String deviceId) {
        restClient.post()
                .uri("/internal/v1/sessions/{sessionId}/late-ack", sessionId)
                .header(InternalApiConstants.API_KEY_HEADER, internalApiProperties.key())
                .body(new LateAckBody(commandId, deviceId))
                .retrieve()
                .toBodilessEntity();
    }

    /** H62a：转发柜机 edge 告警事件到 trade 运营告警通道（薄端点转发 OpsAlertDispatcher）。 */
    public void notifyOpsAlert(String alertType, String message, String deviceId) {
        restClient.post()
                .uri("/internal/v1/ops-alerts")
                .header(InternalApiConstants.API_KEY_HEADER, internalApiProperties.key())
                .body(new EdgeAlertBody(alertType, message, deviceId))
                .retrieve()
                .toBodilessEntity();
    }

    record HeartbeatBody(String appVersion, String firmwareVersion, Integer currentTempC,
                         Double humidityPct, Double voltageV, Double powerW) {}

    record OpenDoorFailedBody(String reason) {}

    record EdgeAlertBody(String alertType, String message, String deviceId) {}

    record LateAckBody(String commandId, String deviceId) {}
}

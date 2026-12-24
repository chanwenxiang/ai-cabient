package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.AdPlayEventRequest;
import com.aicabinet.common.dto.OtaCheckResponse;
import com.aicabinet.common.dto.OtaUpgradeProgressDto;
import com.aicabinet.common.dto.SkuQuantityDto;
import com.aicabinet.common.dto.ScreenContentDto;
import com.aicabinet.trade.service.DevicePowerService;
import com.aicabinet.trade.service.DevicePresenceService;
import com.aicabinet.trade.service.DeviceRecoveryHandshakeService;
import com.aicabinet.trade.service.DeviceEnvService;
import com.aicabinet.trade.service.DeviceSlotService;
import com.aicabinet.trade.service.OtaService;
import com.aicabinet.trade.service.AdCampaignService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/internal/v1/devices")
public class DeviceInternalController {

    private final DevicePresenceService presenceService;
    private final OtaService otaService;
    private final DeviceSlotService deviceSlotService;
    private final DeviceEnvService envService;
    private final AdCampaignService adCampaignService;
    private final DeviceRecoveryHandshakeService recoveryHandshakeService;
    private final DevicePowerService powerService;

    public DeviceInternalController(DevicePresenceService presenceService,
                                    OtaService otaService,
                                    DeviceSlotService deviceSlotService,
                                    DeviceEnvService envService,
                                    AdCampaignService adCampaignService,
                                    DeviceRecoveryHandshakeService recoveryHandshakeService,
                                    DevicePowerService powerService) {
        this.presenceService = presenceService;
        this.otaService = otaService;
        this.deviceSlotService = deviceSlotService;
        this.envService = envService;
        this.adCampaignService = adCampaignService;
        this.recoveryHandshakeService = recoveryHandshakeService;
        this.powerService = powerService;
    }

    /** 供 device-service 发令前校验柜机是否已注册（B-22）。 */
    @GetMapping("/{deviceId}/exists")
    public ApiResponse<Map<String, Object>> exists(@PathVariable("deviceId") String deviceId) {
        boolean exists = presenceService.deviceExists(deviceId);
        return ApiResponse.ok(Map.of("deviceId", deviceId == null ? "" : deviceId, "exists", exists));
    }

    /** 消费者小程序推广位：拉取当前投放内容（自有素材/多媒体轮播）。 */
    /**
     * ⚠️ 冻结能力（2026-10-14）：本项目没有柜机屏硬件（将邑柜无屏），广告/推广展示在小程序内。
     * 消费方仅 edge/device-simulator 模拟器；与 DeviceController 同款标注，勿做屏显类产品假设。
     */
    @GetMapping("/{deviceId}/screen-content")
    public ApiResponse<ScreenContentDto> screenContent(@PathVariable("deviceId") String deviceId) {
        return ApiResponse.ok(adCampaignService.screenContent(deviceId));
    }

    /**
     * 小程序推广位曝光/完播/点击回写（ROI 留痕）。
     *
     * <p>🔴 服务端按「设备 × 计划 × 素材 × 事件类型」在 60s 窗口内去重
     * （{@code AdPlayEventDeduplicator}）—— 客户端去重（{@code impressed}/{@code completeTimers}）
     * 可被改包或脚本绕过，服务端才是最后一道。
     */
    @PostMapping("/{deviceId}/ad-play")
    public ApiResponse<Void> adPlay(
            @PathVariable("deviceId") String deviceId,
            @RequestBody AdPlayEventRequest body) {
        adCampaignService.recordPlayEvent(deviceId, body.campaignId(), body.assetId(), body.eventType());
        return ApiResponse.ok(null);
    }

    @PostMapping("/{deviceId}/heartbeat")
    public ApiResponse<Void> heartbeat(
            @PathVariable("deviceId") String deviceId,
            @RequestBody(required = false) HeartbeatRequest body) {
        String appVersion = body != null ? body.appVersion() : null;
        String firmwareVersion = body != null ? body.firmwareVersion() : null;
        Integer currentTempC = body != null ? body.currentTempC() : null;
        String imei = body != null ? body.imei() : null;
        String boardSn = body != null ? body.boardSn() : null;
        presenceService.heartbeat(deviceId, appVersion, firmwareVersion, currentTempC, imei, boardSn);
        if (body != null && body.mainsPower() != null) {
            // 电源感知接入点：仅当上报真携带市电信号才处理；缺席（将邑现状）绝不触发。
            powerService.reportPower(deviceId, body.mainsPower(), body.batteryLevelPercent());
        }
        if (body != null) {
            envService.saveReading(deviceId, body.humidityPct(), body.voltageV(), body.powerW());
        }
        return ApiResponse.ok(null);
    }

    @GetMapping("/{deviceId}/ota/check")
    public ApiResponse<OtaCheckResponse> checkOta(
            @PathVariable("deviceId") String deviceId,
            @RequestParam String currentVersion,
            @RequestParam(defaultValue = "stable") String channel) {
        otaService.reportVersion(deviceId, currentVersion);
        return ApiResponse.ok(otaService.checkUpdate(deviceId, currentVersion, channel));
    }

    /**
     * 设备侧上报 OTA 升级进度（O2）。
     *
     * <p>开关 {@code ota.progress.enabled} 关闭时服务端不落库，响应体为 {@code null} ——
     * 设备侧只需看 HTTP 200 即可，不必解读内容（老固件不发这个请求，新固件发了也不会因开关而失败）。
     */
    @PostMapping("/{deviceId}/ota/progress")
    public ApiResponse<OtaUpgradeProgressDto> reportOtaProgress(
            @PathVariable("deviceId") String deviceId,
            @RequestBody OtaProgressRequest body) {
        return ApiResponse.ok(otaService.reportProgress(
                deviceId,
                body.targetVersion(),
                body.status(),
                body.progressPercent(),
                body.errorMessage()).orElse(null));
    }

    /**
     * 设备恢复对账握手：重连/开机上报门磁/锁状态/拓扑版本，云端核对不一致锁机+异常卡。
     * 字段全可空（厂商重连信号尚未接通，缺失记 gaps 不锁机）；口径见
     * {@link DeviceRecoveryHandshakeService}。
     */
    @PostMapping("/{deviceId}/recovery-handshake")
    public ApiResponse<DeviceRecoveryHandshakeService.HandshakeResult> recoveryHandshake(
            @PathVariable("deviceId") String deviceId,
            @RequestBody(required = false) RecoveryHandshakeRequest body) {
        var request = body != null
                ? new DeviceRecoveryHandshakeService.HandshakeRequest(
                        body.doorState(), body.lockState(), body.topologyVersion())
                : null;
        return ApiResponse.ok(recoveryHandshakeService.handshake(deviceId, request));
    }

    record RecoveryHandshakeRequest(String doorState, String lockState, Integer topologyVersion) {}

    /**
     * 心跳请求体。{@code voltageV}/{@code powerW} 为自有柜环境读数（落 device_env_reading，
     * 不作市电判据——电压读数无法区分市电/电池供电）；{@code mainsPower}（true=市电/
     * false=电池）与 {@code batteryLevelPercent} 为电源感知可选字段（V622）。
     * 🔴 将邑 V16 心跳/状态上报无任何电源字段，现役将邑柜恒缺席 ⇒ 恒不触发停售/拦截，
     * 厂商缺口见 DevicePowerService 与 docs/ops/power-outage-runbook.md。
     */
    record HeartbeatRequest(String appVersion, String firmwareVersion, Integer currentTempC,
                            Double humidityPct, Double voltageV, Double powerW,
                            String imei, String boardSn,
                            Boolean mainsPower, Integer batteryLevelPercent) {}

    /** OTA 进度上报请求体；字段全可空，缺省即 IDLE / 0%。 */
    record OtaProgressRequest(String targetVersion, String status, Integer progressPercent,
                              String errorMessage) {}
}

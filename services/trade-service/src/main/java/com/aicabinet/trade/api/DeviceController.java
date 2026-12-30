package com.aicabinet.trade.api;

import com.aicabinet.common.dto.AdPlayEventRequest;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.DeviceFaultReportRequest;
import com.aicabinet.common.dto.DeviceProductDto;
import com.aicabinet.common.dto.DeviceStatusDto;
import com.aicabinet.common.dto.NearbyDeviceDto;
import com.aicabinet.common.dto.ScreenContentDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RateLimited;
import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.service.AdCampaignService;
import com.aicabinet.trade.service.DeviceCatalogService;
import com.aicabinet.trade.service.DeviceFaultReportService;
import com.aicabinet.trade.service.DeviceValidationService;
import com.aicabinet.trade.service.NearbyDeviceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v2/devices")
public class DeviceController {

    private final DeviceValidationService deviceValidationService;
    private final DeviceCatalogService deviceCatalogService;
    private final DeviceFaultReportService deviceFaultReportService;
    private final NearbyDeviceService nearbyDeviceService;
    private final AdCampaignService adCampaignService;

    public DeviceController(DeviceValidationService deviceValidationService,
                            DeviceCatalogService deviceCatalogService,
                            DeviceFaultReportService deviceFaultReportService,
                            NearbyDeviceService nearbyDeviceService,
                            AdCampaignService adCampaignService) {
        this.deviceValidationService = deviceValidationService;
        this.deviceCatalogService = deviceCatalogService;
        this.deviceFaultReportService = deviceFaultReportService;
        this.nearbyDeviceService = nearbyDeviceService;
        this.adCampaignService = adCampaignService;
    }

    /** 附近柜机：按经纬度距离排序，含库存预览（需登录）。 */
    @RateLimited(ApiRateLimitService.ACTION_NEARBY)
    @GetMapping("/nearby")
    public ApiResponse<List<NearbyDeviceDto>> nearby(
            @RequestParam("lat") double lat,
            @RequestParam("lng") double lng,
            @RequestParam(value = "radiusKm", defaultValue = "5") double radiusKm,
            @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return ApiResponse.ok(nearbyDeviceService.listNearby(lat, lng, radiusKm, limit));
    }

    @GetMapping("/{deviceId}/status")
    public ApiResponse<DeviceStatusDto> status(@PathVariable String deviceId) {
        return ApiResponse.ok(deviceValidationService.getDeviceStatus(deviceId));
    }

    @GetMapping("/{deviceId}/products")
    public ApiResponse<List<DeviceProductDto>> products(
            HttpServletRequest request, @PathVariable String deviceId) {
        // CB-082：活动价的每人限次按当前登录用户判定；游客（无）按不限人次展示
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(deviceCatalogService.listProducts(deviceId, userId));
    }

    /**
     * 开门页/消费者小程序首页的推广位：拉取当前生效的投放轮播（需登录）。
     *
     * <p>⚠️ 位置在**用户自己的手机屏**（小程序），本项目没有柜机屏 —— 见
     * {@code docs/AD_MONETIZATION_DESIGN.md} §2。此注释旧写作「柜机屏」，属命名债，已更正。
     */
    /**
     * ⚠️ 冻结能力（2026-10-14 用户澄清）：本项目**没有柜机屏硬件**（将邑柜无屏），广告/推广展示在小程序内。
     * 本端点当前唯一消费方是 edge/device-simulator（推广位播放器模拟，联调用），真实柜机不消费。
     * 保留代码仅作模拟器链路；勿基于「柜机会显示这些内容」做产品假设（如屏显价格）。
     */
    @GetMapping("/{deviceId}/screen-content")
    public ApiResponse<ScreenContentDto> screenContent(@PathVariable String deviceId) {
        return ApiResponse.ok(adCampaignService.screenContent(deviceId));
    }

    /**
     * 开门页推广位曝光/完播/点击回写，供投放 ROI（服务端 60s 窗口去重）。
     *
     * <p>MA-150（A 档）：主体从登录态取并交给服务层落 {@code user_id}、按人去重。
     * 本路径不在 {@code WebConfig.AUTH_EXCLUDE_PATTERNS} 里（{@code /api/v2/**} 默认拒绝），
     * 未登录本来就到不了这里；仍保留空值兜底 401，与 {@code MarketingController#adEvent} 同策。
     */
    @PostMapping("/{deviceId}/ad-play")
    public ApiResponse<Void> adPlay(
            HttpServletRequest request,
            @PathVariable String deviceId,
            @Valid @RequestBody AdPlayEventRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        if (userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        adCampaignService.recordPlayEvent(deviceId, body.campaignId(), body.assetId(), body.eventType(), userId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{deviceId}/fault-report")
    public ApiResponse<Map<String, String>> faultReport(
            HttpServletRequest request,
            @PathVariable String deviceId,
            @Valid @RequestBody DeviceFaultReportRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(deviceFaultReportService.report(userId, deviceId, body));
    }

    /** V666 消费者查本人报修进度（状态/处理结果）。 */
    @GetMapping("/fault-reports/mine")
    public ApiResponse<List<DeviceFaultReportService.FaultReportView>> myFaultReports(
            HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(deviceFaultReportService.listMine(userId));
    }

    // authz: self-service —— userId 只取登录态 ATTR_USER_ID；仅可撤回本人待处理报修
    // （归属/状态/CAS 校验在 DeviceFaultReportService.withdrawMine，落审计）
    @PostMapping("/fault-reports/{reportId}/withdraw")
    public ApiResponse<DeviceFaultReportService.FaultReportView> withdrawFaultReport(
            HttpServletRequest request, @PathVariable Long reportId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(deviceFaultReportService.withdrawMine(userId, reportId));
    }
}

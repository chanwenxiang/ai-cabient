package com.aicabinet.trade.api;

import com.aicabinet.common.dto.AdPlacementEventRequest;
import com.aicabinet.common.dto.AdPlayEventRequest;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.CouponDto;
import com.aicabinet.common.dto.MarketingBannerDto;
import com.aicabinet.common.dto.MarketingCampaignDto;
import com.aicabinet.common.dto.MarketingPopupDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.SessionCookieService;
import com.aicabinet.trade.service.AdCampaignService;
import com.aicabinet.trade.service.ConsumerMarketingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/v2/marketing")
public class MarketingController {
    private static final String BEARER = "Bearer ";


    private final ConsumerMarketingService marketingService;
    private final AdCampaignService adCampaignService;
    private final JwtService jwtService;
    private final SessionCookieService sessionCookieService;

    public MarketingController(ConsumerMarketingService marketingService,
                               AdCampaignService adCampaignService,
                               JwtService jwtService,
                               SessionCookieService sessionCookieService) {
        this.marketingService = marketingService;
        this.adCampaignService = adCampaignService;
        this.jwtService = jwtService;
        this.sessionCookieService = sessionCookieService;
    }

    /**
     * 展示位打点（批次 S）：首页 banner / 开门前 / 关门后三个位置共用一条上报口。
     */
    // authz: self-service —— 主体只从登录态取，写的也是调用者自己的曝光行，
    // 不存在 ops:/merchant: 权限码这一层；未登录一律 401（防匿名刷量，与 adEvent 同策）。
    @PostMapping("/placement-events")
    public ApiResponse<Void> placementEvent(HttpServletRequest request,
                                             @Valid @RequestBody AdPlacementEventRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        if (userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        marketingService.recordPlacementEvent(userId, body.position(), body.activityId(),
                body.campaignId(), body.assetId(), body.eventType());
        return ApiResponse.ok(null);
    }

    @GetMapping("/banners")
    public ApiResponse<List<MarketingBannerDto>> banners(
            @RequestParam(name = "deviceId", required = false) String deviceId) {
        return ApiResponse.ok(marketingService.banners(deviceId));
    }

    /**
     * 活动弹窗（CB-082）：position=POPUP_BEFORE_OPEN（开门前）/ POPUP_AFTER_CLOSE（关门后）。
     * 游客可见（与 banners 同口径）；两个弹窗位在配置端互斥，接口最多返回 1 条。
     */
    @GetMapping("/popups")
    public ApiResponse<List<MarketingPopupDto>> popups(
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "position") String position) {
        return ApiResponse.ok(marketingService.popups(deviceId, position));
    }

    /**
     * P3-6：小程序轮播位曝光/点击留痕。须登录（防匿名刷量）；服务端 60s 窗口按人去重。
     *
     * <p>MA-150 同族订正：不再把人的号伪装成柜机号写 {@code device_id}（旧写法 {@code "MP-U"+userId}），
     * V439 已把历史 MP-U 行归位到 {@code user_id}，新行一律 {@code device_id=NULL} + {@code user_id} +
     * {@code position='BANNER'}。
     */
    @PostMapping("/ads/{campaignId}/events")
    public ApiResponse<Void> adEvent(HttpServletRequest request,
                                     @PathVariable("campaignId") Long campaignId,
                                     @Valid @RequestBody AdPlayEventRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        if (userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        adCampaignService.recordPlayEvent(null, campaignId,
                body == null ? null : body.assetId(),
                body == null ? null : body.eventType(), userId);
        return ApiResponse.ok(null);
    }

    /**
     * 游客可见（AuthInterceptor 放行）。若请求带有效 Bearer/Cookie，则按登录用户返回已领取态。
     */
    @GetMapping("/campaigns/active")
    public ApiResponse<List<MarketingCampaignDto>> activeCampaigns(HttpServletRequest request) {
        return ApiResponse.ok(marketingService.activeCampaigns(resolveOptionalUserId(request)));
    }

    public record ClaimCampaignRequest(String idempotencyKey) {}

    @PostMapping("/campaigns/{id}/claim")
    public ApiResponse<CouponDto> claim(
            HttpServletRequest request,
            @PathVariable("id") Long id,
            @RequestBody(required = false) ClaimCampaignRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        // W-4：一次领券意图一个幂等键，超时重试复用同键；老客户端无 body 兼容。
        return ApiResponse.ok(marketingService.claimCampaign(userId, id,
                body == null ? null : body.idempotencyKey()));
    }

    /** 公开接口上的可选登录：有 token 则解析；无效/缺失则按游客，不 401。 */
    private Long resolveOptionalUserId(HttpServletRequest request) {
        String auth = request.getHeader("Authorization");
        if (auth == null || !auth.startsWith(BEARER)) {
            String cookieToken = sessionCookieService.resolveToken(
                    request, SessionCookieService.Realm.CONSUMER);
            if (cookieToken != null && !cookieToken.isBlank()) {
                auth = BEARER + cookieToken;
            }
        }
        if (auth == null || !auth.startsWith(BEARER)) {
            return null;
        }
        try {
            return jwtService.validateAndGetUserId(auth.substring(7));
        } catch (Exception e) {
            return null;
        }
    }
}

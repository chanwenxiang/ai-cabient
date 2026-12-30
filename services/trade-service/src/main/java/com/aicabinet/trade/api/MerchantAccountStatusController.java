package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.MerchantGovernanceService;
import com.aicabinet.trade.service.MerchantOnboardingService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 商户账户状态自助只读面：资质审核 / 退出清算 / 支付进件状态回流商户小程序。
 * 三者此前都只有运营后台入口（MerchantGovernanceController /
 * MerchantOnboardingController），商户被驳回、被冻结或进件未生效时在小程序里
 * 看不到状态与原因。范围恒为登录账号绑定商户集（服务层 allowedMerchantIds）。
 */
@RestController
@RequestMapping("/api/v2/merchant/account-status")
public class MerchantAccountStatusController {

    private final MerchantGovernanceService governanceService;
    private final MerchantOnboardingService onboardingService;

    public MerchantAccountStatusController(MerchantGovernanceService governanceService,
                                           MerchantOnboardingService onboardingService) {
        this.governanceService = governanceService;
        this.onboardingService = onboardingService;
    }

    public record MerchantAccountStatusResponse(
            List<MerchantGovernanceService.MerchantAccountStatusView> merchants,
            List<MerchantOnboardingService.MerchantOnboardingStatusView> onboarding) {}

    @RequiresPermissions("merchant:portal:access")
    @GetMapping
    public ApiResponse<MerchantAccountStatusResponse> accountStatus(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(new MerchantAccountStatusResponse(
                governanceService.myAccountStatus(userId),
                onboardingService.myOnboardingStatus(userId)));
    }
}

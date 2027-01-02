package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.MerchantPayoutAccountCreateRequest;
import com.aicabinet.common.dto.MerchantPayoutAccountUpdateRequest;
import com.aicabinet.common.dto.PayoutAccountDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.MerchantPayoutAccountService;
import com.aicabinet.trade.support.MerchantPortalGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 商户小程序「提现设置」收款账户管理（⑤）。
 *
 * <p>权限双查：控制器注解（merchant:wallet:view / merchant:wallet:payout-account）
 * + 服务层商户管理员角色校验与商户范围（含上级代发起审计）。返回体仅掩码。
 */
@RestController
@RequestMapping("/api/v2/merchant/wallet/payout-accounts")
public class MerchantPayoutAccountController {

    private final MerchantPayoutAccountService service;
    private final MerchantPortalGuard portalGuard;

    public MerchantPayoutAccountController(MerchantPayoutAccountService service,
                                           MerchantPortalGuard portalGuard) {
        this.service = service;
        this.portalGuard = portalGuard;
    }

    @RequiresPermissions("merchant:wallet:view")
    @GetMapping
    public ApiResponse<List<PayoutAccountDto>> list(HttpServletRequest request,
                                                    @RequestParam(required = false) String merchantId) {
        Long userId = userId(request);
        portalGuard.requireAccess(userId);
        return ApiResponse.ok(service.list(userId, merchantId));
    }

    @RequiresPermissions("merchant:wallet:payout-account")
    @PostMapping
    public ApiResponse<PayoutAccountDto> create(
            HttpServletRequest request,
            @Valid @RequestBody MerchantPayoutAccountCreateRequest body) {
        Long userId = userId(request);
        portalGuard.requireAccess(userId);
        return ApiResponse.ok(service.create(userId, body));
    }

    @RequiresPermissions("merchant:wallet:payout-account")
    @PutMapping("/{accountId}")
    public ApiResponse<PayoutAccountDto> update(
            HttpServletRequest request, @PathVariable long accountId,
            @Valid @RequestBody MerchantPayoutAccountUpdateRequest body) {
        Long userId = userId(request);
        portalGuard.requireAccess(userId);
        return ApiResponse.ok(service.update(userId, accountId, body));
    }

    public record PayoutAccountActionRequest(String merchantId, Integer expectedVersion) {}

    @RequiresPermissions("merchant:wallet:payout-account")
    @PostMapping("/{accountId}/default")
    public ApiResponse<Void> setDefault(HttpServletRequest request, @PathVariable long accountId,
                                        @RequestBody(required = false) PayoutAccountActionRequest body) {
        Long userId = userId(request);
        portalGuard.requireAccess(userId);
        service.setDefault(userId, body == null ? null : body.merchantId(), accountId);
        return ApiResponse.ok(null);
    }

    @RequiresPermissions("merchant:wallet:payout-account")
    @PostMapping("/{accountId}/disable")
    public ApiResponse<Void> disable(HttpServletRequest request, @PathVariable long accountId,
                                     @RequestBody(required = false) PayoutAccountActionRequest body) {
        Long userId = userId(request);
        portalGuard.requireAccess(userId);
        service.disable(userId, body == null ? null : body.merchantId(), accountId,
                body == null ? null : body.expectedVersion());
        return ApiResponse.ok(null);
    }

    /** 语义化「删除」= 停用（不物理删，历史提现单快照仍可追溯）。 */
    @RequiresPermissions("merchant:wallet:payout-account")
    @DeleteMapping("/{accountId}")
    public ApiResponse<Void> delete(HttpServletRequest request, @PathVariable long accountId,
                                    @RequestParam(required = false) String merchantId,
                                    @RequestParam(required = false) Integer expectedVersion) {
        Long userId = userId(request);
        portalGuard.requireAccess(userId);
        service.disable(userId, merchantId, accountId, expectedVersion);
        return ApiResponse.ok(null);
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}

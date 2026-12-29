package com.aicabinet.trade.api;

import com.aicabinet.common.dto.AlipayLoginRequest;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.AdminPasswordResetRequest;
import com.aicabinet.common.dto.CaptchaResponse;
import com.aicabinet.common.dto.LoginRequest;
import com.aicabinet.common.dto.LoginResponse;
import com.aicabinet.common.dto.PasswordLoginRequest;
import com.aicabinet.common.dto.RecoveryTwoFactorRequest;
import com.aicabinet.common.dto.VerifyTwoFactorRequest;
import com.aicabinet.common.dto.WxLoginRequest;
import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.RateLimited;
import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.auth.LoginThrottleService;
import com.aicabinet.trade.auth.SessionCookieService;
import com.aicabinet.trade.service.AuthService;
import com.aicabinet.trade.service.CaptchaService;
import com.aicabinet.trade.service.OperatorAuth;
import com.aicabinet.trade.service.OpsTwoFactorService;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.util.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v2/auth")
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;
    private final CaptchaService captchaService;
    private final SessionCookieService sessionCookieService;
    private final OpsTwoFactorService opsTwoFactorService;
    private final LoginThrottleService loginThrottleService;

    /** L2-2：密码登录连续失败达到该次数后，必须携带图形验证码（拦撞库；正常用户无感）。 */
    private static final int CAPTCHA_AFTER_FAILURES = 2;

    public AuthController(AuthService authService,
                          JwtService jwtService,
                          CaptchaService captchaService,
                          SessionCookieService sessionCookieService,
                          OpsTwoFactorService opsTwoFactorService,
                          LoginThrottleService loginThrottleService) {
        this.authService = authService;
        this.jwtService = jwtService;
        this.captchaService = captchaService;
        this.sessionCookieService = sessionCookieService;
        this.opsTwoFactorService = opsTwoFactorService;
        this.loginThrottleService = loginThrottleService;
    }

    private void verifyCaptchaIfThrottled(PasswordLoginRequest request) {
        if (loginThrottleService.failureCount(request.phoneNumber()) >= CAPTCHA_AFTER_FAILURES) {
            captchaService.verifyOrThrow(request.captchaId(), request.captchaCode());
        }
    }

    // 安全路2：匿名端点按 IP 限流，须在渲染图片/写 Redis 之前拦截（切面 @Before）。
    @RateLimited(value = ApiRateLimitService.ACTION_CAPTCHA, ip = true)
    @GetMapping("/captcha")
    public ApiResponse<CaptchaResponse> captcha() {
        return ApiResponse.ok(captchaService.create());
    }

    @PostMapping("/sms-code")
    public ApiResponse<Void> sendSms(@RequestParam("phoneNumber") String phoneNumber,
                                     @RequestParam(value = "captchaId", required = false) String captchaId,
                                     @RequestParam(value = "captchaCode", required = false) String captchaCode,
                                     @RequestParam(value = "purpose", required = false) String purpose,
                                     HttpServletRequest httpRequest) {
        // 第五轮路A IP 配额 + 第11轮修正：forward-headers-strategy 实际未配置，
        // 只信 remoteAddr 会让全平台共用网关 IP 配额桶；改走 ClientIpResolver
        // （可信私网反代后采信网关覆写的 X-Real-IP，直连公网忽略伪造头）。
        String clientIp = ClientIpResolver.resolve(httpRequest);
        boolean hasCaptcha = (captchaId != null && !captchaId.isBlank())
                || (captchaCode != null && !captchaCode.isBlank());
        if ("consumer".equals(purpose)) {
            // A5：消费者短信登录发码不再无条件强制图形验证码——与密码登录同口径，
            // 该手机号登录失败累计达 CAPTCHA_AFTER_FAILURES 次后才要求（前端收到
            // 「请输入图形验证码」后展示图形码再重发）。防刷不降：发码本身仍有
            // SmsCodeService 60s 冷却 + 每小时 5 次上限 + IP 配额。
            // A-1：未注册号可发码、验码通过即注册（支付宝新用户降级路径），
            // 不再靠 requireExistingUser 拒发；错码登录仍计入失败计数撞图形码/锁定。
            if (hasCaptcha
                    || loginThrottleService.failureCount(phoneNumber) >= CAPTCHA_AFTER_FAILURES) {
                captchaService.verifyOrThrow(captchaId, captchaCode);
            }
            authService.sendSmsCode(phoneNumber, clientIp);
            return ApiResponse.ok(null);
        }
        if (!hasCaptcha) {
            // 忘记密码（运营/商户号）只用短信验证码，不再要求图形验证码；
            // 无图形码且无 purpose 的旧请求统一走运营重置发码（对未注册/非运营号
            // 静默成功，防手机号枚举）——消费者端必须带 purpose=consumer，
            // 否则会落到这里「假成功不发码」。
            authService.sendOperatorResetSmsCode(phoneNumber, clientIp);
            return ApiResponse.ok(null);
        }
        captchaService.verifyOrThrow(captchaId, captchaCode);
        authService.sendSmsCode(phoneNumber, clientIp);
        return ApiResponse.ok(null);
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request,
                                            HttpServletResponse response) {
        return ApiResponse.ok(withSessionCookie(response, authService.login(request),
                SessionCookieService.Realm.CONSUMER));
    }

    @PostMapping("/admin-login")
    public ApiResponse<LoginResponse> adminLogin(@Valid @RequestBody LoginRequest request,
                                                 HttpServletResponse response) {
        return ApiResponse.ok(withSessionCookie(response, authService.adminLogin(request),
                SessionCookieService.Realm.ADMIN));
    }

    @PostMapping("/password-login")
    public ApiResponse<LoginResponse> passwordLogin(@Valid @RequestBody PasswordLoginRequest request,
                                                    HttpServletResponse response) {
        verifyCaptchaIfThrottled(request);
        return ApiResponse.ok(withSessionCookie(response, authService.loginByPassword(request),
                SessionCookieService.Realm.CONSUMER));
    }

    @PostMapping("/admin-password-login")
    public ApiResponse<LoginResponse> adminPasswordLogin(@Valid @RequestBody PasswordLoginRequest request,
                                                         HttpServletResponse response) {
        captchaService.verifyOrThrow(request.captchaId(), request.captchaCode());
        return ApiResponse.ok(withSessionCookie(response, authService.adminLoginByPassword(request),
                SessionCookieService.Realm.ADMIN));
    }

    /** 双因子认证：动态码完成登录（challengeToken 由 admin-password-login 返回）。 */
    @PostMapping("/admin-2fa/verify")
    public ApiResponse<LoginResponse> verifyTwoFactor(@Valid @RequestBody VerifyTwoFactorRequest request,
                                                      HttpServletResponse response) {
        return ApiResponse.ok(withSessionCookie(response,
                opsTwoFactorService.verifyChallenge(request.challengeToken(), request.code()),
                SessionCookieService.Realm.ADMIN));
    }

    /** 双因子认证：后备码完成登录。 */
    @PostMapping("/admin-2fa/recovery")
    public ApiResponse<LoginResponse> recoveryTwoFactor(@Valid @RequestBody RecoveryTwoFactorRequest request,
                                                        HttpServletResponse response) {
        return ApiResponse.ok(withSessionCookie(response,
                opsTwoFactorService.verifyRecovery(request.challengeToken(), request.recoveryCode()),
                SessionCookieService.Realm.ADMIN));
    }

    /** 运营/商户忘记密码：短信验证码校验后重置密码（不再要求图形验证码）。 */
    @PostMapping("/admin-password-reset")
    public ApiResponse<Void> adminPasswordReset(@Valid @RequestBody AdminPasswordResetRequest request) {
        authService.adminResetPassword(request);
        return ApiResponse.ok(null);
    }

    /**
     * 商户端密码登录：同运营鉴权边界；连续失败后升级图形验证码（L2-2）。
     *
     * <p>G2-11 ⑧（2026-10-30 拍板：不改代码，钉口径）——本端点与
     * {@link #adminPasswordLogin} 的验证码不对称是**刻意设计**：商户端首 2 次免码
     * （{@code verifyCaptchaIfThrottled}），主防线是账号维度 5 次/10 分钟锁定
     * （{@code LoginThrottleService}，失败计数三端共用同一 phone key）+ 网关 IP 限流；
     * 运营端恒验码是因为运营号少、价值高且登录频率低。剩余风险 = 每账号每 10 分钟
     * 2 次免费猜测，已被锁机制兜住。若要收紧，把 {@code verifyCaptchaIfThrottled}
     * 换成 {@code captchaService.verifyOrThrow} 一行即可（A 档，可逆）。
     */
    @PostMapping("/merchant-password-login")
    public ApiResponse<LoginResponse> merchantPasswordLogin(@Valid @RequestBody PasswordLoginRequest request,
                                                            HttpServletResponse response) {
        verifyCaptchaIfThrottled(request);
        return ApiResponse.ok(withSessionCookie(response, authService.adminLoginByPassword(request),
                SessionCookieService.Realm.ADMIN));
    }

    @PostMapping("/wx-login")
    public ApiResponse<LoginResponse> wxLogin(@Valid @RequestBody WxLoginRequest request,
                                              HttpServletResponse response) {
        return ApiResponse.ok(withSessionCookie(response, authService.wxLogin(request),
                SessionCookieService.Realm.CONSUMER));
    }

    /** H5 微信网页授权登录（公众号 OAuth code）。 */
    @PostMapping("/wx-h5-login")
    public ApiResponse<LoginResponse> wxH5Login(@Valid @RequestBody WxLoginRequest request,
                                                HttpServletResponse response) {
        return ApiResponse.ok(withSessionCookie(
                response, authService.wxH5Login(request.code(), request.phoneNumber()),
                SessionCookieService.Realm.CONSUMER));
    }

    @PostMapping("/alipay/login")
    public ApiResponse<LoginResponse> alipayLogin(@Valid @RequestBody AlipayLoginRequest request,
                                                  HttpServletResponse response) {
        return ApiResponse.ok(withSessionCookie(response, authService.alipayLogin(request),
                SessionCookieService.Realm.CONSUMER));
    }

    @GetMapping("/server-boot")
    public ApiResponse<Long> serverBoot() {
        return ApiResponse.ok(authService.currentServerBootEpoch());
    }

    @PostMapping("/refresh")
    public ApiResponse<LoginResponse> refresh(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest request,
            HttpServletResponse response) {
        String token = null;
        SessionCookieService.Realm cookieRealm = null;
        if (authorization != null && authorization.startsWith("Bearer ")) {
            token = authorization.substring(7);
        }
        if (token == null) {
            SessionCookieService.PresentedSession presented =
                    sessionCookieService.resolvePresentedSession(request);
            if (presented != null) {
                token = presented.token();
                cookieRealm = presented.realm();
            }
        }
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, ApiMessages.MISSING_TOKEN);
        }
        try {
            // refresh 走宽限期校验：过期但在宽限期内的 token 可换新（业务接口仍拒绝过期 token）
            JwtService.SessionPrincipal principal = jwtService.validateForRefresh(token);
            jwtService.revokeTokenQuietly(token);
            LoginResponse refreshed = authService.refreshSession(
                    principal.userId(), principal.sessionStart());
            SessionCookieService.Realm writeRealm = cookieRealm != null
                    ? cookieRealm
                    : (OperatorAuth.isOperator(principal.userId())
                    ? SessionCookieService.Realm.ADMIN
                    : SessionCookieService.Realm.CONSUMER);
            return ApiResponse.ok(withSessionCookie(response, refreshed, writeRealm));
        } catch (JwtService.InvalidSessionTokenException e) {
            // CB-070：续期被拒的原因只有客户端自己无法判断，含糊一句「登录已失效」会让人反复重登也找不到门。
            // 状态仍是 401（放行范围未变），只把成因说清。
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, refreshDeniedReason(e.reason()), e);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, ApiMessages.INVALID_TOKEN);
        }
    }

    static String refreshDeniedReason(JwtService.SessionReject reason) {
        return switch (reason) {
            case EXPIRED_BEYOND_GRACE -> ApiMessages.REFRESH_GRACE_EXPIRED;
            // P1-9：会话绝对寿命用尽 —— 必须重新登录（刷新也救不回来）
            case SESSION_LIFETIME_EXCEEDED -> ApiMessages.SESSION_LIFETIME_EXCEEDED;
            case USER_EPOCH_CHANGED -> ApiMessages.SESSION_EPOCH_USER_CHANGED;
            case REVOKED -> ApiMessages.SESSION_REVOKED_ELSEWHERE;
            case BOOT_CHANGED -> ApiMessages.SESSION_EPOCH_RESET;
            case MISSING_BOOT, SCOPE_DENIED, UNSPECIFIED -> ApiMessages.INVALID_TOKEN;
        };
    }

    /** 登出：吊销当前会话 JWT 与两套 realm 会话 Cookie，并清除 Cookie（幂等）。 */
    @PostMapping("/logout")
    public ApiResponse<Void> logout(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest request,
            HttpServletResponse response) {
        String token = null;
        if (authorization != null && authorization.startsWith("Bearer ")) {
            token = authorization.substring(7);
        }
        if (token == null) {
            SessionCookieService.PresentedSession presented =
                    sessionCookieService.resolvePresentedSession(request);
            if (presented != null) {
                token = presented.token();
            }
        }
        if (token != null) {
            jwtService.revokeTokenQuietly(token);
        }
        // H66a：Bearer 吊销后，两个 realm 的会话 Cookie JWT 也必须吊销，不能只 clear
        String adminCookie = sessionCookieService.resolveToken(request, SessionCookieService.Realm.ADMIN);
        if (adminCookie != null) {
            jwtService.revokeTokenQuietly(adminCookie);
        }
        String consumerCookie = sessionCookieService.resolveToken(request, SessionCookieService.Realm.CONSUMER);
        if (consumerCookie != null) {
            jwtService.revokeTokenQuietly(consumerCookie);
        }
        sessionCookieService.clearSessionCookie(response, SessionCookieService.Realm.ADMIN);
        sessionCookieService.clearSessionCookie(response, SessionCookieService.Realm.CONSUMER);
        return ApiResponse.ok(null);
    }

    private LoginResponse withSessionCookie(HttpServletResponse response,
                                            LoginResponse loginResponse,
                                            SessionCookieService.Realm realm) {
        // 2FA challenge 不是正式会话，不写 Cookie
        if (loginResponse.twoFactorRequired()) {
            return loginResponse;
        }
        sessionCookieService.writeSessionCookie(response, loginResponse.token(), realm);
        return loginResponse;
    }
}

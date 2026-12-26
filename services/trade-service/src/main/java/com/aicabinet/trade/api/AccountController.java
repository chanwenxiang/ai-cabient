package com.aicabinet.trade.api;

import com.aicabinet.common.dto.AccountDto;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.InvoiceRequestDto;
import com.aicabinet.common.dto.VerifyIdentityRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.common.dto.LoginResponse;
import com.aicabinet.common.dto.PhoneBindRequest;
import com.aicabinet.common.dto.PhoneBindSendCodeRequest;
import com.aicabinet.common.dto.PhoneRebindRequest;
import com.aicabinet.common.dto.PhoneRebindSendCodeRequest;
import com.aicabinet.trade.service.AccountService;
import com.aicabinet.trade.service.AuthService;
import com.aicabinet.trade.service.InvoiceService;
import com.aicabinet.trade.support.ApiMessages;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/v2/account")
public class AccountController {

    private final AccountService accountService;
    private final SecurityProperties securityProperties;
    private final InvoiceService invoiceService;
    private final AuthService authService;

    public AccountController(AccountService accountService,
                             SecurityProperties securityProperties,
                             InvoiceService invoiceService,
                             AuthService authService) {
        this.accountService = accountService;
        this.securityProperties = securityProperties;
        this.invoiceService = invoiceService;
        this.authService = authService;
    }

    /** 第二轮审查 #13：注销前资产作废预览。setter 可选注入，不改既有构造器装配点。 */
    private com.aicabinet.trade.service.AccountDeletionPreviewService accountDeletionPreviewService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAccountDeletionPreviewService(
            com.aicabinet.trade.service.AccountDeletionPreviewService accountDeletionPreviewService) {
        this.accountDeletionPreviewService = accountDeletionPreviewService;
    }

    @GetMapping
    public ApiResponse<AccountDto> getAccount(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(accountService.getAccount(userId));
    }

    @GetMapping("/transactions")
    public ApiResponse<com.aicabinet.common.dto.PageResult<com.aicabinet.common.dto.BalanceTransactionDto>> transactions(
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(accountService.transactions(userId, page, size));
    }

    /** 用户自助设置微信昵称（L2-身份展示）。登录用户只能改自己的昵称，无越权面。 */
    @PutMapping("/nickname")
    public ApiResponse<Void> updateNickname(HttpServletRequest request,
                                            @RequestBody Map<String, String> body) {
        Long operatorId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        accountService.updateNickname(operatorId, body.get("nickname"));
        return ApiResponse.ok(null);
    }

    @PostMapping("/verify")
    public ApiResponse<AccountDto> verifyIdentity(            HttpServletRequest request,
            @Valid @RequestBody VerifyIdentityRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(accountService.verifyIdentity(userId, body));
    }


    /** 仅开发环境：生产环境应通过微信 code2session 绑定 openId */
    @PostMapping("/bind-openid")
    public ApiResponse<Void> bindOpenId(HttpServletRequest request, @RequestParam("openId") String openId) {
        if (!securityProperties.mockEnabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.BIND_OPENID_DISABLED);
        }
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        accountService.bindWxOpenId(userId, openId);
        return ApiResponse.ok(null);
    }

    /** 开通微信支付分免密（mock / 生产对接微信 API） */
    @PostMapping("/payscore/sign")
    public ApiResponse<com.aicabinet.common.dto.PayContractDto> signPayScore(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(accountService.signWeChatPayScore(userId));
    }

    /** 开通支付宝免密代扣 */
    @PostMapping("/alipay-agreement/sign")
    public ApiResponse<com.aicabinet.common.dto.PayContractDto> signAlipayAgreement(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(accountService.signAlipayAgreement(userId));
    }

    /**
     * G9：**用户主动解约**（关闭免密代扣），幂等，返回刷新后的账户。
     *
     * <p>在此之前免密代扣只能开不能关（支付宝仅靠渠道通知回调解除）⇒ 用户无法撤回授权，
     * 属合规缺口。解约范围＝该用户**全部**已生效/待生效合约（微信支付分 + 支付宝代扣），
     * 因为两者共用「优先支付」这一处开关，只解其一仍会让用户以为已经关掉了。
     */
    @PostMapping("/pay-contract/unsign")
    public ApiResponse<AccountDto> unsignPayContract(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(accountService.cancelPasswordFree(userId));
    }

    /** A5 首次绑定手机号发码（占位号账号）。须登录态，故挂 /account 而非被拦截器排除的 /auth。 */
    // authz: self-service —— userId 只取登录态 ATTR_USER_ID，发码目标为本人待绑定手机号，无跨用户面。
    @PostMapping("/phone-bind/send-code")
    public ApiResponse<Void> sendPhoneBindCode(HttpServletRequest request,
                                               @Valid @RequestBody PhoneBindSendCodeRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        authService.sendPhoneBindCode(userId, body);
        return ApiResponse.ok(null);
    }

    /** A5 首次绑定手机号：短信验证码或微信授权码二选一；已有真实号走换绑。 */
    // authz: self-service —— userId 只取登录态，绑定的是本人账号手机号（验证码/微信授权码二选一校验归 authService）。
    @PostMapping("/phone-bind")
    public ApiResponse<Void> bindPhone(HttpServletRequest request,
                                       @Valid @RequestBody PhoneBindRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        authService.bindPhone(userId, body);
        return ApiResponse.ok(null);
    }

    /** V604 手机号换绑发码（target=OLD 当前号 / NEW 新号）。须登录态，故挂 /account 而非被拦截器排除的 /auth。 */
    // authz: self-service —— userId 只取登录态，仅对本人账号当前号/新号发换绑验证码。
    @PostMapping("/phone-rebind/send-code")
    public ApiResponse<Void> sendPhoneRebindCode(HttpServletRequest request,
                                                 @Valid @RequestBody PhoneRebindSendCodeRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        authService.sendPhoneRebindCode(userId, body);
        return ApiResponse.ok(null);
    }

    /** V604 手机号换绑：旧号验证码或微信授权 + 新号验证码；成功作废全部旧会话并返回新 token。 */
    // authz: self-service —— userId 只取登录态，旧号验证码或微信授权 + 新号验证码校验后换绑本人手机号并吊销旧会话。
    @PostMapping("/phone-rebind")
    public ApiResponse<LoginResponse> rebindPhone(HttpServletRequest request,
                                                  @Valid @RequestBody PhoneRebindRequest body) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(authService.rebindPhone(userId, body));
    }

    @GetMapping("/invoices")
    public ApiResponse<List<InvoiceRequestDto>> myInvoices(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(invoiceService.listMine(userId));
    }

    @org.springframework.web.bind.annotation.PostMapping("/invoices/{invoiceId}/withdraw")
    public ApiResponse<InvoiceRequestDto> withdrawInvoice(
            HttpServletRequest request,
            @org.springframework.web.bind.annotation.PathVariable Long invoiceId) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(invoiceService.withdrawMine(userId, invoiceId));
    }

    /**
     * AU-149（2026-10-19 拍板）：消费者<b>自助注销账户</b>（小程序「我的」页入口）。
     * PIPL 删除权 + 小程序审核硬要求；余额/协议/进行中退款未清 ⇒ 409 拒绝（fail-closed）。
     * 注销成功后后端匿名化个人标识并拒绝续期；前端清本地会话回登录页。
     */
    /**
     * 第二轮审查 #13：注销前资产作废提示——列明将作废的积分/券/等级与阻断项，
     * 前端注销页先调本接口展示、用户确认后再调 delete-account。只读，无副作用。
     */
    @GetMapping("/delete-account/preview")
    public ApiResponse<com.aicabinet.common.dto.AccountDeletionPreviewDto> deleteAccountPreview(
            HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        return ApiResponse.ok(accountDeletionPreviewService.preview(userId));
    }

    @PostMapping("/delete-account")
    public ApiResponse<Void> deleteOwnAccount(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
        accountService.deleteOwnAccount(userId);
        return ApiResponse.ok(null);
    }
}

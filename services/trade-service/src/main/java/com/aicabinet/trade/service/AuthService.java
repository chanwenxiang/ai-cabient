package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.LoginRequest;
import com.aicabinet.common.dto.LoginResponse;
import com.aicabinet.common.dto.AdminPasswordResetRequest;
import com.aicabinet.common.dto.PasswordLoginRequest;
import com.aicabinet.common.dto.WxLoginRequest;
import com.aicabinet.common.dto.AlipayLoginRequest;
import com.aicabinet.common.dto.PhoneBindRequest;
import com.aicabinet.common.dto.PhoneBindSendCodeRequest;
import com.aicabinet.common.dto.PhoneRebindRequest;
import com.aicabinet.common.dto.PhoneRebindSendCodeRequest;
import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.LoginThrottleService;
import com.aicabinet.trade.auth.SessionRevocationService;
import lombok.extern.slf4j.Slf4j;
import com.aicabinet.trade.config.AuthProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.domain.PhoneVerifyLog;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.mapper.PhoneVerifyLogMapper;
import com.aicabinet.trade.payment.AlipayOauthClient;
import com.aicabinet.trade.sms.SmsCodeService;
import com.aicabinet.trade.support.ApiMessages;
import com.aicabinet.trade.support.PasswordPolicy;
import com.aicabinet.trade.support.ServerBootMarker;
import com.aicabinet.trade.wechat.WeChatMiniAppClient;
import com.aicabinet.trade.wechat.WeChatWebOAuthClient;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.function.Supplier;
import com.aicabinet.trade.wechat.MiniAppTarget;

@Slf4j
@Service
public class AuthService {
    private static final String V_1_D_10 = "1\\d{10}";


    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final JwtService jwtService;
    private final WeChatMiniAppClient weChatMiniAppClient;
    private final WeChatWebOAuthClient weChatWebOAuthClient;
    private final AlipayOauthClient alipayOauthClient;
    private final SmsCodeService smsCodeService;
    private final PasswordEncoder passwordEncoder;
    private final ServerBootMarker serverBootMarker;
    private final AuthProperties authProperties;
    private final SecurityProperties securityProperties;
    private final LoginThrottleService loginThrottleService;
    private final PhoneVerifyLogMapper phoneVerifyLogMapper;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final AuthService self;

    /** AU-149：登录成功即视为对当期隐私政策的同意，落 user_consent_log（幂等留痕）。 */
    private final UserConsentLogService userConsentLogService;

    /**
     * P1-10：按用户吊销会话（改密/重置/封禁/注销时 bump 纪元）。
     *
     * <p>为什么用 setter 注入而不是构造参数：本类构造已有 16 个参数、3 处测试装配，
     * 再加一个会让所有装配点都改一遍，而它只在少数几个应急动作里用到。
     * 测试装配下为 null ⇒ {@link #bumpUserEpochQuietly} 直接跳过（等同本改动前的行为）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SessionRevocationService sessionRevocationService;

    /**
     * P1-10：bump 该用户会话纪元（失败不阻断业务动作，但记 error 日志）。
     *
     * <p>**必须在密码落库之前调用**：先 bump 后改密，若改密失败，用户只是多输一次密码；
     * 反过来若 bump 失败而密码已换，就是「密码已换、旧会话还活着」—— 那是真实风险敞口。
     */
    private void bumpUserEpochQuietly(Long userId) {
        if (sessionRevocationService == null || userId == null) {
            return;
        }
        // fail-closed：吊销失败抛 503 阻断改密/换绑等动作，不再吞异常放行旧会话。
        sessionRevocationService.bumpUserEpochQuietly(userId);
    }

    public AuthService(UserInfoMapper userInfoRepository,
                       UserAccountMapper userAccountRepository,
                       JwtService jwtService,
                       WeChatMiniAppClient weChatMiniAppClient,
                       WeChatWebOAuthClient weChatWebOAuthClient,
                       AlipayOauthClient alipayOauthClient,
                       SmsCodeService smsCodeService,
                       PasswordEncoder passwordEncoder,
                       ServerBootMarker serverBootMarker,
                       AuthProperties authProperties,
                       SecurityProperties securityProperties,
                       LoginThrottleService loginThrottleService,
                       PhoneVerifyLogMapper phoneVerifyLogMapper,
                       DistributedLockService distributedLockService,
                       UserConsentLogService userConsentLogService,
                       @Lazy AuthService self) {
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.jwtService = jwtService;
        this.weChatMiniAppClient = weChatMiniAppClient;
        this.weChatWebOAuthClient = weChatWebOAuthClient;
        this.alipayOauthClient = alipayOauthClient;
        this.smsCodeService = smsCodeService;
        this.passwordEncoder = passwordEncoder;
        this.serverBootMarker = serverBootMarker;
        this.authProperties = authProperties;
        this.securityProperties = securityProperties;
        this.loginThrottleService = loginThrottleService;
        this.phoneVerifyLogMapper = phoneVerifyLogMapper;
        this.distributedLockService = distributedLockService;
        this.userConsentLogService = userConsentLogService;
        this.self = self;
    }

    public void sendSmsCode(String phoneNumber) {
        sendSmsCode(phoneNumber, null);
    }

    /**
     * 第五轮路A：带来源 IP 发码（全局/IP 短信配额计数）。
     *
     * <p>A-1（2026-12-29）：不再 {@code requireExistingUser}——支付宝授权未开通时
     * 前端降级到手机号验证码登录，新用户此前在发码一步就被拒、整端无注册路径。
     * 防刷不靠「未注册拒发」：SmsCodeService 60s 冷却 + 每小时上限 + IP 配额，
     * 且登录失败累计达阈值后 AuthController 要求图形验证码。注册只在
     * {@link #login} 验码通过（证明手机号归属）后发生，发码本身不建档。
     */
    public void sendSmsCode(String phoneNumber, String clientIp) {
        String phone = normalizePhone(phoneNumber);
        if (!phone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        smsCodeService.sendCode(phone, clientIp);
    }

    /**
     * 运营/商户忘记密码发送短信验证码：只认 OPERATOR 账号、不再要求图形验证码
     * （短信验证码本身已有 60s 冷却 + 小时上限 + 校验失败作废兜底）。
     */
    public void sendOperatorResetSmsCode(String phoneNumber) {
        sendOperatorResetSmsCode(phoneNumber, null);
    }

    /** 第五轮路A：带来源 IP 的运营重置发码；配额超限 429 对所有号码同形，不泄漏账号存在性。 */
    public void sendOperatorResetSmsCode(String phoneNumber, String clientIp) {
        String phone = normalizePhone(phoneNumber);
        if (!phone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        // M-8：防手机号枚举——未注册/非运营号与「已发送」返回同形成功，不对外暴露账号是否存在。
        UserInfo user = userInfoRepository.findByPhoneNumber(phone).orElse(null);
        if (user == null || !OperatorAuth.isOperator(user)) {
            log.info("operator reset sms ignored: phone tail={}", phone.length() >= 4 ? phone.substring(phone.length() - 4) : "****");
            return;
        }
        smsCodeService.sendCode(phone, clientIp);
    }

    /**
     * 消费者短信登录（A-1：未注册手机号验码通过即建档，支付宝新用户降级路径）。
     * 本方法不加 {@code @Transactional}：注册建档走锁内 REQUIRES_NEW 先提交再放锁
     * （phone_number 无唯一约束，锁必须覆盖提交才防并发双建档）；存量账号路径
     * 只读 + 审计旁路，无事务依赖。运营入口 {@link #adminLogin} 不注册、照旧拒未注册号。
     */
    public LoginResponse login(LoginRequest request) {
        UserInfo user = verifySmsLoginUser(request, true);
        // 与 loginByPassword 的 P0-1 同类：消费者短信口不得给运营账号签会话，
        // 否则运营号凭短信码绕过 TOTP 直接拿到全权 token，2FA 形同虚设。
        if (OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "运营账号请使用管理端登录入口（需二次验证）");
        }
        return tokenFor(user);
    }

    /** 短信码校验共用段（消费者 login 与运营 adminLogin）：只验码、不签 token。 */
    private UserInfo verifySmsLoginUser(LoginRequest request) {
        return verifySmsLoginUser(request, false);
    }

    /**
     * @param registerIfAbsent 仅消费者入口为 true：未注册号验码通过后建消费者档
     *                         （A-1）；运营入口为 false，未注册照旧按凭证无效拒绝
     *                         且不建档（防运营号段被短信自助注册污染）。
     */
    private UserInfo verifySmsLoginUser(LoginRequest request, boolean registerIfAbsent) {
        String phone = normalizePhone(request.phoneNumber());
        String code = normalizeCode(request.code());
        if (!phone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        var existing = userInfoRepository.findByPhoneNumber(phone);
        if (existing.isEmpty()) {
            if (!registerIfAbsent) {
                // 运营入口：与改前同形（凭证无效 + 计入限流），不泄漏账号存在性
                return requireExistingUser(phone);
            }
            // 新用户：先验码证明手机号归属，再建档；码错与存量账号同形拒绝
            if (!smsCodeService.verifyCode(phone, code)) {
                throwLockedOr(phone, ApiMessages.INVALID_CODE);
            }
            loginThrottleService.clearFailures(phone);
            UserInfo created = runWithLock(smsRegisterLockKey(phone), "登录处理中，请稍后重试",
                    () -> self.createSmsConsumerIfAbsent(phone));
            auditPhoneVerify(created.getUserId(), phone, "SMS");
            return created;
        }
        UserInfo user = existing.get();
        requireLoginable(user);
        if (!smsCodeService.verifyCode(phone, code)) {
            throwLockedOr(phone, ApiMessages.INVALID_CODE);
        }
        loginThrottleService.clearFailures(phone);
        auditPhoneVerify(user.getUserId(), phone, "SMS");
        return user;
    }

    /**
     * A-1：短信注册建档（锁内调用）。REQUIRES_NEW 使建档在放锁前提交——
     * phone_number 无唯一约束，并发同号注册只能靠「锁覆盖提交 + 锁内复查」防双档。
     * 复查命中存量（并发先建/封禁/注销号）时走存量闸门，不另建新档绕过封禁。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UserInfo createSmsConsumerIfAbsent(String phone) {
        var existing = userInfoRepository.findAllByPhoneNumber(phone);
        if (!existing.isEmpty()) {
            UserInfo user = existing.get(0);
            requireLoginable(user);
            requireConsumerLogin(user);
            return user;
        }
        Long userId = userInfoRepository.nextConsumerUserId(CabinetConstants.OPERATOR_USER_ID_START);
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_CONSUMER);
        user.setPhoneNumber(phone);
        user.setName("手机用户");
        user.setVerified(false);
        userInfoRepository.save(user);

        UserAccount account = new UserAccount();
        account.setUserId(userId);
        account.setBalanceCents(0);
        userAccountRepository.save(account);
        return user;
    }

    @Transactional
    public LoginResponse loginByPassword(PasswordLoginRequest request) {
        String phone = normalizePhone(request.phoneNumber());
        if (!phone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        UserInfo user = requireExistingUser(phone);
        requireLoginable(user);
        verifyPassword(user, request.password());
        // P0-1（2026-12-04）：消费者密码登录口**不得**给运营账号签发会话。
        // 运营判据是 userId >= OPERATOR_USER_ID_START（与 realm 无关），而 adminLogin 才有
        // requireOperator + TOTP 挑战。此处缺守卫时，运营账号可打 /api/v2/auth/password-login
        // 拿到全权会话，2FA 形同虚设——实测两个运营号 TOTP 均未开启，一旦开启即刻失效。
        // 运营账号必须走 adminLogin（TOTP 未开启时也由它给出明确引导）。
        if (OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "运营账号请使用管理端登录入口（需二次验证）");
        }
        loginThrottleService.clearFailures(phone);
        return tokenFor(user);
    }

    /** 运营后台登录：拒绝消费者账号；开启 TOTP 的账号走与密码登录一致的 2FA 流程（H22）。 */
    @Transactional
    public LoginResponse adminLogin(LoginRequest request) {
        // 不再先签全权 token 再丢弃换 challenge：验码后先判运营/TOTP 再决定签什么
        UserInfo user = verifySmsLoginUser(request);
        requireOperator(user);
        requireActiveAccount(user.getUserId());
        if (user.isTotpEnabled()) {
            String challenge = jwtService.createTwoFactorChallengeToken(user.getUserId());
            return new LoginResponse(challenge, user.getUserId(), 300L,
                    serverBootMarker.epochMillis(), authProperties.cookieEnabled(), true, false);
        }
        return tokenFor(user);
    }

    @Transactional
    public LoginResponse adminLoginByPassword(PasswordLoginRequest request) {
        String phone = normalizePhone(request.phoneNumber());
        if (!phone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        UserInfo user = requireExistingUser(phone);
        verifyPassword(user, request.password());
        requireOperator(user);
        requireActiveAccount(user.getUserId());
        loginThrottleService.clearFailures(phone);
        if (user.isTotpEnabled()) {
            String challenge = jwtService.createTwoFactorChallengeToken(user.getUserId());
            return new LoginResponse(challenge, user.getUserId(), 300L,
                    serverBootMarker.epochMillis(), authProperties.cookieEnabled(), true, false);
        }
        return tokenFor(user);
    }

    /** 2FA 校验通过后完成登录：不重新验证密码，仅确认账号可用并签发正式 token。 */
    @Transactional
    public LoginResponse finalizeTwoFactorLogin(Long userId) {
        requireActiveAccount(userId);
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        requireOperator(user);
        if (!user.isTotpEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "双因子认证未启用，请重新登录");
        }
        return tokenFor(user);
    }

    /** 运营/商户忘记密码：短信验证码校验后重置（不要求图形验证码）。 */
    @Transactional
    public void adminResetPassword(AdminPasswordResetRequest request) {
        String phone = normalizePhone(request.phoneNumber());
        if (!phone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        String newPassword = request.newPassword();
        // CB-021：原仅查长度，统一走 PasswordPolicy（须同时含字母和数字；不锁存量）
        PasswordPolicy.validate(newPassword);
        UserInfo user = requireExistingUser(phone);
        requireOperator(user);
        requireActiveAccount(user.getUserId());
        if (!smsCodeService.verifyCode(phone, request.smsCode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_CODE);
        }
        runWithUserAccountLock(user.getUserId(), () -> {
            UserInfo locked = userInfoRepository.findByIdForUpdate(user.getUserId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
            // P1-10：先 bump 会话纪元（该用户全部旧 token 立即失效），再落新密码
            bumpUserEpochQuietly(user.getUserId());
            locked.setPasswordHash(passwordEncoder.encode(newPassword));
            // 短信重置的密码由用户本人自选，视为已完成首登改密，避免登录后再次被强制改密
            locked.setMustChangePassword(false);
            userInfoRepository.save(locked);
            auditPhoneVerify(locked.getUserId(), phone, "SMS_RESET");
            return null;
        });
    }

    /**
     * 商户端自助改密（CB-050 扩展，2026-10-16）：须携带当前密码；新密码 6-64 位且不得与旧密码相同。
     * 与登录同界（realm=ADMIN），复用登录节流锁防爆破。
     */
    public void changeOwnPassword(Long userId, String oldPassword, String newPassword) {
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        verifyPassword(user, oldPassword);
        // AU-142（批次 10）：自助改密此前漏走 PasswordPolicy——管理员重置路径（:177）有校验，
        // 自助路径没有 ⇒ 商户可把密码改成纯数字弱密（CB-050 新路径绕开 CB-021 收口）。
        PasswordPolicy.validate(newPassword);
        if (newPassword == null || newPassword.length() < 6 || newPassword.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新密码长度须为 6-64 位");
        }
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新密码不能与当前密码相同");
        }
        runWithUserAccountLock(userId, () -> {
            UserInfo locked = userInfoRepository.findByIdForUpdate(userId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
            // P1-10：同上 —— 改密是「账号可能已被接管」的应急动作
            bumpUserEpochQuietly(userId);
            locked.setPasswordHash(passwordEncoder.encode(newPassword));
            // 首登强制改密：改密成功即解除待改密态（bump epoch 已作废带 mc 的旧 token）
            locked.setMustChangePassword(false);
            userInfoRepository.save(locked);
            auditPhoneVerify(userId, locked.getPhoneNumber(), "PASSWORD_CHANGE");
            return null;
        });
    }

    /** 微信小程序 wx.login：code2Session / 手机号解密在事务外；建档/登录走短事务。 */
    public LoginResponse wxLogin(WxLoginRequest request) {
        var session = weChatMiniAppClient.code2Session(request.code(), MiniAppTarget.CONSUMER);
        return self.loginOrCreateByOpenId(session.openId(), resolveWxPhoneNumber(request));
    }

    /**
     * C13：绑定手机号必须来自服务端 getuserphonenumber 换取，不信任客户端明文
     * （否则知手机号即可接管既有账号）。phoneCode 为空且 dev mock 开启时，
     * 允许沿用请求体 phoneNumber 联调；mock 关闭时提供手机号必须携带授权码。
     */
    private String resolveWxPhoneNumber(WxLoginRequest request) {
        String phoneCode = request.phoneCode();
        if (phoneCode != null && !phoneCode.isBlank()) {
            String phone = weChatMiniAppClient.getPhoneNumber(phoneCode.trim(), MiniAppTarget.CONSUMER);
            if (phone == null || phone.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
            }
            return phone;
        }
        if (request.phoneNumber() != null && !request.phoneNumber().isBlank()) {
            if (securityProperties.mockEnabled()) {
                return request.phoneNumber();
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "需提供手机号授权码");
        }
        return null;
    }

    /**
     * H5 微信网页授权：OAuth 换 openid 在事务外。
     * <p>AU-136（2026-10-18 审计 P0）：客户端明文 phoneNumber 不得作为 openid 绑定依据——
     * 旧实现未绑定时按该手机号 {@code requireExistingUser} 直接绑库签发正式 token，
     * 持合法 OAuth code + 受害者手机号即可接管任意账号（含运营号段）。H5 OAuth 无
     * phoneCode 快捷授权能力，故：生产（mock 关）完全忽略客户端手机号，未绑定走
     * {@code createWxConsumer} 游客建号（与 C 端 wx-login 未绑定语义一致）；
     * 仅 dev mock 开启时保留明文绑定供联调（与 {@link #resolveWxPhoneNumber} 的 mock 门对齐）。
     */
    public LoginResponse wxH5Login(String code, String phoneNumber) {
        var session = weChatWebOAuthClient.webCode2Session(code);
        String trustedPhone = securityProperties.mockEnabled() ? phoneNumber : null;
        return self.loginOrCreateByOpenId(session.openId(), trustedPhone);
    }

    /** 支付宝授权换 userId 在事务外；建档/登录走短事务。 */
    public LoginResponse alipayLogin(AlipayLoginRequest request) {
        String alipayUserId = alipayOauthClient.resolveUserId(request.authCode());
        return self.completeAlipayLogin(alipayUserId);
    }

    @Transactional
    public LoginResponse completeAlipayLogin(String alipayUserId) {
        return runWithAlipayUserLock(alipayUserId, () -> {
            var byAlipay = userInfoRepository.findByAlipayUserId(alipayUserId);
            if (byAlipay.isPresent()) {
                requireLoginable(byAlipay.get());
                requireConsumerLogin(byAlipay.get());
                return tokenFor(byAlipay.get());
            }
            return tokenFor(createAlipayConsumer(alipayUserId));
        });
    }

    @Transactional
    public LoginResponse loginOrCreateByOpenId(String openId, String phoneNumber) {
        return runWithWxOpenIdLock(openId, () -> {
            var byOpenId = userInfoRepository.findByWxOpenId(openId);
            String phone = phoneNumber != null ? normalizePhone(phoneNumber) : "";
            if (!phone.isBlank() && !phone.matches(V_1_D_10)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
            }
            if (byOpenId.isPresent()) {
                UserInfo byOpenIdUser = byOpenId.get();
                requireLoginable(byOpenIdUser);
                requireConsumerLogin(byOpenIdUser);
                return tokenFor(bindAuthorizedPhone(byOpenIdUser, phone));
            }
            if (!phone.isBlank()) {
                UserInfo user = requireExistingUser(phone);
                UserInfo locked = userInfoRepository.findByIdForUpdate(user.getUserId())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
                requireLoginable(locked);
                // 运营手机号不得经微信授权绑 openid 并签会话（绕 TOTP）；先拒再绑
                requireConsumerLogin(locked);
                locked.setWxOpenId(openId);
                userInfoRepository.save(locked);
                return tokenFor(locked);
            }
            return tokenFor(createWxConsumer(openId));
        });
    }

    /**
     * MA-371（2026-11-20 真机验收）：既有 openid 账号 + 本次一键授权手机号 ⇒ 补绑。
     *
     * <p>缺陷成因：{@link #loginOrCreateByOpenId} 在 openid 已存在时直接 {@code tokenFor} 返回，
     * 而 {@link #resolveWxPhoneNumber} 已用 phoneCode 向微信换出了真实手机号——该值被整段丢弃，
     * 于是用户「登录时点了手机号授权」，进个人中心依旧显示「登录手机号未绑定」
     *（库里仍是游客占位符 {@code wx{userId}}，前端按非 11 位手机号判未绑定）。
     *
     * <p>边界（不做静默账号合并）：
     * <ul>
     *   <li>未授权手机号 ⇒ 原样返回；</li>
     *   <li>已有真实手机号且与本次相同 ⇒ 幂等返回；</li>
     *   <li>已有真实手机号但与本次不同 ⇒ <b>不换绑</b>（换绑=账号所有权变更，须独立入口+风控）；</li>
     *   <li>本次手机号已被其他 userId 占用 ⇒ 409，禁止抢占（否则撞 idx_user_phone 或产生双账号歧义）；</li>
     *   <li>仅 {@code wx{id}}/{@code ali{id}} 占位符 ⇒ 覆盖为真实手机号并落 phone_verify_log。</li>
     * </ul>
     *
     * <p>注：不透传 {@code verified}——该字段是实名二要素结果（见 AccountService#doVerifyIdentity），
     * 手机号授权不等于实名认证。
     */
    private UserInfo bindAuthorizedPhone(UserInfo bound, String phone) {
        if (phone.isBlank() || phone.equals(bound.getPhoneNumber())
                || isRealPhoneNumber(bound.getPhoneNumber())) {
            return bound;
        }
        // 占用锁与注册/换绑/建号统一：此前微信补绑无锁，可与短信注册并发双占同号。
        return runWithLock(PhoneOccupancyLockKeys.of(phone), "绑定处理中，请稍后重试",
                () -> doBindAuthorizedPhone(bound, phone));
    }

    private UserInfo doBindAuthorizedPhone(UserInfo bound, String phone) {
        if (isRealPhoneNumber(bound.getPhoneNumber())) {
            // 已有真实手机号：不静默换绑，仅本次登录照常放行
            return bound;
        }
        var owner = userInfoRepository.findByPhoneNumber(phone);
        if (owner.isPresent() && !owner.get().getUserId().equals(bound.getUserId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该手机号已绑定其他账号，请用手机号登录");
        }
        UserInfo locked = userInfoRepository.findByIdForUpdate(bound.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        // 并发补齐：拿到行锁后复判，避免两个 openid 账号同时抢占同一手机号
        if (isRealPhoneNumber(locked.getPhoneNumber())) {
            return locked;
        }
        locked.setPhoneNumber(phone);
        userInfoRepository.save(locked);
        // channel 取值口径见 V224：SMS|SMS_RESET|WECHAT|ALIPAY
        auditPhoneVerify(locked.getUserId(), phone, "WECHAT");
        return locked;
    }

    /** 真实手机号（11 位、1 开头）；wx{id}/ali{id} 游客占位符一律为 false。 */
    private static boolean isRealPhoneNumber(String phone) {
        return phone != null && phone.matches(V_1_D_10);
    }

    // ── V604 手机号换绑 ────────────────────────────────────────────────────
    // 旧号所有权证明二选一：旧号短信验证码，或微信 getPhoneNumber 授权码经服务端
    // 换取的手机号等于旧号（现成 WeChatMiniAppClient#getPhoneNumber，非客户端明文）；
    // 新号始终短信验证码。新号已占用拒绝并提示客服合并（不做静默账号合并）。
    // 成功后 bump 会话纪元作废全部旧会话，并签发新 token 供当前端继续使用。

    /** 换绑发码：OLD 发当前绑定号，NEW 先查占用/合法性再发新号（不给已占用号发码）。 */
    public void sendPhoneRebindCode(Long userId, PhoneRebindSendCodeRequest body) {
        UserInfo user = requireRebindableConsumer(userId);
        if ("OLD".equals(body.target())) {
            smsCodeService.sendCode(user.getPhoneNumber());
            return;
        }
        String newPhone = normalizePhone(body.newPhone());
        requireNewPhoneAvailable(user, newPhone);
        smsCodeService.sendCode(newPhone);
    }

    /** 换绑入口（非事务）：微信授权码换号在事务外，落库走 self 代理短事务 + 新号分布式锁。 */
    public LoginResponse rebindPhone(Long userId, PhoneRebindRequest body) {
        UserInfo user = requireRebindableConsumer(userId);
        String newPhone = normalizePhone(body.newPhone());
        requireNewPhoneAvailable(user, newPhone);
        String wxPhone = null;
        if (body.wxPhoneCode() != null && !body.wxPhoneCode().isBlank()) {
            wxPhone = normalizePhone(
                    weChatMiniAppClient.getPhoneNumber(body.wxPhoneCode().trim(), MiniAppTarget.CONSUMER));
            if (!user.getPhoneNumber().equals(wxPhone)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "微信授权手机号与当前绑定手机号不一致，无法作为旧号证明");
            }
        } else if (body.oldCode() == null || body.oldCode().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "请提供旧手机号验证码或微信手机号授权");
        }
        boolean wxProved = wxPhone != null;
        return runWithLock(PhoneOccupancyLockKeys.of(newPhone), "换绑处理中，请稍后重试",
                () -> self.doRebindPhone(userId, body, newPhone, wxProved));
    }

    @Transactional
    public LoginResponse doRebindPhone(Long userId, PhoneRebindRequest body,
                                       String newPhone, boolean wxProved) {
        UserInfo locked = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        requireLoginable(locked);
        String oldPhone = locked.getPhoneNumber();
        if (!isRealPhoneNumber(oldPhone)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前账号未绑定真实手机号，请先完成手机号绑定");
        }
        // 锁内复查占用（phone_number 无唯一约束，靠新号分布式锁 + 本复查防并发抢占）
        requireNewPhoneAvailable(locked, newPhone);
        if (!wxProved && !smsCodeService.verifyCode(oldPhone, normalizeCode(body.oldCode()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "旧手机号验证码不正确或已过期");
        }
        if (!smsCodeService.verifyCode(newPhone, normalizeCode(body.newCode()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新手机号验证码不正确或已过期");
        }
        // 先 bump 纪元作废全部旧会话，再落新号（与改密同序，见 bumpUserEpochQuietly）
        bumpUserEpochQuietly(userId);
        locked.setPhoneNumber(newPhone);
        userInfoRepository.save(locked);
        // 换绑审计：phone_verify_log 记新号 + PHONE_REBIND 渠道（强制落库，失败随事务回滚）
        PhoneVerifyLog audit = new PhoneVerifyLog();
        audit.setUserId(userId);
        audit.setPhone(newPhone);
        audit.setChannel("PHONE_REBIND");
        audit.setVerifiedAt(java.time.Instant.now());
        phoneVerifyLogMapper.insert(audit);
        log.info("phone rebind userId={} oldTail={} newTail={} wxProved={}", userId,
                oldPhone.substring(oldPhone.length() - 4),
                newPhone.substring(newPhone.length() - 4), wxProved);
        return tokenFor(locked);
    }

    // ── A5 首次绑定手机号 ────────────────────────────────────────────────
    // 静默建档账号（wx{id}/ali{id} 占位号）此前无正式绑号入口：短信登录发码要求
    // 手机号已是既有账号（requireExistingUser），换绑又要求已有真实号，两头堵死。
    // 本入口只认登录态主体：占位号 + 新号所有权证明（短信验证码，或微信
    // getPhoneNumber 授权码服务端换号，C13 不信客户端明文）。已占用一律拒绝并
    // 提示客服合并，不做静默账号合并（与换绑同口径）；首次绑定不作废会话。

    /** 首次绑号发码：先查占位态与占用再发（不给已占用号发码）；频控走 SmsCodeService。 */
    public void sendPhoneBindCode(Long userId, PhoneBindSendCodeRequest body) {
        UserInfo user = requireBindableConsumer(userId);
        String phone = normalizePhone(body.phone());
        requireBindPhoneAvailable(user, phone);
        smsCodeService.sendCode(phone);
    }

    /** 首次绑号入口（非事务）：微信授权码换号在事务外，落库走 self 代理短事务 + 手机号分布式锁。 */
    public void bindPhone(Long userId, PhoneBindRequest body) {
        UserInfo user = requireBindableConsumer(userId);
        boolean wxProved = body.wxPhoneCode() != null && !body.wxPhoneCode().isBlank();
        String phone;
        if (wxProved) {
            phone = normalizePhone(
                    weChatMiniAppClient.getPhoneNumber(body.wxPhoneCode().trim(), MiniAppTarget.CONSUMER));
        } else {
            phone = normalizePhone(body.phone());
            if (body.code() == null || body.code().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "请填写短信验证码或使用微信手机号授权");
            }
        }
        requireBindPhoneAvailable(user, phone);
        runWithLock(PhoneOccupancyLockKeys.of(phone), "绑定处理中，请稍后重试",
                () -> {
                    self.doBindPhone(userId, phone, wxProved ? null : normalizeCode(body.code()));
                    return null;
                });
    }

    @Transactional
    public void doBindPhone(Long userId, String phone, String smsCode) {
        UserInfo locked = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        requireLoginable(locked);
        if (isRealPhoneNumber(locked.getPhoneNumber())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前账号已绑定手机号，如需变更请使用更换手机号");
        }
        // 锁内复查占用（phone_number 无唯一约束，靠手机号分布式锁 + 本复查防并发抢占）
        requireBindPhoneAvailable(locked, phone);
        if (smsCode != null && !smsCodeService.verifyCode(phone, smsCode)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "验证码不正确或已过期");
        }
        locked.setPhoneNumber(phone);
        userInfoRepository.save(locked);
        // 绑定审计：phone_verify_log 渠道口径见 V224（SMS|WECHAT）；强制落库，失败随事务回滚
        PhoneVerifyLog audit = new PhoneVerifyLog();
        audit.setUserId(userId);
        audit.setPhone(phone);
        audit.setChannel(smsCode != null ? "SMS" : "WECHAT");
        audit.setVerifiedAt(java.time.Instant.now());
        phoneVerifyLogMapper.insert(audit);
        log.info("phone bind userId={} tail={} wxProved={}", userId,
                phone.substring(phone.length() - 4), smsCode == null);
    }

    private UserInfo requireBindableConsumer(Long userId) {
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        requireLoginable(user);
        if (OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "运营/商户账号手机号请联系管理员变更");
        }
        if (isRealPhoneNumber(user.getPhoneNumber())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前账号已绑定手机号，如需变更请使用更换手机号");
        }
        return user;
    }

    private void requireBindPhoneAvailable(UserInfo user, String phone) {
        if (!phone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        boolean occupied = userInfoRepository.findAllByPhoneNumber(phone).stream()
                .anyMatch(other -> !other.getUserId().equals(user.getUserId()));
        if (occupied) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该手机号已绑定其他账号，无法直接绑定，请用手机号登录或联系客服协助合并账号");
        }
    }

    private UserInfo requireRebindableConsumer(Long userId) {
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        requireLoginable(user);
        if (OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "运营/商户账号手机号请联系管理员变更");
        }
        if (!isRealPhoneNumber(user.getPhoneNumber())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前账号未绑定真实手机号，请先完成手机号绑定");
        }
        return user;
    }

    private void requireNewPhoneAvailable(UserInfo user, String newPhone) {
        if (!newPhone.matches(V_1_D_10)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_PHONE);
        }
        if (newPhone.equals(user.getPhoneNumber())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新手机号与当前绑定手机号相同");
        }
        boolean occupied = userInfoRepository.findAllByPhoneNumber(newPhone).stream()
                .anyMatch(other -> !other.getUserId().equals(user.getUserId()));
        if (occupied) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该手机号已绑定其他账号，无法直接换绑，请联系客服协助合并账号");
        }
    }

    private UserInfo createWxConsumer(String openId) {
        var existing = userInfoRepository.findByWxOpenId(openId);
        if (existing.isPresent()) {
            return existing.get();
        }
        Long userId = userInfoRepository.nextConsumerUserId(CabinetConstants.OPERATOR_USER_ID_START);
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_CONSUMER);
        user.setPhoneNumber("wx" + userId);
        user.setName("微信用户");
        user.setVerified(false);
        user.setWxOpenId(openId);
        userInfoRepository.save(user);

        UserAccount account = new UserAccount();
        account.setUserId(userId);
        account.setBalanceCents(0);
        userAccountRepository.save(account);
        return user;
    }

    private UserInfo createAlipayConsumer(String alipayUserId) {
        var existing = userInfoRepository.findByAlipayUserId(alipayUserId);
        if (existing.isPresent()) {
            // 纵深防御：与 completeAlipayLogin 已有账号路径同闸（禁用/运营账号不签会话）
            requireLoginable(existing.get());
            requireConsumerLogin(existing.get());
            return existing.get();
        }
        Long userId = userInfoRepository.nextConsumerUserId(CabinetConstants.OPERATOR_USER_ID_START);
        UserInfo user = new UserInfo();
        user.setUserId(userId);
        user.setAccountType(CabinetConstants.ACCOUNT_TYPE_CONSUMER);
        user.setPhoneNumber("ali" + userId);
        user.setName("支付宝用户");
        user.setVerified(false);
        user.setAlipayUserId(alipayUserId);
        // CONCURRENCY: 首次登录去重由唯一索引 uk_user_alipay_user_id 兜底（并发重复插入=唯一键冲突，不会双账号）
        userInfoRepository.save(user);

        UserAccount account = new UserAccount();
        account.setUserId(userId);
        account.setBalanceCents(0);
        userAccountRepository.save(account);
        return user;
    }

    private UserInfo requireExistingUser(String phone) {
        return userInfoRepository.findByPhoneNumber(phone)
                .orElseThrow(() -> {
                    // 防枚举：未注册与密码错误统一凭证无效，并计入限流
                    String locked = loginThrottleService.recordFailure(phone).orElse(null);
                    if (locked != null) {
                        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, locked);
                    }
                    return new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_CREDENTIALS);
                });
    }

    private void verifyPassword(UserInfo user, String rawPassword) {
        String hash = user.getPasswordHash();
        if (hash == null || hash.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.CREDENTIAL_NOT_SET);
        }
        if (rawPassword == null || !passwordEncoder.matches(rawPassword, hash)) {
            throwLockedOr(user.getPhoneNumber(), ApiMessages.INVALID_CREDENTIALS);
        }
    }

    private void throwLockedOr(String phone, String fallbackMessage) {
        String locked = loginThrottleService.recordFailure(phone).orElse(null);
        if (locked != null) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, locked);
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fallbackMessage);
    }

    private static void requireOperator(UserInfo user) {
        if (!OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.CONSUMER_CANNOT_USE_ADMIN);
        }
    }

    /** 消费者入口（短信/微信/支付宝）不得给运营账号签会话，否则绕过 TOTP（P0-1 同类）。 */
    private static void requireConsumerLogin(UserInfo user) {
        if (OperatorAuth.isOperator(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "运营账号请使用管理端登录入口（需二次验证）");
        }
    }

    /**
     * DC-10（2026-10-19 拍板：登录不校验 status 是缺口，不是「靠风控黑名单」的设计）：
     * status 是登录闸门——INACTIVE=运营封禁、DELETED=已注销（AU-149 匿名化），一律拒绝登录。
     * 消费者短信/密码/微信 openid/支付宝各登录路径统一走这里；运营台登录路径的
     * {@link #requireActiveAccount} 同源。风控黑名单是叠加层，与本闸门互斥不冲突。
     */
    private static void requireLoginable(UserInfo user) {
        String status = user.getStatus();
        if (status != null
                && ("INACTIVE".equalsIgnoreCase(status) || "DELETED".equalsIgnoreCase(status))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.ACCOUNT_DISABLED);
        }
    }

    private void requireActiveAccount(long userId) {
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        requireLoginable(user);
    }

    private LoginResponse tokenFor(UserInfo user) {
        return tokenFor(user, null);
    }

    /**
     * @param sessionStart P1-9：会话起点。{@code null} = 全新登录；refresh 必须传原 token 的 sst，
     *                     否则新 token 的 sst 会被重置成「现在」，绝对会话上限永远撞不到。
     */
    private LoginResponse tokenFor(UserInfo user, java.time.Instant sessionStart) {
        // AU-149：同意留痕走旁路（失败不阻断登录），DB 层 (user_id, type, version) 幂等
        userConsentLogService.recordPrivacyConsent(user.getUserId());
        boolean mustChange = user.isMustChangePassword();
        String token = jwtService.createToken(user.getUserId(),
                OperatorAuth.resolveAccountType(user), sessionStart, mustChange);
        return new LoginResponse(token, user.getUserId(), jwtService.getExpirationSeconds(),
                serverBootMarker.epochMillis(), authProperties.cookieEnabled(), false, mustChange);
    }

    private void auditPhoneVerify(Long userId, String phone, String channel) {
        try {
            PhoneVerifyLog log = new PhoneVerifyLog();
            log.setUserId(userId);
            log.setPhone(phone);
            log.setChannel(channel);
            log.setVerifiedAt(java.time.Instant.now());
            phoneVerifyLogMapper.insert(log);
        } catch (Exception ignored) {
            // 审计失败不阻断登录
        }
    }

    public long currentServerBootEpoch() {
        return serverBootMarker.epochMillis();
    }

    /** 在 token 仍有效时续期（滑动过期，活跃用户不中断操作） */
    public LoginResponse refreshSession(Long userId) {
        return refreshSession(userId, null);
    }

    /**
     * P1-9：续期并**继承会话起点**。
     *
     * @param sessionStart 来自原 token 的 {@code sst}；传 null 会让 sst 重置成「现在」，
     *                     使绝对会话上限失效 —— 调用方（AuthController.refresh）必须传。
     */
    @Transactional(readOnly = true)
    public LoginResponse refreshSession(Long userId, java.time.Instant sessionStart) {
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, ApiMessages.INVALID_TOKEN));
        // H23：已停用账号不得续期，与登录路径同门槛
        requireActiveAccount(user.getUserId());
        return tokenFor(user, sessionStart);
    }

    private static String normalizePhone(String phone) {
        if (phone == null) {
            return "";
        }
        return phone.replaceAll("\\s", "");
    }

    private static String normalizeCode(String code) {
        if (code == null) {
            return "";
        }
        return code.trim();
    }

    static String wxOpenIdLockKey(String openId) {
        return "auth:wx-openid:" + openId;
    }

    static String alipayUserLockKey(String alipayUserId) {
        return "auth:alipay:" + alipayUserId;
    }

    static String smsRegisterLockKey(String phone) {
        return PhoneOccupancyLockKeys.of(phone);
    }

    private <T> T runWithWxOpenIdLock(String openId, Supplier<T> action) {
        return runWithLock(wxOpenIdLockKey(openId), "登录处理中，请稍后重试", action);
    }

    private <T> T runWithAlipayUserLock(String alipayUserId, Supplier<T> action) {
        return runWithLock(alipayUserLockKey(alipayUserId), "登录处理中，请稍后重试", action);
    }

    private <T> T runWithUserAccountLock(long userId, Supplier<T> action) {
        return runWithLock(AccountService.userAccountLockKey(userId), "账号处理中，请稍后重试", action);
    }

    private <T> T runWithLock(String lockKey, String busyMessage, Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, busyMessage);
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }
}

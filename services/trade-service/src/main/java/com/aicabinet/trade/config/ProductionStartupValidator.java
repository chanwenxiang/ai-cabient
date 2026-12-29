package com.aicabinet.trade.config;

import com.aicabinet.common.security.InternalApiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class ProductionStartupValidator {

    private static final Logger log = LoggerFactory.getLogger(ProductionStartupValidator.class);
    private static final String DEV_JWT_SECRET = "ai-cabinet-dev-secret-key-32bytes!!";
    private static final String DEV_INTERNAL_KEY = "dev-internal-key-change-me";
    /** application.yml / docker-compose 本地默认库密码，prod/staging 必须覆盖。 */
    private static final String DEV_DATASOURCE_PASSWORD = "aicabinet";

    // AU-074：示例模板的占位值（≠dev 默认且长度达标）曾能过全部密钥门禁——忘改=公开已知密钥上生产。
    // 只按前缀判定（小写），不误杀恰含 "change"/"your" 子串的真实随机串。
    private static final String[] PLACEHOLDER_PREFIXES = {
            "change-me", "change_me", "changeme", "changeto", "change-to",
            "replace-me", "replace_me", "placeholder", "your-", "your_", "wxyour", "xxx"
    };

    private final Environment environment;
    private final SecurityProperties securityProperties;
    private final StagingProperties stagingProperties;
    private final InternalApiProperties internalApiProperties;
    private final AuthProperties authProperties;
    private final WeChatPayProperties weChatPayProperties;
    private final WeChatMiniAppProperties weChatMiniAppProperties;
    private final MinioProperties minioProperties;
    private final CorsProperties corsProperties;
    private final ProfitSharingProperties profitSharingProperties;
    private final PayScoreProperties payScoreProperties;
    private final ReconciliationProperties reconciliationProperties;
    private final CheckoutProperties checkoutProperties;
    private final LineWithdrawProperties lineWithdrawProperties;
    private final MerchantWithdrawProperties merchantWithdrawProperties;
    private final IdentityVerifyProperties identityVerifyProperties;
    private final AlipayProperties alipayProperties;
    private final AlipayMiniProperties alipayMiniProperties;

    public ProductionStartupValidator(Environment environment,
                                      SecurityProperties securityProperties,
                                      StagingProperties stagingProperties,
                                      InternalApiProperties internalApiProperties,
                                      AuthProperties authProperties,
                                      WeChatPayProperties weChatPayProperties,
                                      WeChatMiniAppProperties weChatMiniAppProperties,
                                      MinioProperties minioProperties,
                                      CorsProperties corsProperties,
                                      ProfitSharingProperties profitSharingProperties,
                                      PayScoreProperties payScoreProperties,
                                      ReconciliationProperties reconciliationProperties,
                                      CheckoutProperties checkoutProperties,
                                      LineWithdrawProperties lineWithdrawProperties,
                                      MerchantWithdrawProperties merchantWithdrawProperties,
                                      IdentityVerifyProperties identityVerifyProperties,
                                      AlipayProperties alipayProperties,
                                      AlipayMiniProperties alipayMiniProperties) {
        this.environment = environment;
        this.securityProperties = securityProperties;
        this.stagingProperties = stagingProperties;
        this.internalApiProperties = internalApiProperties;
        this.authProperties = authProperties;
        this.weChatPayProperties = weChatPayProperties;
        this.weChatMiniAppProperties = weChatMiniAppProperties;
        this.minioProperties = minioProperties;
        this.corsProperties = corsProperties;
        this.profitSharingProperties = profitSharingProperties;
        this.payScoreProperties = payScoreProperties;
        this.reconciliationProperties = reconciliationProperties;
        this.checkoutProperties = checkoutProperties;
        this.lineWithdrawProperties = lineWithdrawProperties;
        this.merchantWithdrawProperties = merchantWithdrawProperties;
        this.identityVerifyProperties = identityVerifyProperties;
        this.alipayProperties = alipayProperties;
        this.alipayMiniProperties = alipayMiniProperties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void validateProductionConfig() {
        if (!isStrictProfile()) {
            warnNonStrictProfile();
            return;
        }
        rejectMockFlagsInStrictProfile();
        rejectSpringdocInStrictProfile();
        rejectWeakXxlJobAccessToken();
        requireSecret(authProperties.jwtSecret(), DEV_JWT_SECRET, "JWT_SECRET / aicabinet.auth.jwt-secret");
        requireSecret(internalApiProperties.key(), DEV_INTERNAL_KEY, "INTERNAL_API_KEY / aicabinet.internal-api.key");
        // VISION_API_KEY 强密钥检查已随旧云识别链退役删除（2026-10-11 批5/收尾）——消费方 VisionServiceClient 已不存在
        rejectDefaultDatasourcePassword();
        // AU-177（批次 10，纵深加固）：演示号段清除依赖 seed_env='none'（V344）。正常由
        // application-prod.yml 硬编码保证；此处校验防有人改动 profile 文件或以 env 覆盖
        // 把 seed_env 拉回 local/demo 而演示超管（13900000001/123456）带全家当上生产。
        // 键序：yml 嵌套键 aicabinet.seed_env（application-prod.yml 硬编码 none）→ SEED_ENV env 覆盖 → 缺省按 none
        String seedEnv = environment.getProperty("aicabinet.seed_env");
        if (seedEnv == null) {
            seedEnv = environment.getProperty("SEED_ENV");
        }
        if (seedEnv == null) {
            seedEnv = "none";
        }
        if (!"none".equalsIgnoreCase(seedEnv)) {
            throw new IllegalStateException(
                    "Production/staging requires SEED_ENV=none (got '" + seedEnv + "'): demo accounts would remain active");
        }
        // 2026-10-20：短信通道双轨化——webhook 网关或阿里云四件套（SMS_PROVIDER=aliyun/auto）
        // 任一配好即放行；两者皆缺仍 fail-closed。原 webhook-only 口径会把「已配齐阿里云、
        // 故意不再要求 webhook」的合法生产配置拦成启动失败（2026-10-20 生产实证）。
        if (!authProperties.sms().hasWebhook() && !authProperties.sms().hasAliyun()) {
            throw new IllegalStateException(
                    "Production/staging requires an SMS channel: set SMS_WEBHOOK_URL "
                            + "(aicabinet.auth.sms.webhook-url) or SMS_ALIYUN_* with SMS_PROVIDER=aliyun/auto");
        }
        validateSmsMockCode();
        validateCookieSecurity();
        rejectDefaultMinioCredentials();
        validateCorsOriginsInProd();
        if (isStagingProfile()) {
            validateStagingProfile();
        } else {
            validateProductionProfile();
        }
        log.info("{} configuration validated", isStagingProfile() ? "Staging" : "Production");
    }

    private void warnNonStrictProfile() {
        if (securityProperties.mockEnabled()) {
            log.warn("Running with mock-enabled=true (dev/demo). Settlement mock is NOT production accuracy; "
                    + "mock/low-conf/gravity-mismatch routes to need_review.");
        }
        if (checkoutProperties.balanceOnly()) {
            log.info("CHECKOUT_BALANCE_ONLY=true — settlement uses wallet balance only (no live WeChat charge required).");
        }
        warnDevDemoSecrets();
        warnAlipayIncompleteInNonStrict();
    }

    /** A-1：dev/test 开了支付宝却配不全时告警，避免误以为授权可用（mock 建档除外）。 */
    private void warnAlipayIncompleteInNonStrict() {
        if (securityProperties.mockEnabled()) {
            return;
        }
        if (alipayProperties.enabled() && !alipayProperties.isConfigured()) {
            log.warn("ALIPAY_ENABLED=true 但支付宝配置不全（appId/私钥/网关/三份证书路径）——"
                    + "支付宝授权暂未开通，登录页只走手机号验证码；补齐前不要对外宣称支付宝登录可用");
        } else if (alipayProperties.enabled() && !alipayProperties.certificateFilesPresent()) {
            log.warn("ALIPAY_ENABLED=true 但证书文件缺失/不可读：{}——支付宝授权暂未开通，"
                    + "登录页只走手机号验证码", alipayProperties.missingCertificateConfigItems());
        }
        if (alipayMiniProperties.enabled() && !alipayMiniProperties.isConfigured()) {
            log.warn("ALIPAY_MP_ENABLED=true 但 ALIPAY_MP_APP_ID 未配——支付宝小程序支付 fail-closed");
        }
    }

    private void rejectMockFlagsInStrictProfile() {
        if (securityProperties.mockEnabled()) {
            throw new IllegalStateException("Production/staging profile cannot run with aicabinet.security.mock-enabled=true");
        }
        if (lineWithdrawProperties.mockEnabled()) {
            throw new IllegalStateException(
                    "Production/staging profile cannot run with aicabinet.line-withdraw.mock-enabled=true (mock payouts)");
        }
        if (merchantWithdrawProperties.mockEnabled()) {
            throw new IllegalStateException(
                    "Production/staging profile cannot run with aicabinet.merchant-withdraw.mock-enabled=true (mock payouts)");
        }
        // 生产禁止对账 mock（staging 仍允许 soak）；避免假账单混入正式对账
        if (isProdProfile() && reconciliationProperties.mockEnabled()) {
            throw new IllegalStateException(
                    "Production profile cannot run with RECON_MOCK_ENABLED=true / aicabinet.reconciliation.mock-enabled=true");
        }
    }

    /** 第11轮：strict profile 禁止 SpringDoc/Swagger（无鉴权暴露全部接口结构）；
     *  prod/staging profile 文件已显式关闭，此处防 env 显式覆盖开启。
     *  残余：自定义 strict profile（如 uat）若不带关闭配置，springdoc 默认开启，
     *  须在该 profile 文件同样关闭（未设≠关闭的 fail-closed 化会误杀存量单测桩，待立项）。 */
    private void rejectSpringdocInStrictProfile() {
        boolean apiDocs = "true".equalsIgnoreCase(environment.getProperty("springdoc.api-docs.enabled"));
        boolean swaggerUi = "true".equalsIgnoreCase(environment.getProperty("springdoc.swagger-ui.enabled"));
        if (apiDocs || swaggerUi) {
            throw new IllegalStateException(
                    "Production/staging profile cannot expose SpringDoc/Swagger "
                            + "(set springdoc.api-docs.enabled=false and springdoc.swagger-ui.enabled=false)");
        }
    }

    private void validateStagingProfile() {
        log.warn("Staging mode active — WeChat Pay/MiniApp validation skipped; use prod profile before go-live");
        if (checkoutProperties.balanceOnly()) {
            log.info("Staging CHECKOUT_BALANCE_ONLY=true — suitable for no-merchant balance-only soak tests");
        }
        // soak 环境同样禁止空 CIDR：内网接口不能仅靠可猜 key
        requireInternalApiCidr("Staging");
        // A-1：staging 此前完全跳过支付宝校验，证书未配也无启动信号；
        // soak 环境不硬拒启动，但必须醒目告警（入口按 alipayAuthLive=false 隐藏）。
        validateAlipayConfig(false);
        validateReconciliationConfig(false);
    }

    private void validateProductionProfile() {
        // 2026-10-13 生产首启调整：「暂不上支付」是合法的产品阶段（CHECKOUT_BALANCE_ONLY 余额-only
        // 结算本就是一等公民模式）。改为按 enabled 分档：显式关闭（WECHAT_PAY_ENABLED=false）时
        // 降级为醒目 WARN 放行；一旦 enabled=true 且凭据不全，仍硬拒绝——fail-loud 语义不变，
        // 不存在「忘了配也悄悄起」的路径。
        if (weChatPayProperties.enabled() && !weChatPayProperties.isConfigured()) {
            throw new IllegalStateException("Production requires WeChat Pay V3 configuration");
        }
        if (!weChatPayProperties.enabled()) {
            log.warn("WECHAT_PAY_ENABLED=false —— 支付功能显式关闭（暂不上支付阶段），"
                    + "结算走余额-only；上线支付前必须补齐微信支付 V3 全套凭据并置 true，届时恢复硬校验");
        }
        boolean hasStaticCert = weChatPayProperties.platformCert() != null
                && !weChatPayProperties.platformCert().isBlank();
        if (weChatPayProperties.enabled() && !hasStaticCert && !weChatPayProperties.platformCertAutoFetch()) {
            throw new IllegalStateException(
                    "Production requires WECHAT_PLATFORM_CERT or WECHAT_PLATFORM_CERT_AUTO_FETCH=true");
        }
        if (weChatMiniAppProperties.enabled() && !weChatMiniAppProperties.isConfigured()) {
            throw new IllegalStateException("Production requires WeChat MiniApp configuration");
        }
        if (!weChatMiniAppProperties.enabled()) {
            log.warn("WECHAT_MINIAPP_ENABLED=false —— 小程序微信登录/订阅消息显式关闭；"
                    + "消费者登录走手机号+短信验证码通道");
        }
        validateAlipayConfig(true);
        validatePayScoreConfig();
        validateProfitSharingConfig();
        // F1（收敛计划 2026-11-17）：生产必须开启对账调度。
        // 它是「渠道已扣款、本地未记账」的唯一日级收口点。关掉后每日任务照跑，但只落一行
        // SKIPPED（见 ReconciliationScheduler），运营台上看起来「有执行记录」——
        // 静默程度与彻底停跑相同，而这恰恰是资金差异最需要被看见的地方。
        // staging 保持可关（soak 环境不碰真渠道），此处只约束 prod。
        if (!reconciliationProperties.scheduledEnabled()) {
            throw new IllegalStateException(
                    "Production requires RECON_SCHEDULED_ENABLED=true "
                            + "(aicabinet.reconciliation.scheduled-enabled) —— 关掉后每日对账只写 SKIPPED，"
                            + "渠道已扣/本地未记的差异无人收口");
        }
        // 支付显式关闭时无通道账单可对（对账门禁随支付开关同档降级；启用支付后恢复硬校验）
        validateReconciliationConfig(weChatPayProperties.enabled());
        if (!identityVerifyProperties.isConfigured()) {
            // 实名二要素唯一消费方是「免密支付」开通链路（IdentityVerifyClient 对未配置本就 fail-closed），
            // 支付显式关闭的阶段允许暂缓；启用支付后此门禁恢复硬拒绝。
            if (weChatPayProperties.enabled()) {
                throw new IllegalStateException(
                        "Production requires IDENTITY_VERIFY_BASE_URL / aicabinet.identity-verify.base-url "
                                + "(or keep AICABINET_MOCK_ENABLED=true only in non-prod)");
            }
            log.warn("IDENTITY_VERIFY_BASE_URL 未配置 —— 实名二要素不可用（支付显式关闭阶段可暂缓；"
                    + "开通支付/免密支付前必须配置，运行期 fail-closed 不变）");
        }
        requireInternalApiCidr("Production");
    }

    private void requireInternalApiCidr(String envLabel) {
        if (!internalApiProperties.hasCidrRestriction()) {
            throw new IllegalStateException(
                    envLabel + " requires INTERNAL_API_ALLOWED_CIDRS (private Docker/VPC CIDRs); "
                            + "empty CIDR means any source IP with a valid key can call /internal/**");
        }
    }

    private void validateReconciliationConfig(boolean requireWeChatWhenReal) {
        if (reconciliationProperties.mockEnabled()) {
            log.info("Reconciliation mock enabled (RECON_MOCK_ENABLED=true) — platform bills mirrored from ledger");
            return;
        }
        if (!weChatPayProperties.isConfigured()) {
            String msg = "RECON_MOCK_ENABLED=false requires WeChat Pay V3 configuration "
                    + "(or keep RECON_MOCK_ENABLED=true without credentials)";
            if (requireWeChatWhenReal) {
                throw new IllegalStateException(msg);
            }
            log.warn("Staging: {}", msg);
        }
    }

    /**
     * A11：生产校验此前完全不查支付宝——证书未配也能带病启动，新用户授权必 503
     * 且无启动期信号。镜像微信分档：enabled=true 但凭据/证书不全硬拒绝；
     * 显式关闭降级醒目 WARN；小程序支付开启时主应用证书同样必需
     * （trade.create 签名走主应用私钥/证书）。
     */
    private void validateAlipayConfig(boolean strict) {
        if (alipayProperties.enabled() && !alipayProperties.isConfigured()) {
            String msg = "Alipay configuration incomplete (ALIPAY_APP_ID/ALIPAY_PRIVATE_KEY/"
                    + "ALIPAY_GATEWAY/ALIPAY_CERT_PATH/ALIPAY_ALIPAY_PUBLIC_CERT_PATH/"
                    + "ALIPAY_ROOT_CERT_PATH) when ALIPAY_ENABLED=true —— 支付宝授权暂未开通，"
                    + "新用户只能走手机号验证码登录";
            if (strict) {
                throw new IllegalStateException("Production requires " + msg);
            }
            log.warn("Staging: {}", msg);
        }
        // A-1：路径非空但文件不存在/不可读（挂载缺失、路径写错）同样是未开通，
        // 只报配置项名、不读不回显证书内容。
        if (alipayProperties.enabled() && alipayProperties.isConfigured()
                && !alipayProperties.certificateFilesPresent()) {
            String msg = "Alipay certificate files missing/unreadable for "
                    + alipayProperties.missingCertificateConfigItems()
                    + " when ALIPAY_ENABLED=true —— 支付宝授权暂未开通，"
                    + "新用户只能走手机号验证码登录；请运维确认证书挂载与路径配置项";
            if (strict) {
                throw new IllegalStateException("Production requires " + msg);
            }
            log.warn("Staging: {}", msg);
        }
        if (!alipayProperties.enabled()) {
            log.warn("ALIPAY_ENABLED=false —— 支付宝授权/支付显式关闭；支付宝端新用户只能走"
                    + "手机号验证码登录，充值/免密不可用；开通前必须补齐证书并置 true，届时恢复硬校验");
        }
        if (alipayMiniProperties.enabled() && !alipayMiniProperties.isConfigured()) {
            String msg = "Alipay MiniApp configuration (ALIPAY_MP_APP_ID) "
                    + "when ALIPAY_MP_ENABLED=true";
            if (strict) {
                throw new IllegalStateException("Production requires " + msg);
            }
            log.warn("Staging: {} —— 支付宝小程序支付 fail-closed", msg);
        }
        if (alipayMiniProperties.enabled()
                && (!alipayProperties.isConfigured() || !alipayProperties.certificateFilesPresent())) {
            String msg = "ALIPAY_MP_ENABLED=true requires Alipay main-app configuration "
                    + "(ALIPAY_ENABLED=true with private key and readable certificate files) "
                    + "for mini-program trade.create signing";
            if (strict) {
                throw new IllegalStateException(msg);
            }
            log.warn("Staging: {} —— 支付宝小程序支付 fail-closed", msg);
        }
        if (!alipayMiniProperties.enabled()) {
            log.warn("ALIPAY_MP_ENABLED=false —— 支付宝小程序支付显式关闭；小程序内充值/结算"
                    + "fail-closed，仅余额可用");
        }
    }

    private void validatePayScoreConfig() {
        if (!payScoreProperties.enabled()) {
            return;
        }
        // 微信支付分直连（免确认）的真实前置只有两件，与运行期
        // PayScoreService.wechatRealChannelReady / WeChatPayScoreClient.isContractReady 同口径：
        // ① 微信支付运营下发的 service_id；② 微信支付 V3 已配置（签约/创单/完结都走 V3 直连，
        // 完结后由微信异步扣款+催收）。旧口径还要求 PAYSCORE_LIVE_CHARGE_ENABLED +
        // PAYSCORE_CHARGE_GATEWAY_*（一个并不存在的代扣网关服务），导致拿到 service_id 也开不起来。
        if (!payScoreProperties.hasServiceId()) {
            throw new IllegalStateException(
                    "PAYSCORE_ENABLED=true requires PAYSCORE_SERVICE_ID "
                            + "(aicabinet.payscore.service-id, issued by WeChat Pay after PayScore approval)");
        }
        if (!weChatPayProperties.isConfigured()) {
            throw new IllegalStateException(
                    "PAYSCORE_ENABLED=true requires WeChat Pay V3 configuration "
                            + "(WECHAT_PAY_ENABLED=true with appId/mchId/notifyUrl/apiV3Key/merchantSerialNo/privateKey)");
        }
        // live-charge 是旧同步代扣路径的开关（微信侧经 AgreementChargeClient 网关、支付宝侧经
        // 原生协议），不是支付分服务单流程的前置：不开不影响签约/开门创单/结算完结。
        // 开了却没配网关时不拦启动（支付宝原生协议不需要网关），但必须醒目提醒：
        // 微信同步代扣会因网关未配置失败，纯微信支付分部署应保持 false。
        if (payScoreProperties.liveChargeEnabled() && !payScoreProperties.hasChargeGateway()) {
            log.warn("PAYSCORE_LIVE_CHARGE_ENABLED=true without PAYSCORE_CHARGE_GATEWAY_URL/API_KEY —— "
                    + "旧同步代扣路径无网关可用（微信支付分服务单流程不需要它）；"
                    + "纯微信支付分部署请置 PAYSCORE_LIVE_CHARGE_ENABLED=false");
        }
        log.info("WeChat PayScore enabled (service-id configured, WeChat Pay V3 configured)");
    }

    private void validateSmsMockCode() {
        String mockCode = authProperties.sms().mockCode();
        if (mockCode != null
                && ("123456".equals(mockCode) || "000000".equals(mockCode))) {
            throw new IllegalStateException(
                    "Production/staging cannot use the built-in mock SMS code (" + mockCode + "); "
                            + "set aicabinet.auth.sms.mock-code or disable the mock code path");
        }
    }

    private void validateCookieSecurity() {
        if (isProdProfile() && !authProperties.cookieEnabled()) {
            throw new IllegalStateException(
                    "Production requires AUTH_COOKIE_ENABLED=true (admin must use HttpOnly session cookie; "
                            + "Bearer token in localStorage is not allowed)");
        }
        if (isStagingProfile() && !isProdProfile() && !authProperties.cookieEnabled()) {
            throw new IllegalStateException(
                    "Staging requires AUTH_COOKIE_ENABLED=true (same admin Cookie session policy as production)");
        }
        if (!authProperties.cookieEnabled()) {
            return;
        }
        if (isProdProfile() && authProperties.cookieEnabled()) {
            // 2026-10-13 生产首启实证：原版无条件硬要求 Secure=true，导致 HTTPS 就绪前的 HTTP 过渡期
            // 浏览器拒存 Secure cookie ⇒ 登录成功但后台全 401（静默失败）。改为按 PUBLIC_BASE_URL
            // 协议声明阶段：声明 https ⇒ 必须 Secure；声明 http/未声明 ⇒ 必须 false（错配即硬拒，
            // http+Secure=true 正是「浏览器拒存⇒静默 401」的错误形态）。HTTPS 上线时两处一起改回。
            String publicBaseUrl = environment.getProperty("PUBLIC_BASE_URL", "");
            boolean httpsStage = publicBaseUrl.startsWith("https://");
            if (httpsStage && !authProperties.cookieSecure()) {
                throw new IllegalStateException(
                        "PUBLIC_BASE_URL is https:// but AUTH_COOKIE_SECURE=false: admin session cookie must be "
                                + "Secure over HTTPS; set AUTH_COOKIE_SECURE=true");
            }
            if (!httpsStage && authProperties.cookieSecure()) {
                throw new IllegalStateException(
                        "AUTH_COOKIE_SECURE=true with non-HTTPS PUBLIC_BASE_URL ("
                                + (publicBaseUrl.isEmpty() ? "unset" : publicBaseUrl)
                                + "): browsers will silently drop the session cookie and every admin API returns "
                                + "401; set AUTH_COOKIE_SECURE=false until HTTPS is live (or PUBLIC_BASE_URL to https://)");
            }
            if (!httpsStage) {
                log.warn("PROD pre-HTTPS stage (PUBLIC_BASE_URL={}): AUTH_COOKIE_SECURE=false is expected now; "
                        + "flip PUBLIC_BASE_URL to https:// and AUTH_COOKIE_SECURE=true together after HTTPS is live",
                        publicBaseUrl.isEmpty() ? "(unset)" : publicBaseUrl);
            }
        }
        if (isStagingProfile() && !isProdProfile() && authProperties.cookieSecure()) {
            log.warn("AUTH_COOKIE_SECURE=true on staging/localhost HTTP will make browsers drop the session cookie; "
                    + "set false unless the staging entrypoint is HTTPS");
        }
    }

    private void validateProfitSharingConfig() {
        if (!profitSharingProperties.enabled()) {
            log.info("WeChat profit sharing disabled (PROFIT_SHARING_ENABLED=false)");
            return;
        }
        if (profitSharingProperties.mockEnabled()) {
            throw new IllegalStateException(
                    "PROFIT_SHARING_MOCK_ENABLED=true is not allowed in production/staging");
        }
        if (!weChatPayProperties.isConfigured()) {
            throw new IllegalStateException(
                    "PROFIT_SHARING_ENABLED=true requires full WeChat Pay V3 configuration");
        }
        log.info("WeChat profit sharing enabled; retry={} batchSize={}",
                profitSharingProperties.retryEnabled(), profitSharingProperties.retryBatchSize());
    }

    private boolean isStrictProfile() {
        // MA-322（2026-11-17 对抗验证轮）：除 dev/test 外的**所有** profile 一律按生产标准校验。
        // 原实现只认 prod/staging ⇒ 以 uat / 空 profile 启动时整个 validateProductionConfig 提前
        // return，application.yml 里的 dev 默认 JWT / 内部 API key、默认库密码、cookie/SMS 全不校验，
        // 等于把「全站鉴权可伪造」的配置带上线。stagingMode 标志仍单独生效
        // （dev profile + AICABINET_STAGING_MODE=true 依旧 strict）。
        return isProdProfile() || isStagingProfile() || !isDevOrTestProfile();
    }

    /** dev/test 是仅有的两个「允许本地默认密钥/弱 cookie」的 profile。 */
    private boolean isDevOrTestProfile() {
        for (String profile : environment.getActiveProfiles()) {
            if ("dev".equalsIgnoreCase(profile) || "test".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return false;
    }

    private boolean isProdProfile() {
        for (String profile : environment.getActiveProfiles()) {
            if ("prod".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return false;
    }

    private boolean isStagingProfile() {
        if (stagingProperties.stagingMode()) {
            return true;
        }
        for (String profile : environment.getActiveProfiles()) {
            if ("staging".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return false;
    }

    private void rejectDefaultDatasourcePassword() {
        String password = environment.getProperty("spring.datasource.password", "");
        if (password == null || password.isBlank() || DEV_DATASOURCE_PASSWORD.equals(password)) {
            throw new IllegalStateException(
                    "Production/staging cannot use default DB password (aicabinet); "
                            + "set SPRING_DATASOURCE_PASSWORD / POSTGRES_PASSWORD");
        }
    }

    private void rejectDefaultMinioCredentials() {
        if ("minioadmin".equals(minioProperties.accessKey())
                || "minioadmin".equals(minioProperties.secretKey())) {
            throw new IllegalStateException(
                    "Production/staging cannot use default MinIO credentials (minioadmin); "
                            + "set MINIO_ACCESS_KEY / MINIO_SECRET_KEY");
        }
    }

    private void validateCorsOriginsInProd() {
        if (!isProdProfile() || corsProperties.allowedOrigins() == null || corsProperties.allowedOrigins().isEmpty()) {
            return;
        }
        for (String raw : corsProperties.allowedOrigins()) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalStateException("Production CORS_ORIGIN contains a blank origin");
            }
            String origin = raw.trim();
            if ("*".equals(origin) || origin.contains("localhost") || origin.contains("127.0.0.1")) {
                throw new IllegalStateException(
                        "Production CORS_ORIGIN must not include wildcard/localhost/127.0.0.1; set real ops domain(s)");
            }
            java.net.URI uri;
            try {
                uri = java.net.URI.create(origin);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Production CORS_ORIGIN is not a valid origin: " + origin);
            }
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())
                    || (uri.getPort() != -1 && (uri.getPort() <= 0 || uri.getPort() > 65535))) {
                throw new IllegalStateException(
                        "Production CORS_ORIGIN must be an HTTPS origin without path/query: " + origin);
            }
        }
    }

    /** Dev/demo：不阻断启动，但对默认可猜密钥打醒目 WARN，避免误当生产部署。 */
    private void warnDevDemoSecrets() {
        String internalKey = internalApiProperties.key();
        if (internalKey == null || internalKey.isBlank() || DEV_INTERNAL_KEY.equals(internalKey)) {
            log.warn("INTERNAL_API_KEY is unset or still the demo default ({}). "
                    + "Do not expose this stack to the public internet; use docker-compose.production.yml + strong key for go-live.",
                    DEV_INTERNAL_KEY);
        }
        String jwtSecret = authProperties.jwtSecret();
        if (jwtSecret == null || jwtSecret.isBlank() || DEV_JWT_SECRET.equals(jwtSecret)) {
            log.warn("JWT secret is unset or still the dev default. Replace JWT_SECRET before any production/staging deploy.");
        }
        String mockCode = authProperties.sms().mockCode();
        if (mockCode != null && ("123456".equals(mockCode) || "000000".equals(mockCode))) {
            log.warn("SMS mock code is {} (dev-only). Strict prod/staging profiles reject this; disable mock SMS before go-live.",
                    mockCode);
        }
        String dbPassword = environment.getProperty("spring.datasource.password", "");
        if (dbPassword == null || dbPassword.isBlank() || DEV_DATASOURCE_PASSWORD.equals(dbPassword)) {
            log.warn("SPRING_DATASOURCE_PASSWORD is unset or still the default '{}'. "
                            + "Strict prod/staging profiles reject this; set a strong password before go-live.",
                    DEV_DATASOURCE_PASSWORD);
        }
    }

    /**
     * XXL-JOB accessToken 是调度中心↔执行器的共享密钥：能触发资金/对账类托管任务。
     * 严格 profile 且启用 XXL 时，开发默认 token / 占位符 / 短 token 一律拒绝启动
     * （与 JWT、内部 API key 同口径 requireSecret）。未启用 XXL 不校验，避免无调度部署被误拦。
     */
    private void rejectWeakXxlJobAccessToken() {
        boolean enabled = Boolean.TRUE.equals(
                environment.getProperty("aicabinet.xxljob.enabled", Boolean.class, false));
        if (!enabled) {
            return;
        }
        requireSecret(environment.getProperty("xxl.job.access-token"), "dev-xxl-token",
                "XXL_JOB_ACCESS_TOKEN / xxl.job.access-token");
    }

    private static void requireSecret(String actual, String forbiddenDefault, String name) {
        if (actual == null || actual.isBlank() || forbiddenDefault.equals(actual)) {
            throw new IllegalStateException("Production/staging requires a strong " + name);
        }
        if (actual.length() < 32) {
            throw new IllegalStateException(name + " must be at least 32 characters");
        }
        String lowered = actual.toLowerCase(java.util.Locale.ROOT);
        for (String prefix : PLACEHOLDER_PREFIXES) {
            if (lowered.startsWith(prefix)) {
                throw new IllegalStateException(name + " still uses the example-template placeholder (\""
                        + prefix + "*\"); replace it with a generated secret before go-live");
            }
        }
    }
}

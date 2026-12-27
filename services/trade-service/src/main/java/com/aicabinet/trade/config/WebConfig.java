package com.aicabinet.trade.config;

import com.aicabinet.common.security.InternalApiAuthInterceptor;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.DeviceHttpCredentialInterceptor;
import com.aicabinet.trade.auth.OpsDeviceScopeInterceptor;
import com.aicabinet.trade.auth.SettlementDeviceCredentialInterceptor;
import com.aicabinet.trade.service.DeviceHttpCredentialService;
import com.aicabinet.trade.service.DeviceSettlementCredentialService;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2YamlHttpMessageConverter;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    /**
     * 免登录白名单（默认拒绝）。新增公开/回调端点必须在这里登记；
     * 支付平台回调各自做签名验签，登录态反而会让渠道回调 401。
     */
    static final List<String> AUTH_EXCLUDE_PATTERNS = List.of(
            // 登录/刷新/验证码
            "/api/v2/auth/**",
            // 支付平台真实回调（各自做签名验签）。勿用 wechat/**、alipay/**：
            // 否则 /notify/mock/** 也会裸奔，可任意 userId 模拟入账。
            "/api/v2/payment/wechat/notify",
            // 微信 V3 退款结果通知（同样自带验签；商户平台手工退款同步扣余额，
            // 2026-10-23 实证：手工退款无此端点则系统盲区，产生幽灵余额）
            "/api/v2/payment/wechat/refund-notify",
            "/api/v2/payment/alipay/notify",
            // 微信支付分授权/订单事件回调（CB-064；与支付结果通知同一套 v3 验签链）
            "/api/v2/payment/payscore/notify",
            // 商家转账免确认收款授权结果通知（MA-407）。官方 4015901167 把
            // authorization_notify_url 列为必填 ⇒ 微信会真的往这里投递，漏白名单=渠道重投全 401。
            "/api/v2/payout/wechat/authorization-notify",
            // 商家转账结果通知（MA-407 确认收款模式）：用户确认收款后到账的终态入口
            "/api/v2/payout/wechat/transfer-notify",
            // 微信小程序客服消息推送回调（CB-039）：自带 token 签名校验，未配置时端点 503 不启用。
            // 精确路径放行，勿放宽为 wechat/**。
            "/api/v2/wechat/kf/callback",
            // 消费者公开公告
            "/api/v2/announcements/**",
            // 商品图/品牌 Logo/广告素材等 <img> 直链（H43：运营头像不公开，
            // /api/v2/media/ops-avatars/** 要求运营登录，见 MediaController#opsAvatar）
            "/api/v2/media/sku-images/**",
            "/api/v2/media/ops-brand/**",
            "/api/v2/media/ad-assets/**",
            // 消费者公开配置
            "/api/v2/public/**",
            // 服务号 OAuth 回调：显式锚点，供回调契约门禁核验；安全性由 5 分钟一次性 state 票据提供
            "/api/v2/public/wechat-official-account/callback",
            // 营销活动/轮播（游客可见；领券 /claim 仍需登录）
            "/api/v2/marketing/banners",
            "/api/v2/marketing/popups",
            "/api/v2/marketing/campaigns/active");

    private final AuthInterceptor authInterceptor;
    private final InternalApiAuthInterceptor internalApiAuthInterceptor;
    private final ApiVersionInterceptor apiVersionInterceptor;
    private final CorsProperties corsProperties;
    private final DeviceHttpCredentialService deviceHttpCredentialService;
    private final DeviceSettlementCredentialService deviceSettlementCredentialService;
    private final OpsDeviceScopeInterceptor opsDeviceScopeInterceptor;

    public WebConfig(AuthInterceptor authInterceptor,
                     InternalApiAuthInterceptor internalApiAuthInterceptor,
                     ApiVersionInterceptor apiVersionInterceptor,
                     CorsProperties corsProperties,
                     DeviceHttpCredentialService deviceHttpCredentialService,
                     DeviceSettlementCredentialService deviceSettlementCredentialService,
                     OpsDeviceScopeInterceptor opsDeviceScopeInterceptor) {
        this.authInterceptor = authInterceptor;
        this.internalApiAuthInterceptor = internalApiAuthInterceptor;
        this.apiVersionInterceptor = apiVersionInterceptor;
        this.corsProperties = corsProperties;
        this.deviceHttpCredentialService = deviceHttpCredentialService;
        this.deviceSettlementCredentialService = deviceSettlementCredentialService;
        this.opsDeviceScopeInterceptor = opsDeviceScopeInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(apiVersionInterceptor)
                .addPathPatterns("/api/**");

        // 设备面一机一密（审计 A1/P0-2）：先于 fleet-key 拦截器命中专属路径。
        // 覆盖：OTA check/progress（模拟器联调件；edge android-app 已随 47188717 退役）。
        // 其余 /internal/** 仍为服务间 fleet key（生产有 CIDR）。
        registry.addInterceptor(new DeviceHttpCredentialInterceptor(deviceHttpCredentialService))
                .addPathPatterns(
                        "/internal/v1/devices/*/ota/*",
                        "/internal/v1/devices/*/screen-content",
                        "/internal/v1/devices/*/ad-play")
                .order(0);

        // 结算驱动型端点一机一密兼容层（P2）：单机凭据优先，未带时回退 fleet
        // 共享 key + CIDR 并告警计数。回退委托 internalApiAuthInterceptor 原样
        // 校验，故三条路径须从 fleet 拦截器排除，避免单机模式被共享 key 二次拦截。
        registry.addInterceptor(new SettlementDeviceCredentialInterceptor(
                        deviceSettlementCredentialService, internalApiAuthInterceptor))
                .addPathPatterns(SettlementDeviceCredentialInterceptor.SETTLEMENT_PATHS)
                .order(0);

        registry.addInterceptor(internalApiAuthInterceptor)
                .addPathPatterns("/internal/**")
                .excludePathPatterns(
                        "/internal/v1/devices/*/ota/*",
                        "/internal/v1/devices/*/screen-content",
                        "/internal/v1/devices/*/ad-play",
                        "/internal/v1/vision/edge-results",
                        "/internal/v1/sessions/door-event",
                        "/internal/v1/sessions/gravity-deltas");

        // 默认拒绝：/api/v2/** 一律要求登录，仅显式放行公开/回调端点。
        // 新增控制器无需改这里即可获得鉴权；若确属公开接口，才追加到 excludePathPatterns。
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/v2/**")
                .excludePathPatterns(AUTH_EXCLUDE_PATTERNS);

        // 柜机对象级授权统一闸（R23X-01/02/03/05/06）：/api/v2/ops/** 下任何带 {deviceId}
        // 路径变量的端点，先按操作员数据范围判定。🔴 order 必须 > 0：它依赖 AuthInterceptor
        // 写入的 ATTR_USER_ID，先跑会拿不到身份（fail-closed 401，等于全站运营后台不可用）。
        registry.addInterceptor(opsDeviceScopeInterceptor)
                .addPathPatterns(OpsDeviceScopeInterceptor.OPS_PREFIX)
                .order(10);
    }

    /**
     * 只保留 JSON 内容协商：springdoc 传递依赖带入 jackson-dataformat-yaml 后，
     * Boot 自动注册 YAML 转换器，{@code Accept: application/yaml} 即可让全部
     * API（含 401）以 YAML 返回、YAML 请求体也可进 @RequestBody
     * （2026-12-27 未登录实测）。三端客户端只用 JSON，YAML 面纯属多余攻击/
     * 缓存变体面（Vary 已由 ApiResponseHeadersFilter 补 Accept，此处源头关闭）。
     * OpenAPI regen 走 /v3/api-docs 的 JSON，不受影响。
     */
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        converters.removeIf(MappingJackson2YamlHttpMessageConverter.class::isInstance);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (corsProperties.allowedOrigins() == null || corsProperties.allowedOrigins().isEmpty()) {
            return;
        }
        // 2026-10-13 生产首启实证：application-prod.yml 以 ${CORS_ORIGIN:} 注入，留空时列表含
        // 一个空串占位——空串不是合法 origin，过滤掉；过滤后为空则等价于「同源部署，不放宽跨域」。
        String[] origins = corsProperties.allowedOrigins().stream()
                .filter(o -> o != null && !o.isBlank())
                .toArray(String[]::new);
        if (origins.length == 0) {
            return;
        }
        // 异域口径（2026-12-27 复测评估，刻意不统一成同一状态码）：已配置
        // allowedOrigins 时 /api/** 带异域
        // Origin 的实际请求被 DefaultCorsProcessor 403（fail-closed）；
        // /actuator/health 不在本映射内，异域 Origin 仍 200 但无 ACAO 头，浏览器
        // 读不到响应体，外部探针（非浏览器）不受影响。把 health 纳入 CORS 映射
        // 反而会让带 Origin 的探活被 403 误杀，故保持现状，勿「统一」掉。
        registry.addMapping("/api/**")
                .allowedOrigins(origins)
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                // 批次A快赢：allowedHeaders 由 "*" 收敛到客户端实际发送的头
                // （shared-api：Authorization/Content-Type/X-Requested-With/X-Api-Version；
                // Accept 为浏览器下载/内容协商常用头）。新增自定义头须先在这里登记，
                // 否则跨域预检会被拒——这是刻意的 fail-closed，不要改回 "*"。
                .allowedHeaders("Authorization", "Content-Type", "Accept",
                        "X-Requested-With", "X-Api-Version")
                .allowCredentials(true);
    }
}

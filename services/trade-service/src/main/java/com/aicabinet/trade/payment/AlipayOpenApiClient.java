package com.aicabinet.trade.payment;

import com.aicabinet.common.http.OutboundHttp;
import com.aicabinet.trade.config.AlipayProperties;
import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.AlipayRequest;
import com.alipay.api.AlipayResponse;
import com.alipay.api.CertAlipayRequest;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayDataDataserviceBillDownloadurlQueryModel;
import com.alipay.api.domain.AlipayTradeCloseModel;
import com.alipay.api.domain.AlipayTradeCreateModel;
import com.alipay.api.domain.AlipayTradePayModel;
import com.alipay.api.domain.AlipayTradeQueryModel;
import com.alipay.api.domain.AlipayTradeRefundModel;
import com.alipay.api.domain.AlipayUserAgreementPageSignModel;
import com.alipay.api.request.AlipayDataDataserviceBillDownloadurlQueryRequest;
import com.alipay.api.request.AlipaySystemOauthTokenRequest;
import com.alipay.api.request.AlipayTradeCloseRequest;
import com.alipay.api.request.AlipayTradeCreateRequest;
import com.alipay.api.request.AlipayTradePayRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.request.AlipayUserAgreementPageSignRequest;
import com.alipay.api.response.AlipaySystemOauthTokenResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 支付宝开放平台客户端（证书模式，CB-064）。
 *
 * <p>WA-065：{@link AlipayClient} 按（appId, privateKey）配置指纹缓存复用。此前每次
 * {@code executeAs} 都 {@code new DefaultAlipayClient(new CertAlipayRequest(...))}，
 * 每个请求重读三份证书文件，chargeOrder 事务内同步链路被无谓拉长。证书路径/私钥全部
 * 来自 env/properties，进程生命周期内不变——证书轮换走「改 env + 重启进程」语义，
 * 缓存按进程内配置指纹隔离，无需失效逻辑。</p>
 */
@Component
public class AlipayOpenApiClient {

    /** 配置指纹：同指纹复用同一 client 实例。 */
    private record ClientFingerprint(String appId, String privateKey) {}

    private final AlipayProperties properties;
    private final ObjectMapper alipayMapper = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    private final RestClient restClient;
    private final ConcurrentHashMap<ClientFingerprint, AlipayClient> clientCache = new ConcurrentHashMap<>();

    public AlipayOpenApiClient(AlipayProperties properties) {
        this.properties = properties;
        // restClient 只用于账单文件下载（见 download），用下载档 60s 读预算，
        // 与微信侧 WeChatPayV3Client.downloadRestClient 对齐；普通 RPC 走 SDK 自带超时。
        this.restClient = OutboundHttp.bulkDownload().build();
    }

    public boolean isConfigured() {
        return properties.isConfigured();
    }

    public JsonNode execute(String method, Map<String, Object> bizContent) {
        return executeAs(properties.appId(), properties.privateKey(), method, bizContent, properties.returnUrl());
    }

    public JsonNode executeAs(String appId, String method, Map<String, Object> bizContent) {
        return executeAs(appId, properties.privateKey(), method, bizContent, "");
    }

    public JsonNode executeAs(String appId, String privateKey, String method, Map<String, Object> bizContent) {
        return executeAs(appId, privateKey, method, bizContent, "");
    }

    public JsonNode executeAs(String appId, String method, Map<String, Object> bizContent, String returnUrl) {
        return executeAs(appId, properties.privateKey(), method, bizContent, returnUrl);
    }

    private JsonNode executeAs(String appId, String privateKey, String method,
                               Map<String, Object> bizContent, String returnUrl) {
        requireConfigured(appId, privateKey);
        AlipayClient client = cachedClient(appId, privateKey);
        return switch (method) {
            case "alipay.trade.create" -> {
                AlipayTradeCreateRequest request = new AlipayTradeCreateRequest();
                request.setBizModel(convert(bizContent, AlipayTradeCreateModel.class));
                request.setNotifyUrl(properties.notifyUrl());
                request.setReturnUrl(returnUrl);
                yield toJson(execute(client, request));
            }
            case "alipay.trade.pay" -> {
                AlipayTradePayRequest request = new AlipayTradePayRequest();
                request.setBizModel(convert(bizContent, AlipayTradePayModel.class));
                request.setNotifyUrl(properties.notifyUrl());
                yield toJson(execute(client, request));
            }
            case "alipay.trade.query" -> {
                AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
                request.setBizModel(convert(bizContent, AlipayTradeQueryModel.class));
                yield toJson(execute(client, request));
            }
            case "alipay.trade.close" -> {
                AlipayTradeCloseRequest request = new AlipayTradeCloseRequest();
                request.setBizModel(convert(bizContent, AlipayTradeCloseModel.class));
                yield toJson(execute(client, request));
            }
            case "alipay.trade.refund" -> {
                AlipayTradeRefundRequest request = new AlipayTradeRefundRequest();
                request.setBizModel(convert(bizContent, AlipayTradeRefundModel.class));
                request.setNotifyUrl(properties.notifyUrl());
                yield toJson(execute(client, request));
            }
            case "alipay.data.dataservice.bill.downloadurl.query" -> {
                AlipayDataDataserviceBillDownloadurlQueryRequest request =
                        new AlipayDataDataserviceBillDownloadurlQueryRequest();
                request.setBizModel(convert(bizContent, AlipayDataDataserviceBillDownloadurlQueryModel.class));
                yield toJson(execute(client, request));
            }
            default -> throw new IllegalArgumentException("unsupported alipay method: " + method);
        };
    }

    public JsonNode executeOauthToken(String authCode) {
        return executeOauthToken(properties.appId(), properties.privateKey(), authCode);
    }

    /** F-01：小程序 authCode 必须用**小程序应用**的 app_id 换取 user_id（密钥与主应用共用）。 */
    public JsonNode executeOauthTokenForApp(String appId, String authCode) {
        return executeOauthToken(appId, properties.privateKey(), authCode);
    }

    public JsonNode executeOauthToken(String appId, String privateKey, String authCode) {
        requireConfigured(appId, privateKey);
        AlipaySystemOauthTokenRequest request = new AlipaySystemOauthTokenRequest();
        request.setGrantType("authorization_code");
        request.setCode(authCode);
        AlipaySystemOauthTokenResponse response = execute(cachedClient(appId, privateKey), request);
        // 成功响应 code 应为 10000（个别口径缺省不拦，见单测）；明确非 10000 是渠道拒绝
        // （authCode 已用/过期/app 不匹配），不得再靠「token 为空」含糊报错掩盖 subCode。
        if (response.getCode() != null && !response.getCode().isBlank()
                && !"10000".equals(response.getCode().trim())) {
            throw new IllegalStateException("alipay oauth error: code=" + response.getCode()
                    + ", subCode=" + response.getSubCode());
        }
        if ((response.getAccessToken() == null || response.getAccessToken().isBlank())
                && (response.getUserId() == null || response.getUserId().isBlank())) {
            throw new IllegalStateException("alipay oauth empty token");
        }
        return alipayMapper.valueToTree(response);
    }

    /** 账单下载上限：与 AlipayBillCsvParser 单条目上限同量级，防异常响应撑爆内存。 */
    private static final int MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024;

    /**
     * 归一化账单下载地址。
     *
     * <p>2026-12-29 验收实测：经典网关 {@code alipay.data.dataservice.bill.downloadurl.query}
     * 返回的 {@code bill_download_url} 按官方文档示例就是
     * {@code http://dwbillcenter.alipay.com/downloadBillFile.resource?...}（经典网关业务参数
     * 只有 bill_type/bill_date/smid，没有 V3 接口的 {@code secure=true} 可要求 https 链接，
     * SDK 模型 {@code AlipayDataDataserviceBillDownloadurlQueryModel} 也无 secure 字段），
     * 而原实现一律拒绝非 https ⇒ 真实支付宝对账必失败（500 INTERNAL_SERVER_ERROR）。</p>
     *
     * <p>修法不是放行明文下载（账单含资金明细，明文可被篡改成假对平），而是仅对
     * {@code *.alipay.com} 的 http 链接升级为 https 再下载（V3 的 secure 链接即同一
     * 下载服务的 https 形态）；升级后 TLS 失败就显性失败，不回退 http。其它 host 的
     * http、带 userinfo、非 http/https 一律拒绝，避免响应被篡改时把服务端变成内网跳板。
     * 异常信息只带 scheme/host，不带完整 URL（query 里有 30 秒有效的下载 token）。</p>
     */
    static java.net.URI normalizeBillDownloadUrl(String url) {
        java.net.URI uri;
        try {
            uri = java.net.URI.create(url == null ? "" : url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("alipay bill download url invalid", e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
        if (host.isEmpty() || uri.getUserInfo() != null) {
            throw new IllegalStateException("alipay bill download url must be https without userinfo"
                    + ": scheme=" + scheme + " host=" + host);
        }
        boolean alipayHost = host.equals("alipay.com") || host.endsWith(".alipay.com");
        if ("https".equals(scheme) && alipayHost
                && (uri.getPort() == -1 || uri.getPort() == 443)) {
            return uri;
        }
        // https 不再任意 host/端口放行：下载地址来自渠道响应，响应被篡改时任意 https
        // 地址即 SSRF 跳板（内网 https 服务/云元数据代理），白名单对 http/https 同等生效。
        if ("http".equals(scheme) && alipayHost && (uri.getPort() == -1 || uri.getPort() == 80)) {
            // 保留 raw path/query 原样拼接：fileId 等参数含 %2F 编码，解码重组会改变语义。
            StringBuilder upgraded = new StringBuilder("https://").append(host);
            if (uri.getRawPath() != null) {
                upgraded.append(uri.getRawPath());
            }
            if (uri.getRawQuery() != null) {
                upgraded.append('?').append(uri.getRawQuery());
            }
            if (uri.getRawFragment() != null) {
                upgraded.append('#').append(uri.getRawFragment());
            }
            return java.net.URI.create(upgraded.toString());
        }
        throw new IllegalStateException("alipay bill download url must be https on *.alipay.com"
                + " without userinfo (http only upgraded for *.alipay.com): scheme=" + scheme
                + " host=" + host);
    }

    /** 账单下载结果 + 诊断元数据（不含 URL/token/正文），供解析失败时定位渠道给了什么。 */
    public record DownloadedBill(byte[] data, int httpStatus, String contentType,
                                 String contentEncoding) {
        public String diagnostic() {
            return "httpStatus=" + httpStatus
                    + ";contentType=" + (contentType == null ? "-" : contentType)
                    + ";contentEncoding=" + (contentEncoding == null ? "-" : contentEncoding)
                    + ";bytes=" + (data == null ? 0 : data.length);
        }
    }

    /** 单跳原始响应：data 非空=终点；location 非空=待跟随重定向（绝不进诊断/日志）。 */
    private record RawBillResponse(byte[] data, int httpStatus, String contentType,
                                   String contentEncoding, String location) {}

    public byte[] download(String url) {
        // 入口先过 host 白名单归一化（fail-closed），再委托 downloadBill 复检后发请求。
        return downloadBill(normalizeBillDownloadUrl(url).toString()).data();
    }

    public DownloadedBill downloadBill(String url) {
        // 下载地址来自渠道响应，先归一化校验（见 normalizeBillDownloadUrl）；
        // 正文限长读取，不整包无界载入。
        java.net.URI uri = normalizeBillDownloadUrl(url);
        // 2026-12-30：https 升级后的下载端点可能 302 到同域 CDN，此前 3xx 直接报 http 302
        // 且无 Content-Type 可查。重定向只跟随仍落在 *.alipay.com 白名单内的地址
        // （normalizeBillDownloadUrl 复检，跳外域/内网一律拒绝，token 不外泄），最多 3 跳。
        for (int hop = 0; hop <= 3; hop++) {
            java.net.URI current = uri;
            RawBillResponse result = restClient.get()
                    .uri(current)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        String contentType = response.getHeaders().getContentType() == null
                                ? null : response.getHeaders().getContentType().toString();
                        String contentEncoding = response.getHeaders()
                                .getFirst(org.springframework.http.HttpHeaders.CONTENT_ENCODING);
                        if (response.getStatusCode().is3xxRedirection()) {
                            String location = response.getHeaders()
                                    .getFirst(org.springframework.http.HttpHeaders.LOCATION);
                            if (location == null || location.isBlank()) {
                                throw new IllegalStateException("alipay bill download http " + status
                                        + " without Location contentType=" + contentType);
                            }
                            return new RawBillResponse(null, status, contentType, contentEncoding, location);
                        }
                        if (!response.getStatusCode().is2xxSuccessful()) {
                            throw new IllegalStateException("alipay bill download http " + status
                                    + " contentType=" + contentType);
                        }
                        try (java.io.InputStream in = response.getBody()) {
                            if (in == null) {
                                return new RawBillResponse(new byte[0], status, contentType, contentEncoding, null);
                            }
                            byte[] data = in.readNBytes(MAX_DOWNLOAD_BYTES + 1);
                            if (data.length > MAX_DOWNLOAD_BYTES) {
                                throw new IllegalStateException("alipay bill download exceeds size limit");
                            }
                            return new RawBillResponse(data, status, contentType, contentEncoding, null);
                        } catch (java.io.IOException e) {
                            throw new IllegalStateException("alipay bill download read failed http "
                                    + status + " contentType=" + contentType, e);
                        }
                    });
            if (result.data() != null) {
                return new DownloadedBill(result.data(), result.httpStatus(),
                        result.contentType(), result.contentEncoding());
            }
            if (hop == 3) {
                throw new IllegalStateException("alipay bill download too many redirects http "
                        + result.httpStatus());
            }
            uri = normalizeBillDownloadUrl(current.resolve(result.location()).toString());
        }
        throw new IllegalStateException("alipay bill download too many redirects");
    }

    public String buildPagePayFormHtml(String method, Map<String, Object> bizContent, String returnUrl) {
        return buildPagePayFormHtml(method, bizContent, returnUrl, null);
    }

    public String buildPagePayFormHtml(String method, Map<String, Object> bizContent,
                                       String returnUrl, String notifyUrlOverride) {
        requireConfigured(properties.appId(), properties.privateKey());
        AlipayClient client = cachedClient(properties.appId(), properties.privateKey());
        String notifyUrl = notifyUrlOverride != null && !notifyUrlOverride.isBlank()
                ? notifyUrlOverride.trim()
                : properties.notifyUrl();
        AlipayResponse response = switch (method) {
            case "alipay.user.agreement.page.sign" -> {
                AlipayUserAgreementPageSignRequest request = new AlipayUserAgreementPageSignRequest();
                request.setBizModel(convert(bizContent, AlipayUserAgreementPageSignModel.class));
                request.setReturnUrl(returnUrl);
                request.setNotifyUrl(notifyUrl);
                yield pageExecute(client, request);
            }
            default -> throw new IllegalArgumentException("unsupported alipay page method: " + method);
        };
        return response.getBody();
    }

    /**
     * WA-065：按配置指纹取缓存 client；未命中时才走 {@link #newClient} 构建
     * （构建读取三份证书文件，代价高，进程内只做一次）。构建失败不落缓存，
     * 下次调用会重试。
     */
    AlipayClient cachedClient(String appId, String privateKey) {
        return clientCache.computeIfAbsent(new ClientFingerprint(appId, privateKey),
                k -> newClient(k.appId(), k.privateKey()));
    }

    /** 包级可见构建点：仅供单测 stub/断言，业务路径一律走 {@link #cachedClient}。 */
    AlipayClient newClient(String appId, String privateKey) {
        try {
            CertAlipayRequest request = new CertAlipayRequest();
            request.setAppId(appId);
            request.setPrivateKey(privateKey);
            request.setServerUrl(properties.gatewayUrl());
            request.setFormat("json");
            request.setCharset("UTF-8");
            request.setSignType("RSA2");
            request.setCertPath(properties.certPath());
            request.setAlipayPublicCertPath(properties.alipayPublicCertPath());
            request.setRootCertPath(properties.rootCertPath());
            // A6：SDK 默认 3s/15s 不在本仓超时单源内，显式对齐 OutboundHttp 公网档（3s/10s），
            // 避免 SDK 升级静默改变超时；CertAlipayRequest 无超时字段，须在 client 构造后设置。
            DefaultAlipayClient client = new DefaultAlipayClient(request);
            client.setConnectTimeout(OutboundHttp.CONNECT_PUBLIC_MS);
            client.setReadTimeout(OutboundHttp.READ_PUBLIC_MS);
            return client;
        } catch (AlipayApiException e) {
            throw new IllegalStateException("alipay certificate client init failed", e);
        }
    }

    private static <T extends AlipayResponse> T execute(AlipayClient client, AlipayRequest<T> request) {
        try {
            return client.certificateExecute(request);
        } catch (AlipayApiException e) {
            throw new IllegalStateException("alipay api execute failed: " + request.getClass().getSimpleName(), e);
        }
    }

    private static <T extends AlipayResponse> T pageExecute(AlipayClient client, AlipayRequest<T> request) {
        try {
            return client.pageExecute(request);
        } catch (AlipayApiException e) {
            throw new IllegalStateException("alipay page execute failed: " + request.getClass().getSimpleName(), e);
        }
    }

    private JsonNode toJson(AlipayResponse response) {
        if (!response.isSuccess()) {
            throw new IllegalStateException("alipay api error: code=" + response.getCode()
                    + ", subCode=" + response.getSubCode() + ", msg=" + response.getSubMsg());
        }
        return alipayMapper.valueToTree(response);
    }

    private <T> T convert(Map<String, Object> values, Class<T> type) {
        return alipayMapper.convertValue(values, type);
    }

    private void requireConfigured(String appId, String privateKey) {
        if (!properties.isConfigured()) {
            throw new IllegalStateException("alipay certificate config incomplete");
        }
        if (appId == null || appId.isBlank() || privateKey == null || privateKey.isBlank()) {
            throw new IllegalStateException("alipay app_id/private_key missing");
        }
    }
}

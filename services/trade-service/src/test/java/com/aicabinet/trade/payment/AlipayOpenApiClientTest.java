package com.aicabinet.trade.payment;

import com.aicabinet.common.http.OutboundHttp;
import com.aicabinet.trade.config.AlipayProperties;
import com.alipay.api.AlipayClient;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.domain.AlipayTradeCreateModel;
import com.alipay.api.request.AlipaySystemOauthTokenRequest;
import com.alipay.api.request.AlipayTradeCreateRequest;
import com.alipay.api.response.AlipaySystemOauthTokenResponse;
import com.alipay.api.response.AlipayTradeCreateResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AlipayOpenApiClientTest {

    @Test
    void executeOauthToken_acceptsSuccessfulResponseWithoutCode() throws Exception {
        AlipayProperties properties = new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                "/certs/app.crt", "/certs/alipay.crt", "/certs/root.crt");
        AlipayClient alipayClient = mock(AlipayClient.class);
        AlipayOpenApiClient client = spy(new AlipayOpenApiClient(properties));
        doReturn(alipayClient).when(client).newClient(anyString(), anyString());
        AlipaySystemOauthTokenResponse response = new AlipaySystemOauthTokenResponse();
        response.setAccessToken("TOKEN-1");
        response.setUserId("2088000000000001");
        when(alipayClient.certificateExecute(any(AlipaySystemOauthTokenRequest.class))).thenReturn(response);

        assertEquals("2088000000000001", client.executeOauthToken("auth-code").path("user_id").asText());
    }

    @Test
    void executeAs_usesCertificateSdkAndSnakeCaseModel() throws Exception {
        AlipayProperties properties = new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                "/certs/app.crt", "/certs/alipay.crt", "/certs/root.crt");
        AlipayClient alipayClient = mock(AlipayClient.class);
        AlipayOpenApiClient client = spy(new AlipayOpenApiClient(properties));
        doReturn(alipayClient).when(client).newClient(anyString(), anyString());
        AlipayTradeCreateResponse response = new AlipayTradeCreateResponse();
        response.setCode("10000");
        response.setTradeNo("TRADE-1");
        when(alipayClient.certificateExecute(any(AlipayTradeCreateRequest.class))).thenReturn(response);

        client.executeAs("app-id", "private-key", "alipay.trade.create", Map.of(
                "out_trade_no", "R-1",
                "total_amount", "1.23",
                "buyer_id", "2088000000000001",
                "product_code", "JSAPI_PAY"));

        ArgumentCaptor<AlipayTradeCreateRequest> captor = ArgumentCaptor.forClass(AlipayTradeCreateRequest.class);
        verify(alipayClient).certificateExecute(captor.capture());
        verify(alipayClient, never()).execute(any(AlipayTradeCreateRequest.class));
        AlipayTradeCreateModel model = (AlipayTradeCreateModel) captor.getValue().getBizModel();
        assertEquals("R-1", model.getOutTradeNo());
        assertEquals("1.23", model.getTotalAmount());
        assertEquals("2088000000000001", model.getBuyerId());
        assertEquals("JSAPI_PAY", model.getProductCode());
    }

    /** WA-065：同 (appId, privateKey) 两次 executeAs 复用同一 client，构建只发生一次。 */
    @Test
    void cachedClient_reusesSameInstanceAcrossExecuteAs() throws Exception {
        AlipayProperties properties = new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                "/certs/app.crt", "/certs/alipay.crt", "/certs/root.crt");
        AlipayClient alipayClient = mock(AlipayClient.class);
        AlipayOpenApiClient client = spy(new AlipayOpenApiClient(properties));
        doReturn(alipayClient).when(client).newClient(anyString(), anyString());
        AlipayTradeCreateResponse response = new AlipayTradeCreateResponse();
        response.setCode("10000");
        when(alipayClient.certificateExecute(any(AlipayTradeCreateRequest.class))).thenReturn(response);

        client.executeAs("app-id", "private-key", "alipay.trade.create", Map.of(
                "out_trade_no", "R-1",
                "total_amount", "1.23",
                "buyer_id", "2088000000000001",
                "product_code", "JSAPI_PAY"));
        client.executeAs("app-id", "private-key", "alipay.trade.create", Map.of(
                "out_trade_no", "R-2",
                "total_amount", "2.34",
                "buyer_id", "2088000000000001",
                "product_code", "JSAPI_PAY"));

        verify(client, times(1)).newClient(anyString(), anyString());
        verify(alipayClient, times(2)).certificateExecute(any(AlipayTradeCreateRequest.class));
    }

    /**
     * 2026-12-29 验收回归：经典网关 bill_download_url 官方示例即 http 的
     * dwbillcenter.alipay.com 链接，原 https-only 校验使真实支付宝对账必失败。
     * http 的 *.alipay.com 链接须升级 https，且 raw query 的 %2F 编码原样保留。
     */
    @Test
    void normalizeBillDownloadUrl_upgradesAlipayHttpToHttpsPreservingRawQuery() {
        java.net.URI uri = AlipayOpenApiClient.normalizeBillDownloadUrl(
                "http://dwbillcenter.alipay.com/downloadBillFile.resource?bizType=trade"
                        + "&fileId=%2Ftrade%2F2088%2F20261228.csv.zip&token=abc");

        assertEquals("https://dwbillcenter.alipay.com/downloadBillFile.resource?bizType=trade"
                + "&fileId=%2Ftrade%2F2088%2F20261228.csv.zip&token=abc", uri.toString());
    }

    @Test
    void normalizeBillDownloadUrl_keepsHttpsAndDropsExplicitHttpPortOnUpgrade() {
        assertEquals("https://dwbillcenter.alipay.com/downloadBillFile.resource?fileId=x",
                AlipayOpenApiClient.normalizeBillDownloadUrl(
                        "https://dwbillcenter.alipay.com/downloadBillFile.resource?fileId=x").toString());
        assertEquals("https://dwbillcenter.alipay.com/downloadBillFile.resource?fileId=x",
                AlipayOpenApiClient.normalizeBillDownloadUrl(
                        "http://dwbillcenter.alipay.com:80/downloadBillFile.resource?fileId=x").toString());
    }

    @Test
    void normalizeBillDownloadUrl_rejectsNonAlipayHttpUserinfoAndLookalikeHost() {
        // 非支付宝 host 的 http 不升级、不放行（明文账单 + 内网跳板）
        IllegalStateException http = assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl("http://example.com/bill.zip?token=secret"));
        assertTrue(http.getMessage().contains("host=example.com"));
        assertFalse(http.getMessage().contains("secret"), "异常信息不得带下载 token");
        // 仿冒后缀 host 不得冒充 *.alipay.com
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl("http://dwbillcenter.alipay.com.evil.com/bill.zip"));
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl("http://evilalipay.com/bill.zip"));
        // userinfo / 非标准端口 / 非 http(s) 一律拒绝
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl("https://user:pass@dwbillcenter.alipay.com/bill.zip"));
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl("http://dwbillcenter.alipay.com:8080/bill.zip"));
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl("file:///etc/passwd"));
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl(null));
    }

    @Test
    void normalizeBillDownloadUrl_rejectsHttpsArbitraryHostAndNonStandardPort() {
        // https 不得旁路 host 白名单（SSRF 面）：任意 host / 仿冒后缀 / 非 443 端口一律拒绝
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl("https://example.com/bill.zip"));
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl(
                        "https://dwbillcenter.alipay.com.evil.com/bill.zip"));
        assertThrows(IllegalStateException.class,
                () -> AlipayOpenApiClient.normalizeBillDownloadUrl(
                        "https://dwbillcenter.alipay.com:8443/bill.zip"));
        assertEquals("dwbillcenter.alipay.com",
                AlipayOpenApiClient.normalizeBillDownloadUrl(
                        "https://dwbillcenter.alipay.com:443/bill.zip").getHost());
    }

    /** A6：Alipay SDK client 必须显式对齐 OutboundHttp 公网档超时（不依赖 SDK 默认 3s/15s）。 */
    @Test
    void newClient_appliesOutboundHttpPublicTimeouts() {
        AlipayProperties properties = new AlipayProperties(true, "app-id", "seller", "private-key",
                "https://openapi.alipay.com/gateway.do", null, null, null, null, null,
                "/certs/app.crt", "/certs/alipay.crt", "/certs/root.crt");
        AlipayOpenApiClient client = new AlipayOpenApiClient(properties);

        try (MockedConstruction<DefaultAlipayClient> mocked =
                     mockConstruction(DefaultAlipayClient.class)) {
            client.newClient("app-id", "private-key");
            DefaultAlipayClient built = mocked.constructed().get(0);
            verify(built).setConnectTimeout(OutboundHttp.CONNECT_PUBLIC_MS);
            verify(built).setReadTimeout(OutboundHttp.READ_PUBLIC_MS);
        }
    }
}

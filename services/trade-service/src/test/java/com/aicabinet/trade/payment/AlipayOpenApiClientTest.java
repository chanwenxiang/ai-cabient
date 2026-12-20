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

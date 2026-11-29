package com.aicabinet.trade.payment;

import com.aicabinet.trade.config.WeChatPayProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class WeChatPayV3ClientRefundQueryTest {

    @Test
    void queryRefundOmitsUnsupportedMchidParameter() {
        ObjectMapper mapper = new ObjectMapper();
        WeChatPayV3Client client = spy(new WeChatPayV3Client(
                mock(WeChatPayProperties.class),
                mock(WeChatPayV3Signer.class),
                mock(WeChatPlatformCertificateStore.class),
                mapper));
        JsonNode response = mapper.createObjectNode().put("status", "SUCCESS");
        doReturn(new WeChatPayV3Client.HttpResult(200, response)).when(client).getWithStatus(anyString());
        doThrow(new AssertionError("legacy get must not be used")).when(client).get(anyString());

        assertSame(response, client.queryRefund("OUT-TRADE", "BR3-S1"));

        verify(client).getWithStatus("/v3/refund/domestic/refunds/BR3-S1");
    }

    @Test
    void queryRefundNotFoundPreservesHttpStatus() {
        ObjectMapper mapper = new ObjectMapper();
        WeChatPayV3Client client = spy(new WeChatPayV3Client(
                mock(WeChatPayProperties.class),
                mock(WeChatPayV3Signer.class),
                mock(WeChatPlatformCertificateStore.class),
                mapper));
        JsonNode error = mapper.createObjectNode().put("code", "RESOURCE_NOT_EXISTS");
        doReturn(new WeChatPayV3Client.HttpResult(404, error)).when(client).getWithStatus(anyString());
        doThrow(new AssertionError("legacy get must not be used")).when(client).get(anyString());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> client.queryRefund("OUT-TRADE", "BR5-S1"));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        assertEquals("wechat refund query failed: RESOURCE_NOT_EXISTS", ex.getReason());
        verify(client).getWithStatus("/v3/refund/domestic/refunds/BR5-S1");
    }
}

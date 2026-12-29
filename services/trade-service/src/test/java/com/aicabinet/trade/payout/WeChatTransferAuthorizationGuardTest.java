package com.aicabinet.trade.payout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aicabinet.trade.payment.WeChatPayV3Client;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

/**
 * W-7（外部82条）：免确认收款授权查询/解约守卫——未知状态不透传、close 非 CLOSED
 * 不报已解约、重复解约幂等。真实渠道未联调，本测试只钉本地状态机口径。
 */
class WeChatTransferAuthorizationGuardTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final WeChatPayV3Client v3 = mock(WeChatPayV3Client.class);
    // query/close 不读配置（isConfigured 由 service 层先行把关），传 null 即可。
    private final WeChatTransferClient client = new WeChatTransferClient(v3, null, null);

    private WeChatPayV3Client.HttpResult result(int status, String state) {
        ObjectNode body = mapper.createObjectNode();
        if (state != null) {
            body.put("state", state);
        }
        return new WeChatPayV3Client.HttpResult(status, body);
    }

    @Test
    void query_unknownOrBlankState_throwsInsteadOfGuessing() {
        when(v3.getWithStatus(anyString())).thenReturn(result(200, "SOMETHING_ELSE"));
        assertThrows(WeChatTransferClient.AuthorizationRejected.class,
                () -> client.queryAuthorization("AUTH-1"));
        when(v3.getWithStatus(anyString())).thenReturn(result(200, null));
        assertThrows(WeChatTransferClient.AuthorizationRejected.class,
                () -> client.queryAuthorization("AUTH-1"));
    }

    @Test
    void query_notFound_returnsNotFoundState() {
        ObjectNode body = mapper.createObjectNode().put("code", "NOT_FOUND");
        when(v3.getWithStatus(anyString()))
                .thenReturn(new WeChatPayV3Client.HttpResult(404, body));
        assertEquals(WeChatTransferClient.AUTH_NOT_FOUND,
                client.queryAuthorization("AUTH-1").state());
    }

    @Test
    void close_stillEffective_throwsNotConfirmed() {
        when(v3.postWithStatus(anyString(), any()))
                .thenReturn(result(200, WeChatTransferClient.AUTH_EFFECTIVE));
        var ex = assertThrows(WeChatTransferClient.AuthorizationRejected.class,
                () -> client.closeAuthorization("AUTH-1"));
        assertEquals("CLOSE_NOT_CONFIRMED", ex.code());
    }

    @Test
    void close_blankState_requeriesAndRequiresClosed() {
        when(v3.postWithStatus(anyString(), any())).thenReturn(result(200, null));
        when(v3.getWithStatus(anyString()))
                .thenReturn(result(200, WeChatTransferClient.AUTH_CLOSED));
        assertEquals(WeChatTransferClient.AUTH_CLOSED,
                client.closeAuthorization("AUTH-1").state());
    }

    @Test
    void close_repeatWhenAlreadyClosed_isIdempotent() {
        ObjectNode body = mapper.createObjectNode().put("code", "INVALID_STATE");
        when(v3.postWithStatus(anyString(), any()))
                .thenReturn(new WeChatPayV3Client.HttpResult(400, body));
        when(v3.getWithStatus(anyString()))
                .thenReturn(result(200, WeChatTransferClient.AUTH_CLOSED));
        assertEquals(WeChatTransferClient.AUTH_CLOSED,
                client.closeAuthorization("AUTH-1").state());
    }

    @Test
    void close_failureWhileStillEffective_throwsOriginal() {
        ObjectNode body = mapper.createObjectNode().put("code", "NO_AUTH");
        when(v3.postWithStatus(anyString(), any()))
                .thenReturn(new WeChatPayV3Client.HttpResult(403, body));
        when(v3.getWithStatus(anyString()))
                .thenReturn(result(200, WeChatTransferClient.AUTH_EFFECTIVE));
        var ex = assertThrows(WeChatTransferClient.AuthorizationRejected.class,
                () -> client.closeAuthorization("AUTH-1"));
        assertEquals("NO_AUTH", ex.code());
    }
}

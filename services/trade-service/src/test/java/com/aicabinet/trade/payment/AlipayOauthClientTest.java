package com.aicabinet.trade.payment;

import com.aicabinet.trade.config.AlipayMiniProperties;
import com.aicabinet.trade.config.SecurityProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F-01：小程序 authCode 必须用小程序应用 app_id 换 user_id，不能误用主应用（网页应用）appId。 */
class AlipayOauthClientTest {

    @Test
    void resolveUserId_usesMiniAppIdWhenConfigured() throws Exception {
        SecurityProperties security = mock(SecurityProperties.class);
        AlipayOpenApiClient openApi = mock(AlipayOpenApiClient.class);
        when(openApi.isConfigured()).thenReturn(true);
        when(openApi.executeOauthTokenForApp("MP-APP", "code-1"))
                .thenReturn(new ObjectMapper().readTree("{\"user_id\":\"uid-1\"}"));
        AlipayOauthClient client = new AlipayOauthClient(security, openApi,
                new AlipayMiniProperties(true, "MP-APP"));

        assertEquals("uid-1", client.resolveUserId("code-1"));

        verify(openApi).executeOauthTokenForApp("MP-APP", "code-1");
        verify(openApi, never()).executeOauthToken("code-1");
    }

    @Test
    void resolveUserId_fallsBackToMainAppWhenMiniNotConfigured() throws Exception {
        SecurityProperties security = mock(SecurityProperties.class);
        AlipayOpenApiClient openApi = mock(AlipayOpenApiClient.class);
        when(openApi.isConfigured()).thenReturn(true);
        when(openApi.executeOauthToken("code-2"))
                .thenReturn(new ObjectMapper().readTree("{\"user_id\":\"uid-2\"}"));
        AlipayOauthClient client = new AlipayOauthClient(security, openApi,
                new AlipayMiniProperties(false, ""));

        assertEquals("uid-2", client.resolveUserId("code-2"));

        verify(openApi).executeOauthToken("code-2");
        verify(openApi, never()).executeOauthTokenForApp(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }
}

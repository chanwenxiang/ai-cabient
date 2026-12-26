package com.aicabinet.trade.util;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 第11轮：网关后取 X-Real-IP，直连公网忽略伪造头。 */
class ClientIpResolverTest {

    @Test
    void trustsRealIpBehindPrivateProxy() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("172.18.0.5");
        when(request.getHeader("X-Real-IP")).thenReturn("203.0.113.9");
        assertThat(ClientIpResolver.resolve(request)).isEqualTo("203.0.113.9");
    }

    @Test
    void ignoresRealIpFromPublicPeer() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("198.51.100.7");
        when(request.getHeader("X-Real-IP")).thenReturn("203.0.113.9");
        assertThat(ClientIpResolver.resolve(request)).isEqualTo("198.51.100.7");
    }

    @Test
    void fallsBackWhenHeaderMissingOrInvalid() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        when(request.getHeader("X-Real-IP")).thenReturn("not-an-ip");
        assertThat(ClientIpResolver.resolve(request)).isEqualTo("127.0.0.1");
        assertThat(ClientIpResolver.resolve(null)).isNull();
    }
}

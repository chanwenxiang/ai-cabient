package com.aicabinet.trade.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthInterceptorTest {

    @Mock
    private JwtService jwtService;
    @Mock
    private SessionCookieService sessionCookieService;

    private AuthInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new AuthInterceptor(jwtService, sessionCookieService);
    }

    @Test
    void cookieAuth_opsPathUsesPathAwareResolve_notRawConsumerCookie() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v2/ops/admin/devices");
        request.setRequestURI("/api/v2/ops/admin/devices");
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(sessionCookieService.resolveTokenForPath(eq(request), eq("/api/v2/ops/admin/devices")))
                .thenReturn("admin-jwt");
        when(jwtService.validateAndGetPrincipal("admin-jwt"))
                .thenReturn(new JwtService.SessionPrincipal(100000001L, "OPERATOR", "jti1", null, null, false));

        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals(100000001L, request.getAttribute(AuthInterceptor.ATTR_USER_ID));
        assertEquals("OPERATOR", request.getAttribute(AuthInterceptor.ATTR_ACCOUNT_TYPE));
        verify(sessionCookieService).resolveTokenForPath(request, "/api/v2/ops/admin/devices");
    }

    @Test
    void bearerTakesPrecedenceOverCookie() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v2/ops/admin/devices");
        request.setRequestURI("/api/v2/ops/admin/devices");
        request.addHeader("Authorization", "Bearer bearer-jwt");
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtService.validateAndGetPrincipal("bearer-jwt"))
                .thenReturn(new JwtService.SessionPrincipal(100000001L, "OPERATOR", "jti2", null, null, false));

        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals(100000001L, request.getAttribute(AuthInterceptor.ATTR_USER_ID));
        assertEquals("OPERATOR", request.getAttribute(AuthInterceptor.ATTR_ACCOUNT_TYPE));
        verify(jwtService).validateAndGetPrincipal(anyString());
    }

    @Test
    void mustChangeSession_blocksBusinessEndpoint() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v2/ops/admin/devices");
        request.setRequestURI("/api/v2/ops/admin/devices");
        request.addHeader("Authorization", "Bearer mc-jwt");
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtService.validateAndGetPrincipal("mc-jwt"))
                .thenReturn(new JwtService.SessionPrincipal(100000001L, "OPERATOR", "jti3", null, null, true));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> interceptor.preHandle(request, response, new Object()));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals("首次登录须先修改密码", ex.getReason());
    }

    @Test
    void mustChangeSession_allowsSelfChangePasswordEndpoint() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v2/ops/admin/rbac/me/password");
        request.setRequestURI("/api/v2/ops/admin/rbac/me/password");
        request.addHeader("Authorization", "Bearer mc-jwt");
        request.addHeader("X-Requested-With", "XMLHttpRequest");
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtService.validateAndGetPrincipal("mc-jwt"))
                .thenReturn(new JwtService.SessionPrincipal(100000001L, "OPERATOR", "jti4", null, null, true));

        assertTrue(interceptor.preHandle(request, response, new Object()));
    }

    @Test
    void corsPreFlight_unauthenticated_passesToFrameworkHandler() throws Exception {
        // 预检不带凭据：此前 401 使跨域调用在预检阶段失败
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/v2/ops/devices");
        request.setRequestURI("/api/v2/ops/devices");
        request.addHeader("Origin", "https://cabinet.easygovm.com");
        request.addHeader("Access-Control-Request-Method", "GET");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
    }

    @Test
    void plainOptions_unauthenticated_still401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/v2/ops/devices");
        request.setRequestURI("/api/v2/ops/devices");
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(sessionCookieService.resolveTokenForPath(eq(request), eq("/api/v2/ops/devices")))
                .thenReturn(null);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> interceptor.preHandle(request, response, new Object()));
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
    }
}

package com.aicabinet.trade.config;

import com.aicabinet.trade.auth.JwtService;
import com.aicabinet.trade.auth.SessionCookieService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 未登录面收敛钉死（2026-12-27 复测）：验证码/公开配置/401 必须 no-store，
 * 内容协商必须 Vary: Accept，受保护端点错误方法未登录先 401（不得 405 枚举），
 * CORS 预检放行，Allow 不得含 TRACE。
 */
@ExtendWith(MockitoExtension.class)
class ApiResponseHeadersFilterTest {

    @Mock
    private JwtService jwtService;
    @Mock
    private SessionCookieService sessionCookieService;

    private ApiResponseHeadersFilter filter;

    @BeforeEach
    void setUp() {
        filter = new ApiResponseHeadersFilter(jwtService, sessionCookieService);
    }

    private MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        return request;
    }

    @Test
    void publicCaptcha_getsNoStoreAndVaryAccept() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/v2/auth/captcha");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chained = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chained.set(true));

        assertTrue(chained.get());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertTrue(response.getHeaders("Vary").contains("Accept"));
    }

    @Test
    void protectedWrongMethod_unauthenticated_gets401Not405() throws Exception {
        // PUT-only 端点用 GET 未登录访问：此前 handler mapping 先抛 405+Allow 可枚举
        MockHttpServletRequest request = request("GET", "/api/v2/ops/admin/rbac/me/password");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chained = new AtomicBoolean(false);
        when(sessionCookieService.resolveTokenForPath(any(), eq("/api/v2/ops/admin/rbac/me/password")))
                .thenReturn(null);

        filter.doFilter(request, response, (req, res) -> chained.set(true));

        assertFalse(chained.get());
        assertEquals(401, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertTrue(response.getContentAsString().contains("\"code\":401"));
        assertNull(response.getHeader("Allow"));
    }

    @Test
    void protectedInvalidBearer_gets401() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/v2/ops/devices");
        request.addHeader("Authorization", "Bearer bogus");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chained = new AtomicBoolean(false);
        when(jwtService.validateAndGetPrincipal("bogus"))
                .thenThrow(new IllegalArgumentException("invalid"));

        filter.doFilter(request, response, (req, res) -> chained.set(true));

        assertFalse(chained.get());
        assertEquals(401, response.getStatus());
    }

    @Test
    void protectedValidBearer_passesThrough() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/v2/ops/devices");
        request.addHeader("Authorization", "Bearer good");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chained = new AtomicBoolean(false);
        when(jwtService.validateAndGetPrincipal("good"))
                .thenReturn(new JwtService.SessionPrincipal(1L, "OPERATOR", "jti", null, null, false));

        filter.doFilter(request, response, (req, res) -> chained.set(true));

        assertTrue(chained.get());
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test
    void corsPreFlight_unauthenticated_passesThrough() throws Exception {
        MockHttpServletRequest request = request("OPTIONS", "/api/v2/ops/admin/rbac/me/password");
        request.addHeader("Origin", "https://cabinet.easygovm.com");
        request.addHeader("Access-Control-Request-Method", "PUT");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chained = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chained.set(true));

        assertTrue(chained.get());
    }

    @Test
    void allowHeader_traceAndConnectStripped() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/v2/public/help");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) ->
                ((jakarta.servlet.http.HttpServletResponse) res)
                        .setHeader("Allow", "GET, HEAD, POST, PUT, DELETE, OPTIONS, TRACE, PATCH");

        filter.doFilter(request, response, chain);

        assertEquals("GET, HEAD, POST, PUT, DELETE, OPTIONS, PATCH", response.getHeader("Allow"));
    }

    @Test
    void nonApiPath_untouched() throws Exception {
        MockHttpServletRequest request = request("GET", "/admin/devices");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chained = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chained.set(true));

        assertTrue(chained.get());
        assertNull(response.getHeader("Cache-Control"));
    }

    @Test
    void whitelistMatching_exactAndPrefix() {
        assertFalse(ApiResponseHeadersFilter.isProtectedApiPath("/api/v2/auth/login"));
        assertFalse(ApiResponseHeadersFilter.isProtectedApiPath("/api/v2/public/help"));
        assertFalse(ApiResponseHeadersFilter.isProtectedApiPath("/api/v2/payment/wechat/notify"));
        assertFalse(ApiResponseHeadersFilter.isProtectedApiPath("/api/v2/marketing/banners"));
        assertTrue(ApiResponseHeadersFilter.isProtectedApiPath("/api/v2/marketing/banners/1"));
        assertTrue(ApiResponseHeadersFilter.isProtectedApiPath("/api/v2/ops/announcements/import"));
        assertFalse(ApiResponseHeadersFilter.isProtectedApiPath("/api/csp-report"));
    }
}

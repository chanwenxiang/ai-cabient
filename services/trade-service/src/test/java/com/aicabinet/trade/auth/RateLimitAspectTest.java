package com.aicabinet.trade.auth;

import com.aicabinet.trade.service.ApiRateLimitService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.lang.annotation.Annotation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 高危4：限流切面 fail-closed——无请求上下文/无登录态拒绝，IP 型全覆盖分发。 */
@ExtendWith(MockitoExtension.class)
class RateLimitAspectTest {

    private static final long USER_ID = 10001L;
    private static final String CLIENT_IP = "203.0.113.9";

    @Mock private ApiRateLimitService rateLimitService;
    @Mock private HttpServletRequest request;

    private RateLimitAspect aspect;
    private MockedStatic<RequestContextHolder> requestContextHolder;

    @BeforeEach
    void setUp() {
        aspect = new RateLimitAspect(rateLimitService);
        requestContextHolder = mockStatic(RequestContextHolder.class);
    }

    @AfterEach
    void tearDown() {
        requestContextHolder.close();
    }

    private void withRequest() {
        ServletRequestAttributes attrs = new ServletRequestAttributes(request);
        requestContextHolder.when(RequestContextHolder::getRequestAttributes).thenReturn(attrs);
    }

    private void withoutRequest() {
        requestContextHolder.when(RequestContextHolder::getRequestAttributes).thenReturn(null);
    }

    private static RateLimited rateLimited(String value, boolean ip) {
        return new RateLimited() {
            @Override
            public Class<? extends Annotation> annotationType() {
                return RateLimited.class;
            }

            @Override
            public String value() {
                return value;
            }

            @Override
            public boolean ip() {
                return ip;
            }
        };
    }

    @Test
    void check_noRequestContext_userAction_rejectsFailClosed() {
        withoutRequest();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> aspect.check(rateLimited(ApiRateLimitService.ACTION_SEARCH, false)));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatusCode());
        verifyNoInteractions(rateLimitService);
    }

    @Test
    void check_noRequestContext_ipAction_rejectsFailClosed() {
        withoutRequest();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> aspect.check(rateLimited(ApiRateLimitService.ACTION_CAPTCHA, true)));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatusCode());
        verifyNoInteractions(rateLimitService);
    }

    @Test
    void check_ipActionBeyondCaptcha_dispatchesToIpLimit() {
        withRequest();
        when(request.getRemoteAddr()).thenReturn(CLIENT_IP);

        aspect.check(rateLimited(ApiRateLimitService.ACTION_SEARCH, true));

        verify(rateLimitService).assertIpActionAllowed(ApiRateLimitService.ACTION_SEARCH, CLIENT_IP);
    }

    @Test
    void check_captchaAnnotatedAsUserAction_fallsBackToIpLimit() {
        withRequest();
        when(request.getRemoteAddr()).thenReturn(CLIENT_IP);

        aspect.check(rateLimited(ApiRateLimitService.ACTION_CAPTCHA, false));

        verify(rateLimitService).assertIpActionAllowed(ApiRateLimitService.ACTION_CAPTCHA, CLIENT_IP);
    }

    @Test
    void check_userActionMissingUserId_rejects401() {
        withRequest();
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(null);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> aspect.check(rateLimited(ApiRateLimitService.ACTION_FEEDBACK, false)));

        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatusCode());
        verifyNoInteractions(rateLimitService);
    }

    @Test
    void check_userActionWithUserId_dispatchesToUserLimit() {
        withRequest();
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(USER_ID);

        aspect.check(rateLimited(ApiRateLimitService.ACTION_FEEDBACK, false));

        verify(rateLimitService).assertUserActionAllowed(ApiRateLimitService.ACTION_FEEDBACK, USER_ID);
    }

    @Test
    void check_unknownAction_delegatesToRegistryWhichRejects() {
        withRequest();
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(USER_ID);
        // 登记表拒绝未知 action 的断言在 ApiRateLimitServiceTest；此处只验切面不吞掉分发。
        aspect.check(rateLimited("not_a_real_action", false));

        verify(rateLimitService).assertUserActionAllowed("not_a_real_action", USER_ID);
    }
}

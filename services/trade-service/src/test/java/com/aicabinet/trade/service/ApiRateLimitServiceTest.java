package com.aicabinet.trade.service;

import com.aicabinet.trade.config.RateLimitProperties;
import com.aicabinet.trade.support.ApiMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiRateLimitServiceTest {

    @Mock private RedissonClient redisson;
    @Mock private RAtomicLong counter;
    @Mock private RAtomicLong deviceCounter;

    private ApiRateLimitService service;

    @BeforeEach
    void setUp() {
        service = new ApiRateLimitService(redisson, new RateLimitProperties(true, 2, 2, 20, 30, 60, 2));
    }

    @Test
    void assertCouponClaimAllowed_whenUnderLimit_increments() {
        when(redisson.getAtomicLong(anyString())).thenReturn(counter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);

        service.assertCouponClaimAllowed(10001L);

        verify(counter).expire(java.time.Duration.ofHours(1));
    }

    @Test
    void assertCouponClaimAllowed_staleCounterWithoutTtl_rearmsExpiry() {
        when(redisson.getAtomicLong(anyString())).thenReturn(counter);
        when(counter.get()).thenReturn(1L);
        when(counter.incrementAndGet()).thenReturn(2L);
        when(counter.remainTimeToLive()).thenReturn(-1L);

        service.assertCouponClaimAllowed(10001L);

        verify(counter).expire(java.time.Duration.ofHours(1));
    }

    @Test
    void assertCouponClaimAllowed_whenAtLimit_rejects() {
        when(redisson.getAtomicLong(anyString())).thenReturn(counter);
        when(counter.get()).thenReturn(2L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertCouponClaimAllowed(10001L));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        assertEquals(ApiMessages.TOO_MANY_COUPON_CLAIMS, ex.getReason());
        verify(counter, never()).incrementAndGet();
    }

    @Test
    void assertOrderPayAllowed_whenDisabled_skipsRedis() {
        service = new ApiRateLimitService(redisson, new RateLimitProperties(false, 2, 2, 20, 30, 60, 2));

        service.assertOrderPayAllowed(10001L);

        verify(redisson, never()).getAtomicLong(anyString());
    }

    @Test
    void assertSessionCreateAllowed_whenAtLimit_rejects() {
        when(redisson.getAtomicLong(anyString())).thenReturn(counter);
        when(counter.get()).thenReturn(2L);
        service = new ApiRateLimitService(redisson, new RateLimitProperties(true, 2, 2, 2, 2, 2, 2));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertSessionCreateAllowed(10001L));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        assertEquals(ApiMessages.TOO_MANY_SESSION_CREATES, ex.getReason());
    }

    @Test
    void assertOpenDoorAllowed_whenUnderLimit_incrementsUserAndDevice() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:open_door:10001"))).thenReturn(counter);
        when(redisson.getAtomicLong(eq("aicabinet:rate:open_door_device:DEV-1"))).thenReturn(deviceCounter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);
        when(deviceCounter.get()).thenReturn(0L);
        when(deviceCounter.incrementAndGet()).thenReturn(1L);
        service = new ApiRateLimitService(redisson, new RateLimitProperties(true, 2, 2, 2, 2, 2, 2));

        service.assertOpenDoorAllowed(10001L, "DEV-1");

        verify(counter).expire(java.time.Duration.ofHours(1));
        verify(deviceCounter).expire(java.time.Duration.ofHours(1));
    }

    @Test
    void assertOpenDoorAllowed_whenDeviceAtLimit_rejects() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:open_door:10001"))).thenReturn(counter);
        when(redisson.getAtomicLong(eq("aicabinet:rate:open_door_device:DEV-1"))).thenReturn(deviceCounter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);
        when(deviceCounter.get()).thenReturn(2L);
        service = new ApiRateLimitService(redisson, new RateLimitProperties(true, 2, 2, 2, 2, 2, 2));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertOpenDoorAllowed(10001L, "DEV-1"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        assertEquals(ApiMessages.TOO_MANY_OPENS, ex.getReason());
        verify(deviceCounter, never()).incrementAndGet();
        verify(counter, times(1)).incrementAndGet();
    }

    @Test
    void assertOpenDoorAllowed_whenDeviceIdBlank_onlyUserDimension() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:open_door:10001"))).thenReturn(counter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);
        service = new ApiRateLimitService(redisson, new RateLimitProperties(true, 2, 2, 2, 2, 2, 2));

        service.assertOpenDoorAllowed(10001L, "  ");

        verify(redisson, times(1)).getAtomicLong(anyString());
    }

    @Test
    void assertFaultReportAllowed_whenUnderLimit_countsUserKey() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:fault_report:10001"))).thenReturn(counter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);

        service.assertFaultReportAllowed(10001L);

        verify(counter).expire(java.time.Duration.ofHours(1));
    }

    @Test
    void assertFaultReportAllowed_whenAtLimit_rejectsAndDoesNotCount() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:fault_report:10001"))).thenReturn(counter);
        when(counter.get()).thenReturn(2L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertFaultReportAllowed(10001L));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        assertEquals(ApiMessages.TOO_MANY_FAULT_REPORTS, ex.getReason());
        verify(counter, never()).incrementAndGet();
    }

    // ── 安全路2：导出/附近柜/验证码/退款等新动作 ──

    @Test
    void assertExportAllowed_whenAtLimit_rejects() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:export:10001"))).thenReturn(counter);
        when(counter.get()).thenReturn((long) ApiRateLimitService.MAX_EXPORTS_PER_HOUR);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertExportAllowed(10001L));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        verify(counter, never()).incrementAndGet();
    }

    @Test
    void assertNearbyAllowed_underLimit_countsUserKey() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:nearby:10001"))).thenReturn(counter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);

        service.assertNearbyAllowed(10001L);

        verify(counter).expire(java.time.Duration.ofHours(1));
    }

    @Test
    void assertCaptchaAllowed_whenIpAtLimit_rejectsBeforeRender() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:captcha:203.0.113.9"))).thenReturn(counter);
        when(counter.get()).thenReturn((long) ApiRateLimitService.MAX_CAPTCHA_PER_MINUTE_PER_IP);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertCaptchaAllowed("203.0.113.9"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        verify(counter, never()).incrementAndGet();
    }

    @Test
    void assertCaptchaAllowed_blankIp_skips() {
        service.assertCaptchaAllowed("  ");
        verify(redisson, never()).getAtomicLong(anyString());
    }

    @Test
    void assertRefundApplyAllowed_whenAtLimit_rejects() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:refund_apply:10001"))).thenReturn(counter);
        when(counter.get()).thenReturn((long) ApiRateLimitService.MAX_REFUND_APPLIES_PER_HOUR);

        assertThrows(ResponseStatusException.class, () -> service.assertRefundApplyAllowed(10001L));
        verify(counter, never()).incrementAndGet();
    }

    // ── 高危4：@RateLimited 分发登记表 fail-closed ──

    @Test
    void assertUserActionAllowed_unknownAction_rejects500WithoutRedis() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertUserActionAllowed("not_a_real_action", 10001L));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatusCode());
        verify(redisson, never()).getAtomicLong(anyString());
    }

    @Test
    void assertUserActionAllowed_blankAction_rejects500() {
        assertThrows(ResponseStatusException.class,
                () -> service.assertUserActionAllowed("  ", 10001L));
        assertThrows(ResponseStatusException.class,
                () -> service.assertUserActionAllowed(null, 10001L));
        verify(redisson, never()).getAtomicLong(anyString());
    }

    @Test
    void assertUserActionAllowed_ipOnlyOrDeviceAction_rejects500() {
        assertThrows(ResponseStatusException.class,
                () -> service.assertUserActionAllowed(ApiRateLimitService.ACTION_CAPTCHA, 10001L));
        assertThrows(ResponseStatusException.class,
                () -> service.assertUserActionAllowed(ApiRateLimitService.ACTION_OPEN_DOOR, 10001L));
        verify(redisson, never()).getAtomicLong(anyString());
    }

    @Test
    void assertUserActionAllowed_registeredSearch_countsUserKey() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:search:10001"))).thenReturn(counter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);

        service.assertUserActionAllowed(ApiRateLimitService.ACTION_SEARCH, 10001L);

        verify(counter).expire(java.time.Duration.ofHours(1));
    }

    @Test
    void assertIpActionAllowed_unknownAction_rejects500WithoutRedis() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertIpActionAllowed("not_a_real_action", "203.0.113.9"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatusCode());
        verify(redisson, never()).getAtomicLong(anyString());
    }

    @Test
    void assertIpActionAllowed_searchBeyondCaptcha_ipLimitApplies() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:search:203.0.113.9"))).thenReturn(counter);
        when(counter.get()).thenReturn((long) ApiRateLimitService.MAX_SEARCHES_PER_HOUR);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertIpActionAllowed(ApiRateLimitService.ACTION_SEARCH, "203.0.113.9"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        verify(counter, never()).incrementAndGet();
    }

    @Test
    void assertIpActionAllowed_uploadUnderLimit_countsIpKeyMinuteWindow() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:upload:203.0.113.9"))).thenReturn(counter);
        when(counter.get()).thenReturn(0L);
        when(counter.incrementAndGet()).thenReturn(1L);

        service.assertIpActionAllowed(ApiRateLimitService.ACTION_UPLOAD, "203.0.113.9");

        verify(counter).expire(java.time.Duration.ofMinutes(1));
    }

    @Test
    void assertIpActionAllowed_openLandingAtLimit_rejects() {
        when(redisson.getAtomicLong(eq("aicabinet:rate:open_landing:203.0.113.9"))).thenReturn(counter);
        when(counter.get()).thenReturn((long) ApiRateLimitService.MAX_OPEN_LANDING_PER_MINUTE_PER_IP);

        assertThrows(ResponseStatusException.class,
                () -> service.assertIpActionAllowed(ApiRateLimitService.ACTION_OPEN_LANDING, "203.0.113.9"));
        verify(counter, never()).incrementAndGet();
    }

    @Test
    void assertIpActionAllowed_blankIp_rejects500WithoutRedis() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.assertIpActionAllowed(ApiRateLimitService.ACTION_CAPTCHA, "  "));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ex.getStatusCode());
        verify(redisson, never()).getAtomicLong(anyString());
    }

    @Test
    void assertIpActionAllowed_unknownActionStillRejectedWhenDisabled() {
        service = new ApiRateLimitService(redisson, new RateLimitProperties(false, 2, 2, 20, 30, 60, 2));

        assertThrows(ResponseStatusException.class,
                () -> service.assertIpActionAllowed("not_a_real_action", "203.0.113.9"));
        verify(redisson, never()).getAtomicLong(anyString());
    }
}

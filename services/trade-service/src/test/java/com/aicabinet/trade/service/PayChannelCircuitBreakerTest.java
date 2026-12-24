package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PayChannelCircuitBreakerTest {

    @Test
    void opensAfterThresholdAndHalfOpenProbeClosesOnSuccess() {
        AtomicLong now = new AtomicLong(1_000_000L);
        PayChannelCircuitBreaker breaker = new PayChannelCircuitBreaker(3, 60_000L, now::get);

        assertTrue(breaker.tryAcquire());
        breaker.recordFailure();
        breaker.recordFailure();
        assertFalse(breaker.isOpen());
        assertTrue(breaker.tryAcquire());
        breaker.recordFailure();
        assertTrue(breaker.isOpen());
        assertFalse(breaker.tryAcquire());

        now.addAndGet(59_999L);
        assertFalse(breaker.tryAcquire());
        now.addAndGet(1L);
        // 冷却到期只放行一个探针
        assertTrue(breaker.tryAcquire());
        assertFalse(breaker.tryAcquire());
        breaker.recordSuccess();
        assertFalse(breaker.isOpen());
        assertTrue(breaker.tryAcquire());
    }

    @Test
    void probeFailureReopensForAnotherCooldown() {
        AtomicLong now = new AtomicLong(0L);
        PayChannelCircuitBreaker breaker = new PayChannelCircuitBreaker(1, 10_000L, now::get);
        breaker.recordFailure();
        assertTrue(breaker.isOpen());
        now.addAndGet(10_000L);
        assertTrue(breaker.tryAcquire());
        breaker.recordFailure();
        assertTrue(breaker.isOpen());
        assertFalse(breaker.tryAcquire());
        now.addAndGet(10_000L);
        assertTrue(breaker.tryAcquire());
    }

    @Test
    void successResetsConsecutiveFailureCount() {
        AtomicLong now = new AtomicLong(0L);
        PayChannelCircuitBreaker breaker = new PayChannelCircuitBreaker(2, 10_000L, now::get);
        breaker.recordFailure();
        breaker.recordSuccess();
        breaker.recordFailure();
        assertFalse(breaker.isOpen());
    }
}

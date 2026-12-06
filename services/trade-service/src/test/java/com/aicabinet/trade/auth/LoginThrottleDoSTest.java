package com.aicabinet.trade.auth;

import com.aicabinet.trade.config.AuthProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CODE_REVIEW_2026-12 §04：登录锁定只按手机号维度 ⇒ 任何人对着别人的手机号故意输错，
 * 即可把该账号锁死（账号锁定型 DoS，无需持有密码）。
 *
 * <p>钉住三件事：① 同一来源错满阈值只锁该来源；② 换了来源不被同一次爆破连带锁死；
 * ③ 跨来源累计仍会在 3 倍阈值处兜底（分布式撞库不被放过）。
 */
class LoginThrottleDoSTest {

    private static final String PHONE = "13900000001";
    private static final int MAX = 5;

    private final Map<String, RAtomicLong> counters = new HashMap<>();
    private RedissonClient redisson;
    private LoginThrottleService service;

    @BeforeEach
    void setUp() {
        redisson = mock(RedissonClient.class);
        when(redisson.getAtomicLong(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return counters.computeIfAbsent(key, k -> fakeCounter());
        });
        AuthProperties props = mock(AuthProperties.class);
        when(props.loginMaxFailures()).thenReturn(MAX);
        when(props.loginLockMinutes()).thenReturn(10);
        service = new LoginThrottleService(redisson, props);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    /** 内存版 RAtomicLong：incrementAndGet / get / expire / delete 语义够用。 */
    private static RAtomicLong fakeCounter() {
        AtomicLong real = new AtomicLong();
        RAtomicLong m = mock(RAtomicLong.class);
        when(m.incrementAndGet()).thenAnswer(i -> real.incrementAndGet());
        when(m.get()).thenAnswer(i -> real.get());
        when(m.expire(any(Duration.class))).thenReturn(true);
        when(m.delete()).thenAnswer(i -> {
            real.set(0);
            return true;
        });
        return m;
    }

    private void fromIp(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @Test
    void sameSourceReachingThresholdIsLocked() {
        fromIp("203.0.113.9");
        for (int i = 0; i < MAX; i++) {
            service.recordFailure(PHONE);
        }

        assertTrue(service.isLocked(PHONE));
    }

    /** 核心反例：攻击者从 A 网段连续输错，B 网段的真实用户不能被锁死。 */
    @Test
    void otherSourceNotLockedBySameSourceBruteForce() {
        fromIp("203.0.113.9");
        for (int i = 0; i < MAX; i++) {
            service.recordFailure(PHONE);
        }
        assertTrue(service.isLocked(PHONE));

        fromIp("198.51.100.7");
        assertFalse(service.isLocked(PHONE), "换来源仍被锁 = 账号锁定型 DoS 未修好");
    }

    /** 分布式撞库兜底：跨来源累计到 3 倍阈值仍要锁。 */
    @Test
    void globalBudgetBlocksDistributedBruteForce() {
        for (int i = 0; i < MAX * 3; i++) {
            fromIp("203.0.113." + (i + 1));
            service.recordFailure(PHONE);
        }

        fromIp("198.51.100.7");
        assertTrue(service.isLocked(PHONE));
    }

    @Test
    void clearFailuresUnlocksBothDimensions() {
        fromIp("203.0.113.9");
        for (int i = 0; i < MAX; i++) {
            service.recordFailure(PHONE);
        }
        service.clearFailures(PHONE);

        assertFalse(service.isLocked(PHONE));
        assertEquals(0, service.failureCount(PHONE));
    }

    /** failureCount 服务「升级图形验证码」判定，仍应跨来源累计。 */
    @Test
    void failureCountAccumulatesAcrossSources() {
        fromIp("203.0.113.9");
        service.recordFailure(PHONE);
        fromIp("198.51.100.7");
        service.recordFailure(PHONE);

        assertEquals(2, service.failureCount(PHONE));
    }

    /** 锁定提示只在达阈值后出现，且不早于阈值（避免正常输错一次就被提示）。 */
    @Test
    void lockMessageOnlyAtThreshold() {
        fromIp("203.0.113.9");
        Optional<String> first = service.recordFailure(PHONE);
        assertTrue(first.isEmpty());

        for (int i = 1; i < MAX; i++) {
            service.recordFailure(PHONE);
        }
        assertTrue(service.isLocked(PHONE));
    }
}

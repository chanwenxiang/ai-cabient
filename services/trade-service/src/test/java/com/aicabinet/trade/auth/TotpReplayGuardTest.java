package com.aicabinet.trade.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CODE_REVIEW_2026-12 §04：TOTP 不记录已用 counter ⇒ ±1 窗口（90 秒）内可重放。
 *
 * <p>钉住三件必须成立的事：① 首次通过；② 同一 counter 第二次一律拒（重放）；
 * ③ counter 只能前进（时钟回拨后旧码不复活，且并发只有一个能把 counter 推上去）。
 */
class TotpReplayGuardTest {

    private static final long STEP = 30;
    private static final String SUBJECT = "1001";

    private RedissonClient redisson;
    private RBucket<Long> bucket;
    private TotpService service;
    private String secret;
    private long counter;
    private String code;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisson = mock(RedissonClient.class);
        bucket = mock(RBucket.class);
        doReturn(bucket).when(redisson).getBucket(anyString());
        service = new TotpService(redisson);
        secret = service.generateSecret();
        counter = Instant.now().getEpochSecond() / STEP;
        code = service.generateCode(secret, counter);
    }

    @Test
    void firstConsumePasses() {
        when(bucket.get()).thenReturn(null);
        when(bucket.compareAndSet(isNull(), eq(counter))).thenReturn(true);

        assertTrue(service.verifyAndConsume(secret, code, SUBJECT));
        verify(bucket).expire(org.mockito.ArgumentMatchers.any(java.time.Duration.class));
    }

    /** 重放：同一码第二次提交，Redis 里已是同一 counter ⇒ 直接拒，不再 CAS。 */
    @Test
    void replaySameCounterRejected() {
        when(bucket.get()).thenReturn(counter);

        assertFalse(service.verifyAndConsume(secret, code, SUBJECT));
    }

    /** 时间前进：新 counter 更大 ⇒ 允许覆盖（CAS 成功）。 */
    @Test
    void newerCounterAccepted() {
        long nextCode = counter + 1;
        String nextOtp = service.generateCode(secret, nextCode);
        when(bucket.get()).thenReturn(counter);
        when(bucket.compareAndSet(eq(counter), eq(nextCode))).thenReturn(true);

        assertTrue(service.verifyAndConsume(secret, nextOtp, SUBJECT));
    }

    /** 时钟回拨后旧码不能复活：更小的 counter 一律拒。 */
    @Test
    void olderCounterRejected() {
        // 用 counter-1 的码；Redis 里已存 counter（更大）
        String older = service.generateCode(secret, counter - 1);
        when(bucket.get()).thenReturn(counter);

        assertFalse(service.verifyAndConsume(secret, older, SUBJECT));
    }

    /** 并发争抢同一个 counter：CAS 失败方必须判假，不能因为「码是对的」就放行。 */
    @Test
    void concurrentLoserRejected() {
        when(bucket.get()).thenReturn(null);
        when(bucket.compareAndSet(isNull(), eq(counter))).thenReturn(false);

        assertFalse(service.verifyAndConsume(secret, code, SUBJECT));
    }

    /** 未注入 Redis 时 fail-loud：绝不能静默退化成「只校验不消费」。 */
    @Test
    void missingRedissonFailsLoud() {
        TotpService bare = new TotpService(null);

        assertThrows(IllegalStateException.class, () -> bare.verifyAndConsume(secret, code, SUBJECT));
    }
}

package com.aicabinet.jiangyi.config;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA-436 单实例守卫负向验证：抢到锁放行、抢不到锁 fail-loud 拒绝启动、
 * 关闭开关/Redis 不可达不误杀、续租只续自己的锁、释放用 owner 比对删除。
 */
class SingleInstanceGuardTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> ops = mock(ValueOperations.class);

    private SingleInstanceGuard guard(boolean enabled) {
        when(redis.opsForValue()).thenReturn(ops);
        return new SingleInstanceGuard(redis, enabled);
    }

    @Test
    void acquireSucceedsWhenLockFree() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        assertTrue(guard(true).acquire());
    }

    @Test
    void acquireRefusesWhenAnotherInstanceHoldsLock() {
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> guard(true).acquire());
    }

    @Test
    void acquireSkippedWhenGuardDisabled() {
        // 关闭开关后不应触碰 Redis
        assertTrue(guard(false).acquire());
        verify(ops, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void acquireSkippedWhenRedisUnavailable() {
        SingleInstanceGuard g = new SingleInstanceGuard(null, true);
        assertDoesNotThrow(g::acquire);
    }

    @Test
    void renewUsesSetIfPresentToOnlyExtendOwnLock() {
        guard(true).renew();
        // 续租必须用 setIfPresent（比对 owner），而非无条件 set，避免覆盖他人的锁
        verify(ops).setIfPresent(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void releaseUsesOwnerComparedDelete() {
        guard(true).release();
        // 释放必须走 owner 比对删除的 Lua（redis.execute），不能裸 del（R19-19 fencing 语义）
        verify(redis).execute(any(), any(java.util.List.class), anyString());
    }
}

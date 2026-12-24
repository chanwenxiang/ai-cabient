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

    /**
     * 🔴 P1-15：续租必须是「**先比对 owner 再改 TTL**」。
     *
     * <p>原实现用 {@code setIfPresent(key, owner, ttl)} —— 那是「key 存在就 set」，
     * **不比对值** ⇒ 锁被新实例 SETNX 抢走后，本实例的续租会把 owner 改写回自己，
     * 与注释语义完全相反。这条用例同时钉住「不再调用 setIfPresent」。
     */
    @Test
    void renewExtendsOnlyWhenOwnerMatches() {
        when(redis.execute(any(), any(java.util.List.class), anyString(), anyString()))
                .thenReturn(1L);
        guard(true).renew();
        verify(redis).execute(any(), any(java.util.List.class), anyString(), anyString());
        verify(ops, never()).setIfPresent(anyString(), anyString(), any(Duration.class));
        verify(ops, never()).set(anyString(), anyString(), any(Duration.class));
    }

    /** 锁已不归本实例（Lua 返回 0）⇒ 不覆盖、不报成功（只打 error 日志）。 */
    @Test
    void renewDoesNotOverwriteForeignLock() {
        when(redis.execute(any(), any(java.util.List.class), anyString(), anyString()))
                .thenReturn(0L);
        assertDoesNotThrow(() -> guard(true).renew());
        verify(ops, never()).setIfPresent(anyString(), anyString(), any(Duration.class));
    }

    /** 批次B：曾持有锁后续租被拒 ⇒ 触发停服动作（防双实例并存继续服务）。 */
    @Test
    void renewRefusedAfterAcquire_triggersShutdown() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(redis.execute(any(), any(java.util.List.class), anyString(), anyString()))
                .thenReturn(0L);
        java.util.concurrent.atomic.AtomicBoolean shutdown =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        SingleInstanceGuard g = new SingleInstanceGuard(redis, true, () -> shutdown.set(true));
        assertTrue(g.acquire());
        g.renew();
        assertTrue(shutdown.get(), "丢锁必须停服");
    }

    @Test
    void releaseUsesOwnerComparedDelete() {
        guard(true).release();
        // 释放必须走 owner 比对删除的 Lua（redis.execute），不能裸 del（R19-19 fencing 语义）
        verify(redis).execute(any(), any(java.util.List.class), anyString());
    }
}

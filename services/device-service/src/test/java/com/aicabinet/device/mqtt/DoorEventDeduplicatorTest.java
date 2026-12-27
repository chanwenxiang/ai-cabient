package com.aicabinet.device.mqtt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DoorEventDeduplicatorTest {

    @Mock StringRedisTemplate redis;
    @Mock ValueOperations<String, String> valueOps;

    /** M11：seen 只读不写键——未 mark 的事件可反复处理（crash 窗口不丢）。 */
    @Test
    void seen_isFalseUntilMarked() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        assertFalse(deduplicator.seen("S1", "OPEN", "seq:1"));
        assertFalse(deduplicator.seen("S1", "OPEN", "seq:1"), "未 mark 前重投可再处理");

        deduplicator.mark("S1", "OPEN", "seq:1");

        assertTrue(deduplicator.seen("S1", "OPEN", "seq:1"));
        assertFalse(deduplicator.seen("S1", "OPEN", "seq:2"), "不同 fingerprint 不去重");
    }

    @Test
    void differentSessions_notDuplicate() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        deduplicator.mark("S1", "OPEN", "");
        assertFalse(deduplicator.seen("S2", "OPEN", ""));
        assertTrue(deduplicator.seen("S1", "OPEN", ""));
    }

    /** M11：转发失败不 mark → 重投后 seen=false 可再次转发。 */
    @Test
    void failureWithoutMark_allowsRetryForward() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        assertFalse(deduplicator.seen("S1", "CLOSED", "seq:1"));
        assertFalse(deduplicator.seen("S1", "CLOSED", "seq:1"));
        deduplicator.mark("S1", "CLOSED", "seq:1");
        assertTrue(deduplicator.seen("S1", "CLOSED", "seq:1"));
    }

    /** M11/Q7：Redis seen 只读（hasKey）、mark 写入（SET + TTL 60s），跨实例共享。 */
    @Test
    void redisSeen_falseUntilMark_secondInstanceBlocked() {
        Map<String, String> store = new ConcurrentHashMap<>();
        when(redis.hasKey(anyString())).thenAnswer(inv -> store.containsKey(inv.getArgument(0)));
        when(redis.opsForValue()).thenReturn(valueOps);
        doAnswer(inv -> {
            store.put(inv.getArgument(0), "1");
            return null;
        }).when(valueOps).set(anyString(), eq("1"), any(Duration.class));

        DoorEventDeduplicator a = new DoorEventDeduplicator(redis);
        DoorEventDeduplicator b = new DoorEventDeduplicator(redis);

        assertFalse(a.seen("S-Q7", "CLOSED", "seq:1"));
        a.mark("S-Q7", "CLOSED", "seq:1");

        assertTrue(b.seen("S-Q7", "CLOSED", "seq:1"));
        verify(valueOps, times(1)).set(
                eq("aicabinet:door-dedup:S-Q7:CLOSED:seq:1"),
                eq("1"),
                eq(Duration.ofMillis(60_000)));
        verify(redis, times(2)).hasKey("aicabinet:door-dedup:S-Q7:CLOSED:seq:1");
    }

    /** Redis 异常时 seen/mark 均回退本地，行为与本地模式一致。 */
    @Test
    void redisFailure_fallsBackToLocalDedup() {
        when(redis.hasKey(anyString())).thenThrow(new IllegalStateException("redis down"));
        when(redis.opsForValue()).thenThrow(new IllegalStateException("redis down"));

        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator(redis);
        assertFalse(deduplicator.seen("S-R", "OPEN", "seq:1"));
        deduplicator.mark("S-R", "OPEN", "seq:1");
        assertTrue(deduplicator.seen("S-R", "OPEN", "seq:1"));
    }

    /** A6：同 session+state 60s 转发超 30 次 → 第 31 次被限流拒绝（防 eventSeq 换值刷量）。 */
    @Test
    void forwardSlot_rateLimited_after30PerWindow() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        for (int i = 1; i <= 30; i++) {
            assertTrue(deduplicator.tryAcquireForwardSlot("S-RL", "OPEN"),
                    "第 " + i + " 次不应被限流");
        }
        // 换 eventSeq 指纹也绕不过窗口限流（键只含 session+state）
        assertFalse(deduplicator.tryAcquireForwardSlot("S-RL", "OPEN"));
        // 不同 session/state 互不影响
        assertTrue(deduplicator.tryAcquireForwardSlot("S-RL", "CLOSED"));
        assertTrue(deduplicator.tryAcquireForwardSlot("S-OTHER", "OPEN"));
    }

    /** A6：null 参数不参与限流（防御式直通，与 seen/mark 行为一致）。 */
    @Test
    void forwardSlot_nullArgsAlwaysAllowed() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        assertTrue(deduplicator.tryAcquireForwardSlot(null, "OPEN"));
        assertTrue(deduplicator.tryAcquireForwardSlot("S", null));
    }

    /**
     * P3：窗口键过期后必须被清掉——原实现只 {@code computeIfAbsent} 插入、从不 remove，
     * 设备每换一个新 sessionId 就永久多一个键（本地堆缓慢泄漏）。
     */
    @Test
    void forwardWindows_staleKeysEvicted() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        for (int i = 0; i < 40; i++) {
            assertTrue(deduplicator.tryAcquireForwardSlot("S-EVICT-" + i, "OPEN"));
        }

        assertEquals(0, deduplicator.evictStaleForwardWindows(System.currentTimeMillis()),
                "未过期的窗口不得被清（否则限流形同虚设）");
        assertEquals(40, deduplicator.evictStaleForwardWindows(System.currentTimeMillis() + 60_001),
                "窗口内名额全部过期后键必须被清掉");
    }

    /**
     * 批次A：Redis 正常时 mark 双写本地表，原先只有故障路径 localSeen 才淘汰 → 只增不减。
     * mark 必须机会式清掉过期键（反射预置 300 条已过期记录驱动，不真等 60s）。
     */
    @Test
    @SuppressWarnings("unchecked")
    void mark_evictsExpiredLocalEntries() throws Exception {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        var recentField = DoorEventDeduplicator.class.getDeclaredField("recent");
        recentField.setAccessible(true);
        Map<String, Long> recent = (Map<String, Long>) recentField.get(deduplicator);
        long expiredAt = System.currentTimeMillis() - 61_000;
        for (int i = 0; i < 300; i++) {
            recent.put("stale-" + i, expiredAt);
        }

        deduplicator.mark("S-FRESH", "OPEN", "seq:1");

        assertEquals(1, recent.size(), "过期键应被 mark 触发的淘汰清掉，只剩刚写入的一条");
        assertTrue(deduplicator.seen("S-FRESH", "OPEN", "seq:1"));
    }

    /** §04#18：in-flight 抢占是原子的——在途期间同事件的第二份投递必须抢不到。 */
    @Test
    void tryClaimForward_isExclusiveWhileInFlight() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();

        var first = deduplicator.tryClaimForward("S-INFLIGHT", "CLOSED", "seq:1");
        assertTrue(first.isPresent());
        assertTrue(deduplicator.tryClaimForward("S-INFLIGHT", "CLOSED", "seq:1").isEmpty(),
                "先看后写的窗口已被 SET NX 堵住：第二份投递不得并行转发");
        assertTrue(deduplicator.tryClaimForward("S-INFLIGHT", "CLOSED", "seq:2").isPresent(),
                "不同 fingerprint 是不同事件，不互相阻塞");

        deduplicator.releaseForward("S-INFLIGHT", "CLOSED", "seq:1", first.orElseThrow());
        assertTrue(deduplicator.tryClaimForward("S-INFLIGHT", "CLOSED", "seq:1").isPresent(),
                "转发失败/结束后，重投必须能重新抢占（否则事件被假去重拖到超时）");
    }

    /** §04#18：释放只认自己的 token——过期后别人重新抢占的键不能被迟到的 release 删掉。 */
    @Test
    void releaseForward_ignoresForeignToken() {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();

        var stale = deduplicator.tryClaimForward("S-STALE", "CLOSED", "seq:1").orElseThrow();
        var current = deduplicator.tryClaimForward("S-STALE-2", "CLOSED", "seq:1").orElseThrow();

        // 迟到的释放（stale 与 current 不是同一份抢占）
        deduplicator.releaseForward("S-STALE-2", "CLOSED", "seq:1", stale);

        assertTrue(deduplicator.tryClaimForward("S-STALE-2", "CLOSED", "seq:1").isEmpty(),
                "他人仍在途的抢占不得被误删");
        deduplicator.releaseForward("S-STALE-2", "CLOSED", "seq:1", current);
    }

    /** U-D6：Redis 故障期只落本地的 mark，Redis 恢复后 seen 仍须命中本地。 */
    @Test
    void seen_afterRedisRecovery_checksLocalMark() {
        // 本地 mark 命中后 seen 不再查 Redis，hasKey stub 会触发 UnnecessaryStubbing。
        when(redis.opsForValue()).thenReturn(valueOps);
        doAnswer(inv -> {
            throw new IllegalStateException("redis down");
        }).when(valueOps).set(anyString(), eq("1"), any(Duration.class));

        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator(redis);
        deduplicator.mark("S-REC", "OPEN", "seq:1");
        assertTrue(deduplicator.seen("S-REC", "OPEN", "seq:1"),
                "Redis 已恢复但无键时，本地 mark 必须挡住重复转发");
    }

    /** U-D6：本地 in-flight 抢占在 Redis 恢复后仍挡第二份。 */
    @Test
    void tryClaimForward_localInflightBlocksAfterRedisRecovery() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new IllegalStateException("redis down"))
                .thenReturn(true);

        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator(redis);
        assertTrue(deduplicator.tryClaimForward("S-INF", "OPEN", "seq:1").isPresent());
        assertTrue(deduplicator.tryClaimForward("S-INF", "OPEN", "seq:1").isEmpty(),
                "故障期本地抢占未释放，恢复后不得放行第二份");
    }

    /** U-D6：并发 claimLocal 只有一个赢家。 */
    @Test
    void tryClaimForward_concurrentOnlyOneWins() throws Exception {
        DoorEventDeduplicator deduplicator = new DoorEventDeduplicator();
        int threads = 16;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        var latch = new java.util.concurrent.CountDownLatch(1);
        var wins = new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                latch.await();
                if (deduplicator.tryClaimForward("S-CONC", "OPEN", "seq:1").isPresent()) {
                    wins.incrementAndGet();
                }
                return null;
            }));
        }
        latch.countDown();
        for (var f : futures) {
            f.get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertEquals(1, wins.get());
    }
}

package com.aicabinet.jiangyi.tracker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AU-061：tracker 面 orderNo 归属校验 + Redis key 字符集/长度约束。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CommandTrackerTest {

    @Mock private StringRedisTemplate redis;
    @Mock private ZSetOperations<String, String> zSet;
    @Mock private HashOperations<String, Object, Object> hash;

    private CommandTracker tracker;

    @BeforeEach
    void setUp() {
        when(redis.opsForZSet()).thenReturn(zSet);
        when(redis.opsForHash()).thenReturn(hash);
        tracker = new CommandTracker(redis);
    }

    @Test
    void complete_openByForeignDevice_cannotRevokeVictimPending() {
        when(hash.get("jiangyi:cmd:open:1234567890123123456789", "deviceId")).thenReturn("D-VICTIM");

        boolean acked = tracker.complete(CommandTracker.Kind.OPEN, "1234567890123123456789", "D-ATTACKER");

        assertFalse(acked);
        verify(zSet, never()).remove(anyString(), eq("1234567890123123456789"));
        verify(hash, never()).put(anyString(), eq("status"), eq("ACKED"));
    }

    @Test
    void complete_withoutPendingRegistration_doesNotCreateOrphanHash() {
        when(hash.get("jiangyi:cmd:close:9876543210987654321098", "deviceId")).thenReturn(null);

        boolean acked = tracker.complete(CommandTracker.Kind.CLOSE, "9876543210987654321098", "D-1");

        assertFalse(acked);
        verify(hash, never()).put(anyString(), anyString(), any());
        verify(zSet, never()).remove(anyString(), anyString());
    }

    @Test
    void complete_byRegisteredOwner_succeeds() {
        when(hash.get("jiangyi:cmd:open:1112223334445556667778", "deviceId")).thenReturn("D-1");

        boolean acked = tracker.complete(CommandTracker.Kind.OPEN, "1112223334445556667778", "D-1");

        assertTrue(acked);
        verify(zSet).remove("jiangyi:cmd:open:pending", "1112223334445556667778");
        verify(hash).put("jiangyi:cmd:open:1112223334445556667778", "status", "ACKED");
    }

    @Test
    void register_unsafeKeyChars_skipsRedisWrites() {
        // 固件可传任意串：含空格/冒号/换行的 orderNo 不得进键空间
        tracker.register(CommandTracker.Kind.CLOSE, "evil key:jiangyi:cmd:x\n", "D-1", "id-1");

        verify(zSet, never()).add(anyString(), anyString(), anyDouble());
        verify(hash, never()).putAll(anyString(), any(Map.class));
    }

    @Test
    void register_over64Chars_skipsRedisWrites() {
        tracker.register(CommandTracker.Kind.CLOSE, "7".repeat(65), "D-1", "id-1");

        verify(zSet, never()).add(anyString(), anyString(), anyDouble());
        verify(hash, never()).putAll(anyString(), any(Map.class));
    }

    @Test
    void register_normalNumericSessionId_writesPending() {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(), any(), any(), any(), any(), any(), any())).thenReturn(1L);

        assertTrue(tracker.register(CommandTracker.Kind.CLOSE, "1728000000000123456789", "D-1", "id-1"));

        // §04#17：owner 校验与写 pending 合并进一段 Lua（KEYS[3] 为空 = 非 OPEN，不写 recent 索引）
        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of("jiangyi:cmd:close:1728000000000123456789",
                        "jiangyi:cmd:close:pending", "")),
                eq("1728000000000123456789"), eq("D-1"), anyString(), eq("id-1"),
                anyString(), anyString());
    }

    @Test
    void register_openAlsoWritesRecentLookupIndex() {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(), any(), any(), any(), any(), any(), any())).thenReturn(1L);

        assertTrue(tracker.register(CommandTracker.Kind.OPEN, "1728000000000123456789", "D-1", "id-1"));

        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of("jiangyi:cmd:open:1728000000000123456789",
                        "jiangyi:cmd:open:pending", CommandTracker.openRecentKey("D-1"))),
                eq("1728000000000123456789"), eq("D-1"), anyString(), eq("id-1"),
                anyString(), anyString());
    }

    /** §04#17：同一 sessionId 已被别的设备登记 ⇒ Lua 返回 0，register 拒绝登记且不改写原记录。 */
    @Test
    void register_foreignOwner_isRejectedWithoutOverwrite() {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(), any(), any(), any(), any(), any(), any())).thenReturn(0L);

        assertFalse(tracker.register(CommandTracker.Kind.CLOSE,
                "1728000000000123456789", "D-ATTACKER", "id-1"));

        verify(zSet, never()).add(anyString(), anyString(), anyDouble());
        verify(hash, never()).putAll(anyString(), any(Map.class));
    }

    @Test
    void recentOpen_returnsLatestMatchingDeviceWithinWindow() {
        String sessionId = "1728000000000123456789";
        double issuedAt = (double) System.currentTimeMillis();
        when(zSet.reverseRangeByScoreWithScores(
                eq(CommandTracker.openRecentKey("D-1")), anyDouble(), anyDouble(), eq(0L), eq(1L)))
                .thenReturn(Set.of(new DefaultTypedTuple<>(sessionId, issuedAt)));
        when(hash.entries("jiangyi:cmd:open:" + sessionId))
                .thenReturn(Map.of("deviceId", "D-1"));

        Optional<CommandTracker.RecentOpen> result = tracker.recentOpen("D-1", 30_000L);

        assertTrue(result.isPresent());
        assertEquals(sessionId, result.orElseThrow().sessionId());
    }

    @Test
    void recentOpen_rejectsSessionOwnedByAnotherDevice() {
        String sessionId = "1728000000000123456789";
        when(zSet.reverseRangeByScoreWithScores(
                eq(CommandTracker.openRecentKey("D-1")), anyDouble(), anyDouble(), eq(0L), eq(1L)))
                .thenReturn(Set.of(new DefaultTypedTuple<>(sessionId, (double) System.currentTimeMillis())));
        when(hash.entries("jiangyi:cmd:open:" + sessionId))
                .thenReturn(Map.of("deviceId", "D-OTHER"));

        assertTrue(tracker.recentOpen("D-1", 30_000L).isEmpty());
    }

    @Test
    void evict_openAlsoRemovesRecentLookupIndex() {
        when(hash.get("jiangyi:cmd:open:1728000000000123456789", "deviceId")).thenReturn("D-1");

        tracker.evict(CommandTracker.Kind.OPEN, "1728000000000123456789");

        verify(zSet).remove(CommandTracker.openRecentKey("D-1"), "1728000000000123456789");
    }

    @Test
    void complete_unsafeKey_skipsRedisWrites() {
        assertFalse(tracker.complete(CommandTracker.Kind.CLOSE, "a".repeat(100), "D-1"));
        verify(zSet, never()).remove(anyString(), anyString());
    }

    @Test
    void registerModel_usesAtomicDeviceNxRegistration() {
        when(redis.execute(org.mockito.ArgumentMatchers.any(
                        org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of(CommandTracker.modelDeviceKey("D-1"), "jiangyi:cmd:model:pending",
                        "jiangyi:cmd:model:9")),
                eq("9"), eq("D-1"), eq("id-1"), anyString(), anyString())).thenReturn(1L);

        assertTrue(tracker.register(CommandTracker.Kind.MODEL, "9", "D-1", "id-1"));

        verify(redis).execute(org.mockito.ArgumentMatchers.any(
                        org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of(CommandTracker.modelDeviceKey("D-1"), "jiangyi:cmd:model:pending",
                        "jiangyi:cmd:model:9")),
                eq("9"), eq("D-1"), eq("id-1"), anyString(), anyString());
    }

    @Test
    void registerModel_existingDeviceMarker_rejectsWithoutSecondPending() {
        when(redis.execute(org.mockito.ArgumentMatchers.any(
                        org.springframework.data.redis.core.script.RedisScript.class),
                org.mockito.ArgumentMatchers.anyList(), eq("10"), eq("D-1"), eq("id-1"),
                anyString(), anyString())).thenReturn(0L);

        assertFalse(tracker.register(CommandTracker.Kind.MODEL, "10", "D-1", "id-1"));

        verify(zSet, never()).add(anyString(), anyString(), anyDouble());
        verify(hash, never()).putAll(anyString(), any(Map.class));
    }

    @Test
    void completeByDeviceModel_confirmsOnlyMarkerDeploymentAtomically() {
        when(redis.execute(org.mockito.ArgumentMatchers.any(
                        org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of(CommandTracker.modelDeviceKey("D-1"), "jiangyi:cmd:model:pending")),
                eq("D-1"), eq("jiangyi:cmd:model:"))).thenReturn(1L);

        assertEquals(1, tracker.completeByDevice(CommandTracker.Kind.MODEL, "D-1"));

        verify(redis).execute(org.mockito.ArgumentMatchers.any(
                        org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of(CommandTracker.modelDeviceKey("D-1"), "jiangyi:cmd:model:pending")),
                eq("D-1"), eq("jiangyi:cmd:model:"));
        verify(zSet, never()).remove(anyString(), eq("8"));
    }

    @Test
    void evictModel_releasesOnlyMatchingDeviceMarker() {
        when(hash.get("jiangyi:cmd:model:9", "deviceId")).thenReturn("D-1");

        tracker.evict(CommandTracker.Kind.MODEL, "9");

        verify(redis).execute(org.mockito.ArgumentMatchers.any(
                        org.springframework.data.redis.core.script.RedisScript.class),
                eq(List.of("jiangyi:cmd:model:9", "jiangyi:cmd:model:pending",
                        CommandTracker.modelDeviceKey("D-1"))), eq("9"));
        verify(redis, never()).delete("jiangyi:cmd:model:9");
    }

    /** P3 看门狗扫描无界：due 必须把 offset/limit 透传给 ZSET 分页查询。 */
    @Test
    void due_passesOffsetAndLimitToZsetPageQuery() {
        // double 参数必须用浮点字面量匹配：eq(1_000L) 类型为 Long，与 Double(1000.0) equals 不等
        when(zSet.rangeByScoreWithScores(eq("jiangyi:cmd:open:pending"),
                eq(Double.NEGATIVE_INFINITY), eq(1_000.0), eq(0L), eq(200L)))
                .thenReturn(Set.of(new DefaultTypedTuple<>("s-1", 500.0)));
        when(hash.entries("jiangyi:cmd:open:s-1"))
                .thenReturn(Map.of("deviceId", "D-1", "identifier", "id-1"));

        List<CommandTracker.Pending> due = tracker.due(CommandTracker.Kind.OPEN, 1_000L, 0, 200);

        assertEquals(1, due.size());
        assertEquals("s-1", due.get(0).sessionId());
        verify(zSet, never()).rangeByScoreWithScores(anyString(), anyDouble(), anyDouble());
    }

    @Test
    void due_nonPositiveLimitReturnsEmptyWithoutQuery() {
        assertTrue(tracker.due(CommandTracker.Kind.OPEN, 1_000L, 0, 0).isEmpty());
        verify(zSet, never()).rangeByScoreWithScores(anyString(), anyDouble(), anyDouble(),
                anyLong(), anyLong());
    }
}

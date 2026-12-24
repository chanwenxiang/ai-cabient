package com.aicabinet.jiangyi.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.common.security.InternalApiProperties;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.Decision;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.KnownState;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class DeviceTokenIssueGuardTest {

    private static DeviceTokenIssueGuard guard(StringRedisTemplate redis, String trustedProxyCidrs) {
        return new DeviceTokenIssueGuard(redis,
                new InternalApiProperties(null, null, trustedProxyCidrs, false),
                "test-secret-for-guard-0123456789", 2, 6, 600, 30, 3, 3600);
    }

    private static HttpServletRequest request(String remoteAddr, String realIp, String xff) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn(remoteAddr);
        when(request.getHeader("X-Real-IP")).thenReturn(realIp);
        when(request.getHeader("X-Forwarded-For")).thenReturn(xff);
        return request;
    }

    @Test
    void fingerprint_groupsBySlash24AndIsHashOnly() {
        DeviceTokenIssueGuard guard = guard(mock(StringRedisTemplate.class), null);
        String a = guard.fingerprint(request("203.0.113.10", null, null));
        String b = guard.fingerprint(request("203.0.113.200", null, null));
        String c = guard.fingerprint(request("203.0.114.10", null, null));

        assertEquals(a, b);
        assertNotEquals(a, c);
        assertEquals(32, a.length());
        assertTrue(a.matches("[0-9a-f]{32}"));
    }

    @Test
    void fingerprint_ignoresForwardedHeadersWhenProxyNotTrusted() {
        DeviceTokenIssueGuard guard = guard(mock(StringRedisTemplate.class), null);
        // 直连攻击者自填 XFF/X-Real-IP 不能伪装成真机来源网络
        String spoofed = guard.fingerprint(request("198.51.100.9", "203.0.113.10", "203.0.113.10"));
        String direct = guard.fingerprint(request("198.51.100.9", null, null));
        assertEquals(direct, spoofed);
    }

    @Test
    void fingerprint_trustedProxyPrefersRealIpOverXffLeftValue() {
        DeviceTokenIssueGuard guard = guard(mock(StringRedisTemplate.class), "172.18.0.0/16");
        // nginx 覆写 X-Real-IP；XFF 左值客户端可自填，必须以 X-Real-IP 为准
        String viaProxy = guard.fingerprint(
                request("172.18.0.5", "203.0.113.10", "192.0.2.77, 203.0.113.10"));
        String direct = guard.fingerprint(request("203.0.113.99", null, null));
        assertEquals(direct, viaProxy);

        // 无合法 X-Real-IP 时才兜底 XFF 左值
        String xffOnly = guard.fingerprint(request("172.18.0.5", "not-an-ip", "203.0.113.10"));
        assertEquals(direct, xffOnly);

        // 直连地址不在可信代理网段内时转发头一律忽略
        String untrusted = guard.fingerprint(request("198.51.100.9", "203.0.113.10", null));
        assertNotEquals(direct, untrusted);
    }

    @Test
    void toNetwork_ipv6Slash64AndInvalid() {
        assertEquals(DeviceTokenIssueGuard.toNetwork("2001:db8:1:2::1"),
                DeviceTokenIssueGuard.toNetwork("2001:db8:1:2:ffff::9"));
        assertNotEquals(DeviceTokenIssueGuard.toNetwork("2001:db8:1:2::1"),
                DeviceTokenIssueGuard.toNetwork("2001:db8:1:3::1"));
        assertEquals("unknown", DeviceTokenIssueGuard.toNetwork("not-an-ip"));
        assertEquals("unknown", DeviceTokenIssueGuard.toNetwork(null));
        assertEquals("unknown", DeviceTokenIssueGuard.toNetwork("999.1.1.1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void tryAcquire_mapsScriptResultAndPassesThresholds() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), any(), anyString(), anyString(),
                anyString(), anyString())).thenReturn(List.of(1L, 1L, 0L, 2L, -1L));
        DeviceTokenIssueGuard guard = guard(redis, null);

        Decision decision = guard.tryAcquire("SN-1", "fp-1");

        assertTrue(decision.allowed());
        assertTrue(decision.knownSource());
        assertEquals(2L, decision.perSourceCount());
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(any(RedisScript.class), keys.capture(),
                org.mockito.ArgumentMatchers.eq("600"),
                org.mockito.ArgumentMatchers.eq("2"),
                org.mockito.ArgumentMatchers.eq("6"),
                org.mockito.ArgumentMatchers.eq("fp-1"));
        // Redis key 只含哈希，不含原始 SN
        assertTrue(keys.getValue().stream().noneMatch(k -> k.contains("SN-1")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void peekKnown_statesAndRedisFailure() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hash);
        DeviceTokenIssueGuard guard = guard(redis, null);

        when(hash.hasKey(anyString(), anyString())).thenReturn(true);
        assertEquals(KnownState.KNOWN, guard.peekKnown("SN-1", "fp-1"));

        when(hash.hasKey(anyString(), anyString())).thenReturn(false);
        when(hash.size(anyString())).thenReturn(0L);
        assertEquals(KnownState.FIRST_SEEN, guard.peekKnown("SN-1", "fp-1"));

        when(hash.size(anyString())).thenReturn(2L);
        assertEquals(KnownState.NEW_SOURCE, guard.peekKnown("SN-1", "fp-1"));

        when(hash.hasKey(anyString(), anyString()))
                .thenThrow(new IllegalStateException("redis down"));
        assertEquals(KnownState.UNAVAILABLE, guard.peekKnown("SN-1", "fp-1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordSuccessfulIssue_evictsOldestBeyondCapButNotCurrent() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hash = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hash);
        when(hash.entries(anyString())).thenReturn(Map.of(
                "fp-oldest", "1000",
                "fp-mid", "2000",
                "fp-newer", "3000",
                "fp-current", "4000"));
        DeviceTokenIssueGuard guard = guard(redis, null);

        guard.recordSuccessfulIssue("SN-1", "fp-current");

        verify(hash).delete(anyString(), org.mockito.ArgumentMatchers.eq("fp-oldest"));
    }
}

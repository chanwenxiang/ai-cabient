package com.aicabinet.jiangyi.ws;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P2 鉴权缓存单测：指纹 key、TTL 过期、失效摘除、TTL=0 禁用。 */
class WsAuthCacheTest {

    private final AtomicLong clock = new AtomicLong(1_000L);

    @Test
    void validWithinTtlAndExpiresAfter() {
        WsAuthCache cache = new WsAuthCache(10_000L, clock::get);
        assertFalse(cache.isValid("token-a", "dev-1", "id-1"));

        cache.put("token-a", "dev-1", "id-1");
        assertTrue(cache.isValid("token-a", "dev-1", "id-1"));

        clock.addAndGet(10_001L);
        assertFalse(cache.isValid("token-a", "dev-1", "id-1"));
    }

    @Test
    void keyBindsTokenFingerprintDeviceAndIdentifier() {
        WsAuthCache cache = new WsAuthCache(10_000L, clock::get);
        cache.put("token-a", "dev-1", "id-1");

        assertFalse(cache.isValid("token-b", "dev-1", "id-1"));
        assertFalse(cache.isValid("token-a", "dev-2", "id-1"));
        assertFalse(cache.isValid("token-a", "dev-1", "id-2"));
        assertTrue(cache.isValid("token-a", "dev-1", "id-1"));
    }

    @Test
    void invalidateAndZeroTtlDisable() {
        WsAuthCache cache = new WsAuthCache(10_000L, clock::get);
        cache.put("token-a", "dev-1", "id-1");
        cache.invalidate("token-a", "dev-1", "id-1");
        assertFalse(cache.isValid("token-a", "dev-1", "id-1"));

        WsAuthCache disabled = new WsAuthCache(0L, clock::get);
        disabled.put("token-a", "dev-1", "id-1");
        assertFalse(disabled.isValid("token-a", "dev-1", "id-1"));
        assertEquals(0, disabled.size());
    }

    @Test
    void fingerprintIsStableAndNotTheToken() {
        assertEquals(WsAuthCache.fingerprint("token-a"), WsAuthCache.fingerprint("token-a"));
        assertNotEquals("token-a", WsAuthCache.fingerprint("token-a"));
        assertNotEquals(WsAuthCache.fingerprint("token-a"), WsAuthCache.fingerprint("token-b"));
    }
}

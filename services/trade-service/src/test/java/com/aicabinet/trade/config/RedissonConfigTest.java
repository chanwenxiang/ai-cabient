package com.aicabinet.trade.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RedissonConfigTest {

    @Test
    void redisAddressUsesTlsOnlyWhenEnabled() {
        assertEquals("redis://cache:6379", RedissonConfig.redisAddress("cache", "6379", false));
        assertEquals("rediss://cache:6380", RedissonConfig.redisAddress("cache", "6380", true));
    }
}

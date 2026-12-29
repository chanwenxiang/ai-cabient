package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 2026-12-29 后端非资金审查：手机号占用锁 key 统一（已写未跑，无 PC shell）。
 * 各入口（注册/换绑/绑定/建运营/建商户成员/改号）必须共用同一 key，
 * 否则跨入口并发可双占同号。
 */
class PhoneOccupancyLockKeysTest {

    @Test
    void samePhoneSameKeyAcrossEntries() {
        assertEquals(PhoneOccupancyLockKeys.of("13800000000"),
                PhoneOccupancyLockKeys.of(" 13800000000 "));
        assertEquals("user:phone-occupancy:13800000000",
                PhoneOccupancyLockKeys.of("13800000000"));
    }

    @Test
    void differentPhonesDifferentKeys() {
        assertNotEquals(PhoneOccupancyLockKeys.of("13800000000"),
                PhoneOccupancyLockKeys.of("13900000000"));
    }
}

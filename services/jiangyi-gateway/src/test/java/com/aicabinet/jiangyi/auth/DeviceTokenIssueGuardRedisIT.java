package com.aicabinet.jiangyi.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aicabinet.common.security.InternalApiProperties;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.Decision;
import com.aicabinet.jiangyi.auth.DeviceTokenIssueGuard.KnownState;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 双维度配额真实 Redis 语义（Lua）：未知来源刷量打满 per-SN 总量后，
 * 已知来源仍可领取（独立配额）；per-SN+来源阈值对每个来源独立生效。
 */
@Testcontainers(disabledWithoutDocker = true)
class DeviceTokenIssueGuardRedisIT {

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private DeviceTokenIssueGuard guard(StringRedisTemplate template) {
        // per-SN+来源阈值 2、未知总量阈值 6、窗口 600s、已知集上限 3
        return new DeviceTokenIssueGuard(template,
                new InternalApiProperties(null, null, null, false),
                "test-secret-for-guard-0123456789", 2, 6, 600, 30, 3, 3600);
    }

    @Test
    void unknownFloodExhaustsTotalButKnownSourceStillAllowed() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                redis.getHost(), redis.getMappedPort(6379));
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        try {
            DeviceTokenIssueGuard guard = guard(template);
            String sn = "SN-IT-1";

            // 真机首次领取建立已知来源基线
            Decision first = guard.tryAcquire(sn, "fp-home");
            assertTrue(first.allowed());
            assertTrue(first.firstSeen());
            assertFalse(first.knownSource());
            guard.recordSuccessfulIssue(sn, "fp-home");
            assertEquals(KnownState.KNOWN, guard.peekKnown(sn, "fp-home"));
            assertEquals(KnownState.NEW_SOURCE, guard.peekKnown(sn, "fp-elsewhere"));

            // 异地未知来源刷量：6 个不同来源各 1 次打满未知总量（首次基线已占 1）
            int allowedUnknown = 0;
            for (int i = 0; i < 10; i++) {
                if (guard.tryAcquire(sn, "fp-attacker-" + i).allowed()) {
                    allowedUnknown++;
                }
            }
            assertTrue(allowedUnknown < 10, "未知总量阈值应拒绝超出部分");
            assertFalse(guard.tryAcquire(sn, "fp-attacker-new").allowed());

            // 已知来源不受未知总量挤占，仍可领取（只受 per-SN+来源阈值 2 约束）
            Decision homeAgain = guard.tryAcquire(sn, "fp-home");
            assertTrue(homeAgain.allowed());
            assertTrue(homeAgain.knownSource());
        } finally {
            factory.destroy();
        }
    }

    @Test
    void perSourceThresholdIsIndependentPerSource() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                redis.getHost(), redis.getMappedPort(6379));
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        try {
            DeviceTokenIssueGuard guard = guard(template);
            String sn = "SN-IT-2";

            assertTrue(guard.tryAcquire(sn, "fp-a").allowed());
            assertTrue(guard.tryAcquire(sn, "fp-a").allowed());
            assertFalse(guard.tryAcquire(sn, "fp-a").allowed());
            // 另一来源有自己的 per-SN+来源配额，不被 fp-a 的突发挤占
            assertTrue(guard.tryAcquire(sn, "fp-b").allowed());
        } finally {
            factory.destroy();
        }
    }
}

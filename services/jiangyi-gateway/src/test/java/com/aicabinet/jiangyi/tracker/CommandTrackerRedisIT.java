package com.aicabinet.jiangyi.tracker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class CommandTrackerRedisIT {

    private static final String OPEN_PENDING = "jiangyi:cmd:open:pending";

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Test
    void evictOpen_requiresUnchangedPullFailedFlag() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                redis.getHost(), redis.getMappedPort(6379));
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        try {
            CommandTracker tracker = new CommandTracker(template);
            tracker.register(CommandTracker.Kind.OPEN, "session-race", "device-1", "id-1");
            tracker.markPullFailed(CommandTracker.Kind.OPEN, "session-race", "device-1");

            assertFalse(tracker.evictOpenIfPullFailedUnchanged("session-race", false));
            assertTrue(template.hasKey("jiangyi:cmd:open:session-race"));
            assertTrue(template.opsForZSet().score(OPEN_PENDING, "session-race") != null);

            assertTrue(tracker.evictOpenIfPullFailedUnchanged("session-race", true));
            assertFalse(template.hasKey("jiangyi:cmd:open:session-race"));
            assertFalse(template.opsForZSet().score(OPEN_PENDING, "session-race") != null);

            tracker.register(CommandTracker.Kind.OPEN, "session-unchanged", "device-1", "id-1");
            assertTrue(tracker.evictOpenIfPullFailedUnchanged("session-unchanged", false));
            assertFalse(template.hasKey("jiangyi:cmd:open:session-unchanged"));
        } finally {
            factory.destroy();
        }
    }
}

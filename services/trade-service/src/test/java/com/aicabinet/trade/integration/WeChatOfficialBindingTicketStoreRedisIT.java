package com.aicabinet.trade.integration;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aicabinet.trade.service.WeChatOfficialBindingTicketStore;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class WeChatOfficialBindingTicketStoreRedisIT {

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Test
    void wrongNonceDoesNotConsumeTicket() {
        Config config = new Config();
        config.useSingleServer().setAddress("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
        RedissonClient redisson = Redisson.create(config);
        try {
            WeChatOfficialBindingTicketStore store = new WeChatOfficialBindingTicketStore(redisson);
            WeChatOfficialBindingTicketStore.Issued issued = store.issue(100L, "gh_test", "browser-nonce");

            assertTrue(store.consume(issued.ticket(), "wrong-nonce").isEmpty());
            assertTrue(store.consume(issued.ticket(), "browser-nonce").isPresent());
            assertTrue(store.consume(issued.ticket(), "browser-nonce").isEmpty());
        } finally {
            redisson.shutdown();
        }
    }
}

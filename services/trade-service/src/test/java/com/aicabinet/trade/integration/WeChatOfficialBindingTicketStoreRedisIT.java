package com.aicabinet.trade.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aicabinet.trade.service.WeChatOfficialBindingTicketStore;
import java.util.Optional;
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

    @Test
    void wrongBridgeCsrfDoesNotConsumeConfirmTokenAndConsumeTicketIsOneTime() {
        Config config = new Config();
        config.useSingleServer().setAddress("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
        RedissonClient redisson = Redisson.create(config);
        try {
            WeChatOfficialBindingTicketStore store = new WeChatOfficialBindingTicketStore(redisson);
            WeChatOfficialBindingTicketStore.Issued issued = store.issue(100L, "gh_test", "browser-nonce");
            String confirmToken = store.issueConfirmToken(issued.ticket(), "bridge-csrf-1");

            // 错误或缺失 CSRF 不得消费合法用户的确认 token
            assertTrue(store.consumeConfirmToken(confirmToken, "wrong-csrf").isEmpty());
            assertTrue(store.consumeConfirmToken(confirmToken, null).isEmpty());
            // 正确 CSRF 原子消费一次后立刻失效
            assertEquals(Optional.of(issued.ticket()), store.consumeConfirmToken(confirmToken, "bridge-csrf-1"));
            assertTrue(store.consumeConfirmToken(confirmToken, "bridge-csrf-1").isEmpty());

            // 原票在确认换票时原子消费，5 分钟内不可二次换票
            assertTrue(store.consumeTicket(issued.ticket()).isPresent());
            assertTrue(store.consumeTicket(issued.ticket()).isEmpty());
        } finally {
            redisson.shutdown();
        }
    }
}

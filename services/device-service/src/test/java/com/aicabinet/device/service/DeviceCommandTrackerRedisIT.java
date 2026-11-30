package com.aicabinet.device.service;

import com.aicabinet.device.client.TradeServiceClient;
import com.aicabinet.device.metrics.DeviceMqttMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.mockito.Mockito;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

@Testcontainers(disabledWithoutDocker = true)
class DeviceCommandTrackerRedisIT {

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @Test
    void processExpiry_whenAckAlreadyTerminal_doesNotOverwriteOrNotify() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        String commandId = "cmd-ack-wins";
        template.opsForHash().putAll("aicabinet:device-cmd:" + commandId, Map.of(
                "commandId", commandId,
                "deviceId", "CAB-001",
                "sessionId", "sess-ack-wins",
                "status", "ACKED",
                "success", "true",
                "publishedAtMs", "1000",
                "updatedAtMs", "2000"));

        TradeServiceClient tradeClient = Mockito.mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), template, tradeClient, false);
        try {
            ReflectionTestUtils.invokeMethod(tracker, "processExpiry",
                    new DeviceCommandTracker.CommandStatus(commandId, "CAB-001", "sess-ack-wins",
                            "PENDING", null, 1000L, 2000L),
                    Instant.now().toEpochMilli());

            assertEquals("ACKED", template.opsForHash().get("aicabinet:device-cmd:" + commandId, "status"));
            verify(tradeClient, never()).openDoorFailed(anyString(), anyString());
        } finally {
            tracker.stop();
            factory.destroy();
        }
    }

    @Test
    void processExpiry_whenStillPending_writesTimeoutAndNotifiesOnce() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        String commandId = "cmd-timeout-wins";
        template.opsForHash().putAll("aicabinet:device-cmd:" + commandId, Map.of(
                "commandId", commandId,
                "deviceId", "CAB-001",
                "sessionId", "sess-timeout-wins",
                "status", "PENDING",
                "success", "",
                "publishedAtMs", "1000",
                "updatedAtMs", "1000"));

        TradeServiceClient tradeClient = Mockito.mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), template, tradeClient, false);
        try {
            ReflectionTestUtils.invokeMethod(tracker, "processExpiry",
                    new DeviceCommandTracker.CommandStatus(commandId, "CAB-001", "sess-timeout-wins",
                            "PENDING", null, 1000L, 1000L),
                    Instant.now().toEpochMilli());

            assertEquals("TIMEOUT", template.opsForHash().get("aicabinet:device-cmd:" + commandId, "status"));
            verify(tradeClient, timeout(2000)).openDoorFailed("sess-timeout-wins", "开门指令确认超时");
        } finally {
            tracker.stop();
            factory.destroy();
        }
    }
}

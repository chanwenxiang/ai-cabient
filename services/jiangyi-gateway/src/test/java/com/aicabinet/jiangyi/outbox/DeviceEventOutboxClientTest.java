package com.aicabinet.jiangyi.outbox;

import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 网关 outbox 入队客户端单测（V596）：直发入队、trade 不可达暂存 Redis、补入队清理、
 * bizKey 只含不可变业务元素。
 */
class DeviceEventOutboxClientTest {

    private TradeInternalClient trade;
    private StringRedisTemplate redis;
    private HashOperations<String, Object, Object> hashOps;
    private ZSetOperations<String, String> zsetOps;
    private DeviceEventOutboxClient client;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        trade = Mockito.mock(TradeInternalClient.class);
        redis = Mockito.mock(StringRedisTemplate.class);
        hashOps = Mockito.mock(HashOperations.class);
        zsetOps = Mockito.mock(ZSetOperations.class);
        when(redis.opsForHash()).thenReturn(hashOps);
        when(redis.opsForZSet()).thenReturn(zsetOps);
        client = new DeviceEventOutboxClient(trade, redis,
                new ObjectMapper().findAndRegisterModules(), 21_600_000L);
    }

    @Test
    void enqueueOpenFailedDirectToTrade() {
        client.enqueueOpenFailed("S1", "开锁失败", "D1", false);
        verify(trade).enqueueDeviceEventOutbox(eq("OPEN_FAILED"),
                eq("OPEN_FAILED:S1:false"), eq("S1"), eq("D1"), anyString());
        verify(redis, never()).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void tradeDownStagesInRedis() {
        Mockito.doThrow(new IllegalStateException("trade down"))
                .when(trade).enqueueDeviceEventOutbox(anyString(), anyString(),
                        anyString(), anyString(), anyString());

        client.enqueueOpenFailed("S1", "开锁失败", "D1", true);

        // 第16轮：暂存改一段 Lua 原子写（hash 全字段+TTL+due 一起落），不再分步 put
        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(),
                anyString(), eq("OPEN_FAILED"), eq("OPEN_FAILED:S1:true"), eq("S1"), eq("D1"),
                anyString(), anyString(), anyString());
    }

    @Test
    void flushStagingEnqueuesAndCleansUp() {
        String bizKey = "OPEN_FAILED:S1:true";
        when(zsetOps.rangeByScore(eq("jiangyi:outbox:staging:due"),
                anyDouble(), anyDouble(), anyLong(), anyLong())).thenReturn(Set.of(bizKey));
        Map<Object, Object> fields = new LinkedHashMap<>();
        fields.put("eventType", "OPEN_FAILED");
        fields.put("sessionId", "S1");
        fields.put("deviceId", "D1");
        fields.put("payloadJson", "{\"sessionId\":\"S1\"}");
        fields.put("attempts", "1");
        fields.put("createdAt", String.valueOf(System.currentTimeMillis()));
        fields.put("alerted", "false");
        when(hashOps.entries(anyString())).thenReturn(fields);

        client.flushStaging();

        verify(trade).enqueueDeviceEventOutbox(eq("OPEN_FAILED"), eq(bizKey),
                eq("S1"), eq("D1"), eq("{\"sessionId\":\"S1\"}"));
        verify(redis).delete(anyString());
        verify(zsetOps).remove("jiangyi:outbox:staging:due", bizKey);
    }

    @Test
    void recognitionBizKeyUsesOnlyImmutableItems() {
        VisionRecognitionResultDto first = recognition(Instant.parse("2026-12-24T00:00:00Z"), 2);
        VisionRecognitionResultDto retryLater = recognition(Instant.parse("2026-12-24T00:05:00Z"), 2);
        VisionRecognitionResultDto secondReview = recognition(Instant.parse("2026-12-24T00:05:00Z"), 3);
        // occurredAt 不同不换键（重报幂等）；items 不同换键（二次甄别不被首报吞）
        assertEquals(DeviceEventOutboxClient.recognitionBizKey(first),
                DeviceEventOutboxClient.recognitionBizKey(retryLater));
        assertNotEquals(DeviceEventOutboxClient.recognitionBizKey(first),
                DeviceEventOutboxClient.recognitionBizKey(secondReview));
    }

    @Test
    void enqueueRecognitionRawDirectToTradeWithContentKey() {
        String raw = "{\"orderNo\":\"S1\",\"forms\":[{\"classId\":1,\"quantity\":2}]}";
        client.enqueueRecognitionRaw("S1", "D1", raw);
        verify(trade).enqueueDeviceEventOutbox(eq("RECOGNITION_RAW"),
                eq(DeviceEventOutboxClient.recognitionRawBizKey("S1", "D1", raw)),
                eq("S1"), eq("D1"), eq(raw));
    }

    @Test
    void recognitionRawBizKeyImmutableAndCorrectionNotSwallowed() {
        String first = "{\"orderNo\":\"S1\",\"forms\":[{\"classId\":1,\"quantity\":1}]}";
        String correction = "{\"orderNo\":\"S1\",\"forms\":[{\"classId\":1,\"quantity\":2}]}";
        // 同原文重报同键（幂等）；更正报文不同键（不被首报吞）；空单号退设备维度
        assertEquals(DeviceEventOutboxClient.recognitionRawBizKey("S1", "D1", first),
                DeviceEventOutboxClient.recognitionRawBizKey("S1", "D1", first));
        assertNotEquals(DeviceEventOutboxClient.recognitionRawBizKey("S1", "D1", first),
                DeviceEventOutboxClient.recognitionRawBizKey("S1", "D1", correction));
        org.junit.jupiter.api.Assertions.assertTrue(
                DeviceEventOutboxClient.recognitionRawBizKey(null, "D1", first)
                        .startsWith("RECOGNITION_RAW:device:D1:"));
    }

    /** 第16轮：设备上报超长 sessionId 时 bizKey 须有界（biz_key 列宽 160），且同值同键。 */
    @Test
    void openFailedBizKey_longSessionId_boundedAndStable() {
        String longSession = "S".repeat(500);
        String key = DeviceEventOutboxClient.openFailedBizKey(longSession, true);
        org.junit.jupiter.api.Assertions.assertTrue(key.length() <= 160, key);
        assertEquals(key, DeviceEventOutboxClient.openFailedBizKey(longSession, true));
        assertNotEquals(key, DeviceEventOutboxClient.openFailedBizKey(longSession + "x", true));
    }

    @Test
    void backoffDoublesAndCaps() {
        assertEquals(15_000L, DeviceEventOutboxClient.backoffMs(1));
        assertEquals(30_000L, DeviceEventOutboxClient.backoffMs(2));
        assertEquals(900_000L, DeviceEventOutboxClient.backoffMs(20));
    }

    /** U-D1：门事件入本地持久队列（Redis 暂存），不进 trade outbox 表。 */
    @Test
    void enqueueDoorEventStagesLocally() {
        client.enqueueDoorEvent("S1", "D1", com.aicabinet.common.enums.DoorState.OPEN, 123L);
        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(), anyString(), eq("DOOR_EVENT"), eq("DOOR_EVENT:S1:OPEN"),
                eq("S1"), eq("D1"), anyString(), anyString(), anyString());
        verify(trade, never()).enqueueDeviceEventOutbox(anyString(), anyString(),
                anyString(), anyString(), anyString());
    }

    /** U-D1：暂存门事件 flush 时直接重投 trade door-event 并清理。 */
    @Test
    void flushDoorEventRedeliversToTrade() {
        String bizKey = "DOOR_EVENT:S1:CLOSED";
        when(zsetOps.rangeByScore(eq("jiangyi:outbox:staging:due"),
                anyDouble(), anyDouble(), anyLong(), anyLong())).thenReturn(Set.of(bizKey));
        Map<Object, Object> fields = new LinkedHashMap<>();
        fields.put("eventType", "DOOR_EVENT");
        fields.put("sessionId", "S1");
        fields.put("deviceId", "D1");
        fields.put("payloadJson",
                "{\"sessionId\":\"S1\",\"deviceId\":\"D1\","
                        + "\"doorState\":\"CLOSED\",\"occurredAtMs\":123}");
        fields.put("attempts", "0");
        fields.put("createdAt", String.valueOf(System.currentTimeMillis()));
        fields.put("alerted", "false");
        when(hashOps.entries(anyString())).thenReturn(fields);

        client.flushStaging();

        verify(trade).doorEvent(argThat(req -> "S1".equals(req.sessionId())
                && "D1".equals(req.deviceId())
                && req.doorState() == com.aicabinet.common.enums.DoorState.CLOSED));
        verify(redis).delete(anyString());
        verify(zsetOps).remove("jiangyi:outbox:staging:due", bizKey);
    }

    /** U-D2：recognize-timeout 暂存 flush 重投，成因透传。 */
    @Test
    void flushRecognizeTimeoutRedeliversToTrade() {
        String bizKey = DeviceEventOutboxClient.recognizeTimeoutBizKey(
                "S1", "DEVICE_ERROR_ORDER", "人工复核");
        when(zsetOps.rangeByScore(eq("jiangyi:outbox:staging:due"),
                anyDouble(), anyDouble(), anyLong(), anyLong())).thenReturn(Set.of(bizKey));
        Map<Object, Object> fields = new LinkedHashMap<>();
        fields.put("eventType", "RECOGNIZE_TIMEOUT");
        fields.put("sessionId", "S1");
        fields.put("deviceId", "D1");
        fields.put("payloadJson",
                "{\"sessionId\":\"S1\",\"deviceId\":\"D1\","
                        + "\"cause\":\"DEVICE_ERROR_ORDER\",\"vendorDetail\":\"人工复核\"}");
        fields.put("attempts", "0");
        fields.put("createdAt", String.valueOf(System.currentTimeMillis()));
        fields.put("alerted", "false");
        when(hashOps.entries(anyString())).thenReturn(fields);

        client.flushStaging();

        verify(trade).recognizeTimeout("S1", "D1", "DEVICE_ERROR_ORDER", "人工复核");
        verify(redis).delete(anyString());
    }

    private VisionRecognitionResultDto recognition(Instant occurredAt, int quantity) {
        return new VisionRecognitionResultDto("S1", "D1", null, null,
                List.of(new VisionRecognitionResultDto.Item("SKU-1", quantity, 1.0)),
                1.0, false, "jiangyi-v1", null, "JIANGYI", occurredAt, false);
    }
}

package com.aicabinet.jiangyi.ws;

import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.client.TradeInternalClient.JiangyiDeviceView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P2「WS 鉴权缓存+异步发送」单测：短 TTL 缓存命中不查 trade、TTL 过期重查、
 * 吊销（tokenVersion/authEnabled）TTL 内放行/过期后生效、心跳快速路径不阻塞于 trade、
 * 慢客户端不阻塞其他会话、队列满关键消息断开而非静默丢弃、发送超时断开、PONG 可丢。
 */
@ExtendWith(MockitoExtension.class)
class DeviceWebSocketHandlerWsCacheQueueTest {

    private static final String IDENTIFIER = "CQYB11253";
    private static final String DEVICE_ID = "100000000001";
    private static final String IDENTIFIER_2 = "CQYB11254";
    private static final String DEVICE_ID_2 = "100000000002";
    private static final String SECRET_32 = "jiangyi-test-secret-0123456789abcdef!";
    private static final long TTL_MS = 10_000L;

    @Mock private TradeInternalClient tradeInternalClient;
    @Mock private com.aicabinet.jiangyi.tracker.CommandTracker commandTracker;

    private DeviceTokenService tokenService;
    private String validToken;
    private final AtomicLong clock = new AtomicLong(1_000_000L);

    @BeforeEach
    void setUp() {
        tokenService = new DeviceTokenService(SECRET_32, 3600);
        validToken = tokenService.issue(device(DEVICE_ID, IDENTIFIER, 0L, true));
        lenient().when(tradeInternalClient.device(DEVICE_ID))
                .thenReturn(Optional.of(device(DEVICE_ID, IDENTIFIER, 0L, true)));
    }

    private JiangyiDeviceView device(String deviceId, String identifier,
                                     long tokenVersion, boolean authEnabled) {
        return new JiangyiDeviceView(deviceId, "SN-" + deviceId, identifier, "model76", null,
                "BOUND", tokenVersion, Instant.now(), null, authEnabled);
    }

    private DeviceWebSocketHandler handler(int queueCapacity, long sendTimeoutMs) {
        return new DeviceWebSocketHandler(tradeInternalClient, tokenService, commandTracker,
                TTL_MS, queueCapacity, sendTimeoutMs, clock::get);
    }

    private WebSocketSession session(String token, String deviceId, String identifier, String sessionId) {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(DeviceHandshakeInterceptor.ATTR_IDENTIFIER, identifier);
        attrs.put(DeviceHandshakeInterceptor.ATTR_DEVICE_ID, deviceId);
        attrs.put(DeviceHandshakeInterceptor.ATTR_TOKEN, token);
        when(session.getAttributes()).thenReturn(attrs);
        lenient().when(session.isOpen()).thenReturn(true);
        lenient().when(session.getId()).thenReturn(sessionId);
        return session;
    }

    private WebSocketSession onlineSession() {
        return session(validToken, DEVICE_ID, IDENTIFIER, "s1");
    }

    private void heartbeat(DeviceWebSocketHandler handler, WebSocketSession session) {
        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));
    }

    @Test
    void cacheHit_heartbeatDownlinkAndAckSkipTradeDeviceLookup() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        clearInvocations(tradeInternalClient);

        heartbeat(handler, session);
        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-1"));
        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"openDoorSure\",\"msgContent\":\"SESS-1\"}"));

        verify(tradeInternalClient, never()).device(any());
        assertTrue(handler.authCacheHitCount() >= 2, "下行与回执帧应命中鉴权缓存");
        verify(session, timeout(1000).times(2)).sendMessage(any());
        assertNotNull(handler.lastSeenAt(IDENTIFIER));
    }

    @Test
    void ttlExpiry_rechecksTradeOnNextDownlink() {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        clearInvocations(tradeInternalClient);

        clock.addAndGet(TTL_MS + 1);
        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-TTL"));

        verify(tradeInternalClient, times(1)).device(DEVICE_ID);
    }

    @Test
    void revocation_tokenVersionBumpAppliesOnlyAfterTtl() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        when(tradeInternalClient.device(DEVICE_ID))
                .thenReturn(Optional.of(device(DEVICE_ID, IDENTIFIER, 1L, true)));

        // 明确语义：TTL 内仍放行（换取 trade 抖动隔离），吊销最迟 TTL 后生效。
        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-WITHIN-TTL"));

        clock.addAndGet(TTL_MS + 1);
        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-AFTER-TTL"));
        verify(session).close(CloseStatus.POLICY_VIOLATION);
        verify(tradeInternalClient, timeout(1000)).wsOffline(DEVICE_ID);
        assertFalse(handler.isOnline(IDENTIFIER));
    }

    @Test
    void revocation_authEnabledOffAppliesAfterTtl() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        when(tradeInternalClient.device(DEVICE_ID))
                .thenReturn(Optional.of(device(DEVICE_ID, IDENTIFIER, 0L, false)));

        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-WITHIN-TTL"));

        clock.addAndGet(TTL_MS + 1);
        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-AFTER-TTL"));
        verify(session).close(CloseStatus.POLICY_VIOLATION);
        assertFalse(handler.isOnline(IDENTIFIER));
    }

    @Test
    void heartbeatFastPath_pongAndReturnNotBlockedByTradeWhenCacheExpired() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        clock.addAndGet(TTL_MS + 1);
        clearInvocations(tradeInternalClient);
        CountDownLatch deviceEntered = new CountDownLatch(1);
        CountDownLatch releaseDevice = new CountDownLatch(1);
        when(tradeInternalClient.device(DEVICE_ID)).thenAnswer(invocation -> {
            deviceEntered.countDown();
            releaseDevice.await(5, TimeUnit.SECONDS);
            return Optional.of(device(DEVICE_ID, IDENTIFIER, 0L, true));
        });

        long startedAt = System.nanoTime();
        heartbeat(handler, session);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertTrue(elapsedMs < 1_000L, "心跳线程不得同步等待 trade，实际 " + elapsedMs + "ms");
        // trade 仍被异步复核占用时 PONG 已发出。
        verify(session, timeout(1000)).sendMessage(any());
        assertTrue(deviceEntered.await(2, TimeUnit.SECONDS), "缓存过期应触发异步复核");
        assertNotNull(handler.lastSeenAt(IDENTIFIER));
        releaseDevice.countDown();
    }

    @Test
    void tradeUnavailable_withinCacheSendsAfterExpiryKeepsConnection() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        when(tradeInternalClient.device(DEVICE_ID))
                .thenThrow(new ResourceAccessException("trade down"));

        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-CACHED"));

        clock.addAndGet(TTL_MS + 1);
        // 过期后沿用 P1-13：依赖不可用返回 false 跳过本次发送，但不断连。
        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-EXPIRED"));
        verify(session, never()).close(any());
        assertTrue(handler.isOnline(IDENTIFIER));
    }

    @Test
    void slowClient_doesNotBlockOtherSessionDownlink() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession slow = onlineSession();
        String token2 = tokenService.issue(device(DEVICE_ID_2, IDENTIFIER_2, 0L, true));
        WebSocketSession fast = session(token2, DEVICE_ID_2, IDENTIFIER_2, "s2");
        lenient().when(tradeInternalClient.device(DEVICE_ID_2))
                .thenReturn(Optional.of(device(DEVICE_ID_2, IDENTIFIER_2, 0L, true)));
        connectAndDrainDoorQuery(handler, slow);
        connectAndDrainDoorQuery(handler, fast);

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(slow).sendMessage(any());

        AtomicBoolean slowResult = new AtomicBoolean();
        Thread slowThread = new Thread(
                () -> slowResult.set(handler.sendOpenDoor(IDENTIFIER, "SESS-SLOW")));
        slowThread.start();
        assertTrue(entered.await(2, TimeUnit.SECONDS));

        long startedAt = System.nanoTime();
        assertTrue(handler.sendOpenDoor(IDENTIFIER_2, "SESS-FAST"));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        assertTrue(elapsedMs < 2_000L, "慢会话不得阻塞其他会话，实际 " + elapsedMs + "ms");
        assertTrue(slowThread.isAlive());

        release.countDown();
        slowThread.join(2_000L);
        assertTrue(slowResult.get());
    }

    @Test
    void queueFull_criticalMessageClosesSessionInsteadOfSilentDrop() throws Exception {
        DeviceWebSocketHandler handler = handler(2, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(session).sendMessage(any());

        Thread first = new Thread(() -> handler.sendOpenDoor(IDENTIFIER, "SESS-1"));
        first.start();
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        Thread second = new Thread(() -> handler.sendOpenDoor(IDENTIFIER, "SESS-2"));
        Thread third = new Thread(() -> handler.sendOpenDoor(IDENTIFIER, "SESS-3"));
        second.start();
        third.start();
        Thread.sleep(300L);

        // 1 在途 + 2 排队已满：下一条关键指令返回 false 并断开会话触发重连，不静默丢弃。
        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-4"));
        verify(session).close(CloseStatus.POLICY_VIOLATION);
        assertEquals(1L, handler.queueFullCount());
        assertFalse(handler.isOnline(IDENTIFIER));

        release.countDown();
        first.join(2_000L);
        second.join(2_000L);
        third.join(2_000L);
    }

    @Test
    void sendTimeout_closesSlowClientAndReturnsFalse() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 300L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(session).sendMessage(any());

        long startedAt = System.nanoTime();
        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-TIMEOUT"));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertTrue(elapsedMs < 3_000L, "发送须有界返回，实际 " + elapsedMs + "ms");
        verify(session, timeout(1000)).close(CloseStatus.POLICY_VIOLATION);
        assertTrue(handler.sendTimeoutCount() >= 1L);
        assertFalse(handler.isOnline(IDENTIFIER));
        release.countDown();
    }

    @Test
    void pongDroppedWhenQueueFull_withoutClosingSession() throws Exception {
        DeviceWebSocketHandler handler = handler(1, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(session).sendMessage(any());

        AtomicBoolean firstResult = new AtomicBoolean();
        AtomicBoolean secondResult = new AtomicBoolean();
        Thread first = new Thread(
                () -> firstResult.set(handler.sendOpenDoor(IDENTIFIER, "SESS-1")));
        first.start();
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        Thread second = new Thread(
                () -> secondResult.set(handler.sendOpenDoor(IDENTIFIER, "SESS-2")));
        second.start();
        Thread.sleep(300L);

        heartbeat(handler, session);

        assertEquals(1L, handler.pongDroppedCount());
        verify(session, never()).close(any());
        release.countDown();
        first.join(2_000L);
        second.join(2_000L);
        assertTrue(firstResult.get());
        assertTrue(secondResult.get());
    }

    @Test
    void downlinkOrderIsFifoPerSession() throws Exception {
        DeviceWebSocketHandler handler = handler(64, 5_000L);
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-1"));
        assertTrue(handler.sendOpenStockDoor(IDENTIFIER, "STK-1"));
        assertTrue(handler.sendModelUpdate(IDENTIFIER, "m1", "http://m", "http://t", 1));

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, times(3)).sendMessage(captor.capture());
        ObjectMapper mapper = new ObjectMapper();
        List<String> types = captor.getAllValues().stream()
                .map(message -> {
                    try {
                        return mapper.readTree(message.getPayload()).path("msgType").asText();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                })
                .toList();
        assertEquals(List.of("openDoor", "sendOpenStockDoor", "updateModel"), types);
    }

    /**
     * 2026-12-25：建连会自动下发一帧门磁查询（getDoorState，可丢弃下行）。
     * 排空该帧并清调用记录，让业务用例的 sendMessage 计数/载荷断言仍只针对被测指令。
     */
    private void connectAndDrainDoorQuery(DeviceWebSocketHandler h, WebSocketSession s) {
        try {
            h.afterConnectionEstablished(s);
            verify(s, timeout(1000)).sendMessage(any());
        } catch (Exception e) {
            throw new AssertionError("建连自动门磁帧（getDoorState）未按预期发出：" + e, e);
        }
        org.mockito.Mockito.clearInvocations(s);
    }

}

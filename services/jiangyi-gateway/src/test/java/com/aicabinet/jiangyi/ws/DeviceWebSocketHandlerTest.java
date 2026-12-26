package com.aicabinet.jiangyi.ws;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.client.TradeInternalClient.JiangyiDeviceView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * WS 通道（CB-022 一期 + CB-023 二期模型面）单测：
 * updateModel 下发报文契约（V16 §4.3.2.9 + 2026-10-19 真云对齐补 status:200）/
 * downloadModelNotify 宽容解析（对象/字符串/缺 modelName 三形态）/
 * 心跳固定回 PONG（真机发 PING，log3 实证）/ *Sure 回执分发 / 未知消息 WARN 台账（不当业务数据）。
 */
@ExtendWith(MockitoExtension.class)
class DeviceWebSocketHandlerTest {

    private static final String IDENTIFIER = "CQYB11253";
    private static final String DEVICE_ID = "100000000001";
    private static final String SECRET_32 = "jiangyi-test-secret-0123456789abcdef!";

    @Mock private TradeInternalClient tradeInternalClient;
    @Mock private com.aicabinet.jiangyi.tracker.CommandTracker commandTracker;

    private DeviceTokenService tokenService;
    private DeviceWebSocketHandler handler;
    private String validToken;

    @BeforeEach
    void setUp() {
        tokenService = new DeviceTokenService(SECRET_32, 3600);
        validToken = tokenService.issue(device(0L));
        handler = new DeviceWebSocketHandler(tradeInternalClient, tokenService, commandTracker);
        org.mockito.Mockito.lenient().when(tradeInternalClient.device(DEVICE_ID))
                .thenReturn(Optional.of(device(0L)));
    }

    private JiangyiDeviceView device(long tokenVersion) {
        return new JiangyiDeviceView(DEVICE_ID, "SN-1", IDENTIFIER, "model76", null,
                "BOUND", tokenVersion, Instant.now(), null, true);
    }

    /** 最小可用 WS 会话 mock：attributes 带 identifier/deviceId/token，isOpen=true。 */
    private WebSocketSession onlineSession() {
        return onlineSession(validToken, "s1");
    }

    private WebSocketSession onlineSession(String token, String sessionId) {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(DeviceHandshakeInterceptor.ATTR_IDENTIFIER, IDENTIFIER);
        attrs.put(DeviceHandshakeInterceptor.ATTR_DEVICE_ID, DEVICE_ID);
        attrs.put(DeviceHandshakeInterceptor.ATTR_TOKEN, token);
        when(session.getAttributes()).thenReturn(attrs);
        org.mockito.Mockito.lenient().when(session.isOpen()).thenReturn(true);
        org.mockito.Mockito.lenient().when(session.getId()).thenReturn(sessionId);
        return session;
    }

    /** P2：TTL=0 禁用鉴权缓存，复核回到逐帧/逐发送全量校验（WA-004 原语义）。 */
    private DeviceWebSocketHandler handlerWithoutAuthCache() {
        return new DeviceWebSocketHandler(tradeInternalClient, tokenService, commandTracker,
                0L, 64, 5_000L, System::currentTimeMillis);
    }

    // —— P1-13：依赖不可用 ≠ 认证失败 ————————————————————————————————

    /**
     * 🔴 主判据：trade 连不上（连接拒绝/超时）⇒ 判为依赖不可用 ⇒ 保持连接。
     *
     * <p>原实现一刀切 failClosed：trade 抖动会踢掉全部设备连接，而重连握手也要查 trade
     * ⇒ 「依赖故障 → 连接风暴 → 依赖更慢」的正反馈，trade 恢复前不收敛。
     */
    @Test
    void dependencyUnavailable_whenConnectionFails() {
        assertTrue(DeviceWebSocketHandler.isDependencyUnavailable(
                new org.springframework.web.client.ResourceAccessException("connect timed out")));
    }

    /** trade 5xx = 对方挂了 ⇒ 依赖不可用（不是「你被拒绝」）。 */
    @Test
    void dependencyUnavailable_whenTradeReturns5xx() {
        assertTrue(DeviceWebSocketHandler.isDependencyUnavailable(
                org.springframework.web.client.HttpServerErrorException.create(
                        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                        "unavailable", null, null, null)));
    }

    /** 401/403 才是真拒绝：key 错、越权调用 —— 这类必须断连并告警。 */
    @Test
    void notDependencyUnavailable_whenTradeRejects4xx() {
        assertFalse(DeviceWebSocketHandler.isDependencyUnavailable(
                org.springframework.web.client.HttpClientErrorException.create(
                        org.springframework.http.HttpStatus.UNAUTHORIZED, "denied", null, null, null)));
    }

    /** 业务拒绝（设备不存在 / 未绑定 / 版本落后）沿用原语义抛 IllegalStateException ⇒ 断连。 */
    @Test
    void notDependencyUnavailable_forBusinessRejections() {
        assertFalse(DeviceWebSocketHandler.isDependencyUnavailable(
                new IllegalStateException("device not bound")));
    }

    @Test
    void sendOpenStockDoor_offlineReturnsFalse() {
        assertFalse(handler.sendOpenStockDoor(IDENTIFIER, "STK-1"));
    }

    /** 补货开门契约（V16 §4.3.2.4，收尾E）：msgType=sendOpenStockDoor，msgContent=补货单号。 */
    @Test
    void sendOpenStockDoor_payloadMatchesV16Contract() throws Exception {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        assertTrue(handler.sendOpenStockDoor(IDENTIFIER, "STK-123"));

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, timeout(1000)).sendMessage(captor.capture());
        JsonNode payload = new ObjectMapper().readTree(captor.getValue().getPayload());
        assertEquals("sendOpenStockDoor", payload.path("msgType").asText());
        assertEquals("STK-123", payload.path("msgContent").asText());
    }

    @Test
    void sendModelUpdate_offlineReturnsFalse() {
        assertFalse(handler.sendModelUpdate(IDENTIFIER, "m1", "http://m", "http://t", 2));
    }

    @Test
    void sendModelUpdate_payloadMatchesV16Contract() throws Exception {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        assertTrue(handler.sendModelUpdate(IDENTIFIER, "JY-DOOR-01-model",
                "http://oss/model.rknn", "http://oss/classes.txt", 2));

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, timeout(1000)).sendMessage(captor.capture());
        JsonNode payload = new ObjectMapper().readTree(captor.getValue().getPayload());
        assertEquals("updateModel", payload.path("msgType").asText());
        assertEquals(2, payload.path("msgContent").path("quantity").asInt());
        assertEquals("http://oss/model.rknn", payload.path("msgContent").path("modelUrl").asText());
        assertEquals("http://oss/classes.txt", payload.path("msgContent").path("textUrl").asText());
        assertEquals("JY-DOOR-01-model", payload.path("msgContent").path("modelName").asText());
    }

    @Test
    void downloadModelNotify_objectMsgContentReportsModelConfirmed() {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"downloadModelNotify\",\"msgContent\":{\"modelName\":\"JY-DOOR-01-model\"}}"));

        verify(tradeInternalClient, timeout(1000)).modelConfirmed(DEVICE_ID, "JY-DOOR-01-model");
    }

    @Test
    void downloadModelNotify_textualMsgContentTolerated() {
        // 真实 msgContent 形态待真机实锤（CB-023 台账局限 2）——字符串形态也接受
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"downloadModelNotify\",\"msgContent\":\"JY-DOOR-01-model\"}"));

        verify(tradeInternalClient, timeout(1000)).modelConfirmed(DEVICE_ID, "JY-DOOR-01-model");
    }

    @Test
    void downloadModelNotify_missingModelNameIsDropped() {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"downloadModelNotify\",\"msgContent\":{\"foo\":1}}"));

        verify(tradeInternalClient, never()).modelConfirmed(any(), any());
    }

    @Test
    void heartBeatRepliesWithPongEnvelope() throws Exception {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"heartBeat\",\"msgContent\":\"PONG\"}"));

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, timeout(1000).atLeastOnce()).sendMessage(captor.capture());
        JsonNode payload = new ObjectMapper().readTree(
                captor.getAllValues().get(captor.getAllValues().size() - 1).getPayload());
        assertEquals(200, payload.path("status").asInt());
        assertEquals("heartBeat", payload.path("msgType").asText());
        assertEquals("PONG", payload.path("msgContent").asText());
    }

    @Test
    void heartBeatDevicePingAlwaysAnsweredPong_notEcho() throws Exception {
        // 2026-10-19 log3 实证：真机发 msgContent=PING，真云固定回 PONG（不回显）——
        // 旧实现原样 echo 会把 PING 弹回设备
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, timeout(1000).atLeastOnce()).sendMessage(captor.capture());
        JsonNode payload = new ObjectMapper().readTree(
                captor.getAllValues().get(captor.getAllValues().size() - 1).getPayload());
        assertEquals("PONG", payload.path("msgContent").asText());
    }

    @Test
    void doorAckCompletesOpenTracking() {
        // 真机回执（log3 实证）：{"msgType":"sendOpenStockDoorSure","msgContent":"<单号>"}
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"sendOpenStockDoorSure\",\"msgContent\":\"B260928565580001\"}"));

        verify(commandTracker, timeout(1000))
                .complete(com.aicabinet.jiangyi.tracker.CommandTracker.Kind.OPEN, "B260928565580001", DEVICE_ID);
    }

    @Test
    void stockDoorAckForwardsRestockDoorOpenedToTrade() {
        // 2026-10-27 EG943322621391 实锤：补货回执是补货链路唯一开门信号，须转发 trade
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        org.mockito.Mockito.when(commandTracker.complete(
                com.aicabinet.jiangyi.tracker.CommandTracker.Kind.OPEN, "1793087802986299249096", DEVICE_ID))
                .thenReturn(true);
        org.mockito.Mockito.when(tradeInternalClient.restockDoorOpened(
                DEVICE_ID, "1793087802986299249096")).thenReturn(true);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"sendOpenStockDoorSure\",\"msgContent\":\"1793087802986299249096\"}"));

        verify(tradeInternalClient, timeout(1000)).restockDoorOpened(DEVICE_ID, "1793087802986299249096");
    }

    @Test
    void consumerDoorAckAlsoForwarded_sessionKindDecidedByTrade() {
        // 2026-10-30：网关不再凭 tracker 的 stock 标记判补货——watchdog 15s open-failed
        // 会先清登记，回执稍慢即丢。一律按 sessionId 转发，trade 侧非补货会话回 false 即忽略。
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        org.mockito.Mockito.when(commandTracker.complete(
                com.aicabinet.jiangyi.tracker.CommandTracker.Kind.OPEN, "S-1", DEVICE_ID))
                .thenReturn(true);
        org.mockito.Mockito.when(tradeInternalClient.restockDoorOpened(DEVICE_ID, "S-1")).thenReturn(false);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"openDoorSure\",\"msgContent\":\"S-1\"}"));

        verify(tradeInternalClient, timeout(1000)).restockDoorOpened(DEVICE_ID, "S-1");
    }

    @Test
    void doorAckForwardFailureIsSwallowed() {
        // 锁：trade 不可达不炸 WS 通道（90s 超时兜底仍在）
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        org.mockito.Mockito.when(commandTracker.complete(
                com.aicabinet.jiangyi.tracker.CommandTracker.Kind.OPEN, "S-2", DEVICE_ID))
                .thenReturn(true);
        org.mockito.Mockito.when(tradeInternalClient.restockDoorOpened(DEVICE_ID, "S-2"))
                .thenThrow(new IllegalStateException("trade down"));

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"sendOpenStockDoorSure\",\"msgContent\":\"S-2\"}"));

        // 不抛即通过（handleTextMessage 同步执行，异常会直接冒泡）
    }

    @Test
    void modelAckCompletesModelTrackingByDevice() {
        // 真机回执（log3 实证）：{"msgType":"updateModelSure","msgContent":""}——空串无法对位 key
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"updateModelSure\",\"msgContent\":\"\"}"));

        verify(commandTracker, timeout(1000))
                .completeByDevice(com.aicabinet.jiangyi.tracker.CommandTracker.Kind.MODEL, DEVICE_ID);
    }

    @Test
    void downstreamFramesCarryStatus200() throws Exception {
        // 真云所有下发帧带 status:200（log3 实证）——旧实现只有 msgType/msgContent
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-1"));

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, timeout(1000)).sendMessage(captor.capture());
        JsonNode payload = new ObjectMapper().readTree(captor.getValue().getPayload());
        assertEquals(200, payload.path("status").asInt());
        assertEquals("openDoor", payload.path("msgType").asText());
        assertEquals("SESS-1", payload.path("msgContent").asText());
    }

    @Test
    void unknownUpstreamIsIgnoredWithoutBusinessCalls() {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"someFutureMessage\",\"msgContent\":\"x\"}"));
        handler.handleTextMessage(session, new TextMessage("not-json-at-all"));

        verify(tradeInternalClient, never()).modelConfirmed(any(), any());
    }

    /**
     * 2026-10-21：未处理上行从 debug 升为 WARN 台账（与 HTTP 面 JIANGYI_PATH_UNIMPLEMENTED 对称）。
     * msgType 取真机实测未处理帧（log2/log3/log4 tally：uploadLogSure 2-4 次、
     * sendDeviceUsedStatusSure 3 次），生产 INFO 阈值下 debug 等于静默丢帧。
     */
    @Test
    void unknownUpstreamIsLedgeredAtWarn() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            WebSocketSession session = onlineSession();
            connectAndDrainDoorQuery(handler, session);

            handler.handleTextMessage(session, new TextMessage(
                    "{\"msgType\":\"uploadLogSure\",\"msgContent\":\"x\"}"));
            handler.handleTextMessage(session, new TextMessage(
                    "{\"msgType\":\"sendDeviceUsedStatusSure\",\"msgContent\":\"\"}"));

            long ledgered = appender.list.stream()
                    .filter(e -> e.getLevel() == Level.WARN)
                    .filter(e -> e.getFormattedMessage().startsWith("JIANGYI_WS_MSG_UNHANDLED"))
                    .count();
            assertEquals(2, ledgered);
            assertTrue(appender.list.stream().anyMatch(e ->
                    e.getFormattedMessage().contains("msgType=uploadLogSure")));
        } finally {
            detachAppender(appender);
        }
    }

    /**
     * 音量执行回执（2026-11-10 真机实证，V16 未定义）：*Sure 显式 INFO 留痕，
     * 不再落 WARN 未处理台账——「下发了没生效」靠 dispatched 与 sound ack 对照判读。
     */
    @Test
    void soundAckIsLoggedAtInfoNotLedgered() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            WebSocketSession session = onlineSession();
            connectAndDrainDoorQuery(handler, session);

            handler.handleTextMessage(session, new TextMessage(
                    "{\"msgType\":\"sendDeviceSoundSwitchSure\",\"msgContent\":\"0\"}"));
            handler.handleTextMessage(session, new TextMessage(
                    "{\"msgType\":\"sendDeviceSoundVolumeSure\",\"msgContent\":\"2\"}"));

            long acks = appender.list.stream()
                    .filter(e -> e.getLevel() == Level.INFO)
                    .filter(e -> e.getFormattedMessage().startsWith("jiangyi ws sound ack"))
                    .count();
            assertEquals(2, acks);
            assertTrue(appender.list.stream().noneMatch(e ->
                    e.getFormattedMessage().startsWith("JIANGYI_WS_MSG_UNHANDLED")));
        } finally {
            detachAppender(appender);
        }
    }

    /** 心跳是最高频上行（log2/3/4 各 1119 次）——绝不能进 WARN 台账，否则台账被淹没。 */
    @Test
    void heartBeatIsNotLedgered() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            WebSocketSession session = onlineSession();
            connectAndDrainDoorQuery(handler, session);

            handler.handleTextMessage(session, new TextMessage(
                    "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));

            assertTrue(appender.list.stream().noneMatch(e -> e.getLevel() == Level.WARN),
                    "心跳不得产生 WARN：" + appender.list);
        } finally {
            detachAppender(appender);
        }
    }

    private ListAppender<ILoggingEvent> attachAppender() {
        Logger wsLog = (Logger) LoggerFactory.getLogger(DeviceWebSocketHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        wsLog.addAppender(appender);
        return appender;
    }

    private void detachAppender(ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(DeviceWebSocketHandler.class)).detachAppender(appender);
    }

    @Test
    void videoReportUpstream_consumedWithoutAutoResend() throws Exception {
        // 设备→云同字帧（上传失败求重发 / 本地无文件，两种成因不可区分）：只留痕不自动回拉，
        // 否则无文件单会帧对帧成环。重拉由 admin 手动触发（pull-video 端点）。
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"sendUploadErrorOrderVideos\",\"msgContent\":\"1791884161406172652398\"}"));

        verify(session, never()).sendMessage(any());
        verify(tradeInternalClient, never()).modelConfirmed(any(), any());
    }

    @Test
    void disconnectReportsOffline() {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        handler.afterConnectionClosed(session, org.springframework.web.socket.CloseStatus.NORMAL);
        verify(tradeInternalClient, timeout(1000)).wsOffline(DEVICE_ID);
    }

    @Test
    void wa004_expiredTokenOnHeartbeatClosesAndReportsOfflineWithoutPong() throws Exception {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        String expired = new DeviceTokenService(SECRET_32, -1).issue(device(0L));
        session.getAttributes().put(DeviceHandshakeInterceptor.ATTR_TOKEN, expired);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));

        verify(session).close(org.springframework.web.socket.CloseStatus.POLICY_VIOLATION);
        // 第16轮 presence 异步串行上报：等待其落地再断言次数
        verify(tradeInternalClient, timeout(1000)).wsOffline(DEVICE_ID);
        verify(tradeInternalClient, org.mockito.Mockito.times(1)).wsOnline(DEVICE_ID);
        verify(session, never()).sendMessage(any());
        assertFalse(handler.isOnline(IDENTIFIER));
    }

    @Test
    void wa004_revokedTokenCannotSendOpenDoor() throws Exception {
        // P2：缓存禁用（等价 TTL 已过期）时吊销立即生效；TTL 内放行语义见 WsCacheQueueTest。
        DeviceWebSocketHandler handler = handlerWithoutAuthCache();
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        when(tradeInternalClient.device(DEVICE_ID)).thenReturn(Optional.of(device(1L)));

        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-REVOKED"));

        verify(session).close(org.springframework.web.socket.CloseStatus.POLICY_VIOLATION);
        verify(tradeInternalClient, timeout(1000)).wsOffline(DEVICE_ID);
        verify(session, never()).sendMessage(any());
        assertFalse(handler.isOnline(IDENTIFIER));
    }

    @Test
    void wa004_unboundDeviceCannotSendOpenDoor() throws Exception {
        DeviceWebSocketHandler handler = handlerWithoutAuthCache();
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        JiangyiDeviceView unbound = new JiangyiDeviceView(DEVICE_ID, "SN-1", IDENTIFIER,
                "model76", null, "UNBOUND", 0L, Instant.now(), null, true);
        when(tradeInternalClient.device(DEVICE_ID)).thenReturn(Optional.of(unbound));

        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-UNBOUND"));

        verify(session).close(org.springframework.web.socket.CloseStatus.POLICY_VIOLATION);
        verify(tradeInternalClient, timeout(1000)).wsOffline(DEVICE_ID);
        verify(session, never()).sendMessage(any());
    }

    @Test
    void wa004_tradeDependencyFailureClosesBeforeDownstream() throws Exception {
        // IllegalStateException 非依赖不可用类型（见 P1-13 分型）⇒ 拒绝并断连；
        // 缓存禁用时下行复核必打 trade，故仍在发送前收口。
        DeviceWebSocketHandler handler = handlerWithoutAuthCache();
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        when(tradeInternalClient.device(DEVICE_ID)).thenThrow(new IllegalStateException("trade down"));

        assertFalse(handler.sendOpenDoor(IDENTIFIER, "SESS-DOWN"));

        verify(session).close(org.springframework.web.socket.CloseStatus.POLICY_VIOLATION);
        verify(tradeInternalClient, timeout(1000)).wsOffline(DEVICE_ID);
        verify(session, never()).sendMessage(any());
        assertFalse(handler.isOnline(IDENTIFIER));
    }

    @Test
    void p2_tradeUnavailableWithinCacheHeartbeatStillPongsAndKeepsConnection() throws Exception {
        // P2 心跳快速路径：缓存有效期内心跳不查 trade，trade 故障不影响 PONG 与连接；
        // 缓存过期后异步复核的依赖不可用语义（不断连）见 WsCacheQueueTest。
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);
        // 缓存命中路径本就不查 trade（桩不会触发，故 lenient 防 Mockito 严格模式误报）
        org.mockito.Mockito.lenient().when(tradeInternalClient.device(DEVICE_ID)).thenThrow(
                new org.springframework.web.client.ResourceAccessException("trade down"));

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));

        verify(session, timeout(1000)).sendMessage(any());
        verify(session, never()).close(any());
        verify(tradeInternalClient, never()).wsOffline(DEVICE_ID);
        assertTrue(handler.isOnline(IDENTIFIER));
    }

    @Test
    void wa004_validTokenAllowsHeartbeatAndOpenDoor() throws Exception {
        WebSocketSession session = onlineSession();
        connectAndDrainDoorQuery(handler, session);

        handler.handleTextMessage(session, new TextMessage(
                "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));
        assertTrue(handler.sendOpenDoor(IDENTIFIER, "SESS-VALID"));

        verify(session, org.mockito.Mockito.times(2)).sendMessage(any());
        verify(session, never()).close(any());
        verify(tradeInternalClient, never()).wsOffline(DEVICE_ID);
    }

    @Test
    void wa004_handshakeToConnectExpiryDoesNotReplaceExistingSession() throws Exception {
        WebSocketSession current = onlineSession(validToken, "current");
        connectAndDrainDoorQuery(handler, current);
        String expired = new DeviceTokenService(SECRET_32, -1).issue(device(0L));
        WebSocketSession stale = onlineSession(expired, "stale");

        // 过期 token 建连鉴权失败不发门磁帧（直接建连，不等 drain）
        handler.afterConnectionEstablished(stale);

        verify(stale).close(org.springframework.web.socket.CloseStatus.POLICY_VIOLATION);
        verify(current, never()).close(any());
        verify(tradeInternalClient, never()).wsOffline(DEVICE_ID);
        assertTrue(handler.isOnline(IDENTIFIER));
    }

    @Test
    void wa004_replacedSessionFailureCannotOfflineOrRemoveNewSession() throws Exception {
        WebSocketSession oldSession = onlineSession(validToken, "old");
        WebSocketSession newSession = onlineSession(validToken, "new");
        connectAndDrainDoorQuery(handler, oldSession);
        // 同 identifier 3s 内第二次建连被门磁查询节流抑制（不发帧），直接建连不等 drain
        handler.afterConnectionEstablished(newSession);

        handler.handleTextMessage(oldSession, new TextMessage(
                "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));
        handler.afterConnectionClosed(oldSession, org.springframework.web.socket.CloseStatus.NORMAL);

        assertTrue(handler.isOnline(IDENTIFIER));
        verify(tradeInternalClient, never()).wsOffline(DEVICE_ID);
        verify(newSession, never()).close(any());
    }

    @Test
    void wa004_tokenIsNeverWrittenToOfflineReportOrLogs() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            WebSocketSession session = onlineSession();
            connectAndDrainDoorQuery(handler, session);
            handler.handleTextMessage(session, new TextMessage(
                    "{\"msgType\":\"heartBeat\",\"msgContent\":\"PING\"}"));
            handler.afterConnectionClosed(session, org.springframework.web.socket.CloseStatus.NORMAL);

            verify(tradeInternalClient, timeout(1000)).wsOffline(DEVICE_ID);
            verify(tradeInternalClient, never()).wsOffline(validToken);
            assertTrue(appender.list.stream().noneMatch(e -> e.getFormattedMessage().contains(validToken)));
        } finally {
            detachAppender(appender);
        }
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

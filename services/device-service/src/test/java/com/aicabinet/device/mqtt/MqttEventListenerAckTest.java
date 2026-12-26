package com.aicabinet.device.mqtt;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.device.client.TradeServiceClient;
import com.aicabinet.device.config.MqttProperties;
import com.aicabinet.device.metrics.DeviceMqttMetrics;
import com.aicabinet.device.service.DeviceCommandTracker;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** U-D3/U-D10：ACK success 畸形不判失败；deliveryFailures 不串账。 */
@ExtendWith(MockitoExtension.class)
class MqttEventListenerAckTest {

    private static final String TOPIC = "cabinet/CAB-001/evt";

    @Mock TradeServiceClient tradeServiceClient;
    @Mock MqttConnectOptionsFactory connectOptionsFactory;
    @Mock MqttConnectionRegistry connectionRegistry;
    @Mock DeviceCommandTracker commandTracker;

    private MqttEventListener listener;

    @BeforeEach
    void setUp() {
        listener = new MqttEventListener(
                new ObjectMapper(), tradeServiceClient,
                new MqttProperties("tcp://localhost:1883", "test", null, null, null, null,
                        "target/mqtt-test"),
                connectOptionsFactory, connectionRegistry,
                new DeviceMqttMetrics(new SimpleMeterRegistry()),
                new DoorEventDeduplicator(), commandTracker, Runnable::run);
    }

    private static MqttMessage mqtt(String json) {
        return new MqttMessage(json.getBytes(StandardCharsets.UTF_8));
    }

    private String ackPayload(String successFragment) {
        return "{\"type\":\"" + CabinetConstants.MQTT_EVENT_TYPE_ACK
                + "\",\"commandId\":\"cmd-1\"" + successFragment + "}";
    }

    /** U-D3：success 缺失视为未知，不得当设备拒绝置 FAILED。 */
    @Test
    void ackWithoutSuccess_notRecordedAsFailure() {
        listener.messageArrived(TOPIC, mqtt(ackPayload("")));
        verify(commandTracker, never()).recordAck(anyString(), anyBoolean(), any(), any());
    }

    /** U-D3：success 非布尔（字符串/数字）同样未知丢弃。 */
    @Test
    void ackWithNonBooleanSuccess_notRecorded() {
        listener.messageArrived(TOPIC, mqtt(ackPayload(",\"success\":\"false\"")));
        listener.messageArrived(TOPIC, mqtt(ackPayload(",\"success\":0")));
        verify(commandTracker, never()).recordAck(anyString(), anyBoolean(), any(), any());
    }

    @Test
    void ackWithBooleanSuccess_recordedWithSession() {
        listener.messageArrived(TOPIC, mqtt(
                ackPayload(",\"success\":false,\"sessionId\":\"sess-1\"")));
        verify(commandTracker).recordAck("cmd-1", false, "CAB-001", "sess-1");
    }

    /**
     * U-D10：同 topic#messageId（默认 id=0）先失败 2 次的报文 A，换成不同报文 B
     * 再失败时计数须从 1 起，不得继承 A 的残留计数提前 ACK 丢弃。
     */
    @Test
    @SuppressWarnings("unchecked")
    void deliveryFailures_differentBodySameMessageId_resetsCount() throws Exception {
        doThrow(new IllegalStateException("trade down"))
                .when(tradeServiceClient).notifyDoorEvent(any());
        String bodyA = doorPayload("S-A");
        listener.messageArrived(TOPIC, mqtt(bodyA));
        listener.messageArrived(TOPIC, mqtt(bodyA));
        listener.messageArrived(TOPIC, mqtt(doorPayload("S-B")));

        var field = MqttEventListener.class.getDeclaredField("deliveryFailures");
        field.setAccessible(true);
        Map<String, Object> failures = (Map<String, Object>) field.get(listener);
        assertTrue(failures.values().stream()
                        .anyMatch(v -> v.toString().contains("count=1")),
                "不同报文不得继承残留失败计数: " + failures);
    }

    private static String doorPayload(String sessionId) {
        return "{\"type\":\"" + CabinetConstants.MQTT_EVENT_TYPE_DOOR
                + "\",\"sessionId\":\"" + sessionId
                + "\",\"deviceId\":\"CAB-001\",\"doorState\":\"CLOSED\""
                + ",\"eventSeq\":\"" + sessionId + "\"}";
    }
}

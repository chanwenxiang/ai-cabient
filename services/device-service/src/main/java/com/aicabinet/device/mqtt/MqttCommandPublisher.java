package com.aicabinet.device.mqtt;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.mqtt.MqttTopics;
import com.aicabinet.device.config.MqttProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MqttDefaultFilePersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

@Component
public class MqttCommandPublisher {
    private static final String COMMANDID = "commandId";
    private static final String EXPIREAT = "expireAt";


    private static final Logger log = LoggerFactory.getLogger(MqttCommandPublisher.class);

    /**
     * 同步发布等待上限（批次A）：Paho {@code MqttClient.publish} 默认 timeToWait=-1 无限等待，
     * broker 卡住会占死调用线程（开门链路）。5s 足够 QoS1 PUBACK 往返，超时抛 MqttException
     * 由调用方按发布失败处理（命令已先落账，ACK 阈值兜底不变）。
     */
    static final long PUBLISH_WAIT_MS = 5_000;

    private final ObjectMapper objectMapper;
    private final MqttProperties mqttProperties;
    private final MqttConnectOptionsFactory connectOptionsFactory;
    private final MqttConnectionRegistry connectionRegistry;
    private final String clientId;

    private MqttClient client;

    /** 上次重连失败时刻（第16轮节流）：broker 故障时每条命令都同步 connect
     * （5s 等待）且 ensureConnected 串行化 ⇒ 命令线程在 monitor 上排队堆积、
     * broker 被重连风暴打。失败后 5s 内快速失败，命令已先落账、ACK 兜底不变。 */
    private volatile long lastReconnectFailedAtMs;
    static final long RECONNECT_THROTTLE_MS = 5_000L;

    public MqttCommandPublisher(
            ObjectMapper objectMapper,
            MqttProperties mqttProperties,
            MqttConnectOptionsFactory connectOptionsFactory,
            MqttConnectionRegistry connectionRegistry) {
        this.objectMapper = objectMapper;
        this.mqttProperties = mqttProperties;
        this.connectOptionsFactory = connectOptionsFactory;
        this.connectionRegistry = connectionRegistry;
        this.clientId = mqttProperties.clientId() + "-pub-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @PostConstruct
    public void connect() throws MqttException {
        client = new MqttClient(mqttProperties.broker(), clientId, filePersistence("publisher"));
        client.setTimeToWait(PUBLISH_WAIT_MS); // 批次A：同步 publish/connect/disconnect 等待上限，防 broker 卡死占线程
        // 报告 §04#19：发布端走 cleanSession=true 的专用 options——clientId 带随机后缀，
        // 用订阅端的持久会话语义会让 broker 每重启一次就留下一个孤儿会话。
        client.connect(connectOptionsFactory.createPublisher());
        connectionRegistry.setPublisherConnected(true);
        log.info("MQTT command publisher connected to {}", mqttProperties.broker());
    }

    @PreDestroy
    public void disconnect() throws MqttException {
        connectionRegistry.setPublisherConnected(false);
        if (client != null && client.isConnected()) {
            client.disconnect();
        }
    }

    /** 指令号生成与发布拆开：调用方要先登记命令状态（Redis）再发布，避免「门已开、命令不可追踪」。 */
    public static String newCommandId() {
        return UUID.randomUUID().toString();
    }

    public String publishOpenDoor(String deviceId, String sessionId, Long userId, boolean operatorMode) {
        return publishOpenDoor(newCommandId(), deviceId, sessionId, userId, operatorMode);
    }

    /** 用调用方给定的 commandId 发布（先登记后发布的场景；见 DeviceCommandService.openDoor）。 */
    public String publishOpenDoor(String commandId, String deviceId, String sessionId, Long userId,
                                  boolean operatorMode) {
        try {
            ensureConnected();
            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put(COMMANDID, commandId);
            payload.put("type", CabinetConstants.MQTT_CMD_OPEN_DOOR);
            payload.put("sessionId", sessionId != null ? sessionId : "");
            payload.put("userId", userId != null ? userId : 0L);
            payload.put("operatorMode", operatorMode);
            payload.put(EXPIREAT, System.currentTimeMillis() + 60_000);
            publish(deviceId, payload);
            log.info("published OPEN_DOOR to {} commandId={}", deviceId, commandId);
            return commandId;
        } catch (MqttException | JsonProcessingException e) {
            throw new IllegalStateException("failed to publish open door command", e);
        }
    }

    public String publishSetTargetTemp(String deviceId, int targetTempC) {
        return publishSetTargetTemp(newCommandId(), deviceId, targetTempC);
    }

    /** 用调用方给定的 commandId 发布（先登记后发布，与开门同序；见 DeviceCommandService）。 */
    public String publishSetTargetTemp(String commandId, String deviceId, int targetTempC) {
        try {
            ensureConnected();
            Map<String, Object> payload = Map.of(
                    COMMANDID, commandId,
                    "type", CabinetConstants.MQTT_CMD_SET_TARGET_TEMP,
                    "targetTempC", targetTempC,
                    EXPIREAT, System.currentTimeMillis() + 60_000
            );
            publish(deviceId, payload);
            log.info("published SET_TARGET_TEMP to {} commandId={} target={}", deviceId, commandId, targetTempC);
            return commandId;
        } catch (MqttException | JsonProcessingException e) {
            throw new IllegalStateException("failed to publish set target temp command", e);
        }
    }

    /** 运维指令：LOCK / UNLOCK / REBOOT（与真设备同一 MQTT 通道，模拟器可 ACK） */
    public String publishOpsCommand(String deviceId, String commandType) {
        return publishOpsCommand(newCommandId(), deviceId, commandType);
    }

    /** 用调用方给定的 commandId 发布（先登记后发布，与开门同序；见 DeviceCommandService）。 */
    public String publishOpsCommand(String commandId, String deviceId, String commandType) {
        try {
            ensureConnected();
            Map<String, Object> payload = Map.of(
                    COMMANDID, commandId,
                    "type", commandType,
                    EXPIREAT, System.currentTimeMillis() + 60_000
            );
            publish(deviceId, payload);
            log.info("published {} to {} commandId={}", commandType, deviceId, commandId);
            return commandId;
        } catch (MqttException | JsonProcessingException e) {
            throw new IllegalStateException("failed to publish ops command " + commandType, e);
        }
    }

    private void publish(String deviceId, Map<String, Object> payload) throws MqttException, JsonProcessingException {
        ensureConnected();
        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        MqttMessage message = new MqttMessage(bytes);
        message.setQos(1);
        client.publish(MqttTopics.command(deviceId), message);
    }

    private synchronized void ensureConnected() throws MqttException {
        if (client == null) {
            throw new MqttException(MqttException.REASON_CODE_CLIENT_EXCEPTION);
        }
        if (!client.isConnected()) {
            connectionRegistry.setPublisherConnected(false);
            long now = System.currentTimeMillis();
            if (now - lastReconnectFailedAtMs < RECONNECT_THROTTLE_MS) {
                throw new MqttException(MqttException.REASON_CODE_CLIENT_NOT_CONNECTED);
            }
            try {
                // §04#19：重连同样走发布端 options（cleanSession=true），否则重连后又变回持久会话
                client.connect(connectOptionsFactory.createPublisher());
            } catch (MqttException e) {
                lastReconnectFailedAtMs = System.currentTimeMillis();
                throw e;
            }
            lastReconnectFailedAtMs = 0L;
            connectionRegistry.setPublisherConnected(true);
        }
    }

    private MqttDefaultFilePersistence filePersistence(String name) {
        String root = mqttProperties.persistenceDir();
        if (root == null || root.isBlank()) {
            root = "data/mqtt-paho";
        }
        Path dir = Path.of(root, name);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IllegalStateException("failed to create MQTT persistence dir " + dir, e);
        }
        return new MqttDefaultFilePersistence(dir.toString());
    }
}

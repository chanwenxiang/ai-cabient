package com.aicabinet.device.mqtt;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.DoorEventRequest;
import com.aicabinet.common.enums.DoorState;
import com.aicabinet.common.mqtt.MqttTopics;
import com.aicabinet.device.util.LogBodySummary;
import com.aicabinet.device.util.SafeKeyParts;
import com.aicabinet.device.client.TradeServiceClient;
import com.aicabinet.device.config.MqttProperties;
import com.aicabinet.device.metrics.DeviceMqttMetrics;
import com.aicabinet.device.service.DeviceCommandTracker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MqttDefaultFilePersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
public class MqttEventListener implements MqttCallbackExtended {
    private static final String CURRENT_TEMP_C = "current_temp_c";
    private static final String CURRENTTEMPC = "currentTempC";
    // O4（2026-09-19）：原先这里各有一份 `EVENT_TYPE_ACK = "ACK"` / `EVENT_TYPE_ALERT = "ALERT"`
    // 局部副本，与 CabinetConstants.MQTT_EVENT_TYPE_* 是**同一事实的两处定义** —— 改一处忘另一处
    // 就是静默漂移。统一收敛到 CabinetConstants（本类其余分支早已用它）。
    /** C11：同一消息连续处理失败达到该次数后 ACK 丢弃（防重投风暴）。 */
    private static final int MAX_DELIVERY_FAILURES = 3;

    /**
     * R20-10 后半（2026-11-12）：转发专用有界池。Paho QoS1 默认 {@code maxInflight=10}，
     * 未 ACK 的消息最多 10 条在途，并发度取 8 留 2 个余量——再大也不会让 broker 多投。
     * 队列 256 是**兜底上限**（正常在途 ≤10 根本用不到），防止异常路径无界堆积。
     */
    private static final int FORWARD_POOL_SIZE = 8;
    private static final int FORWARD_QUEUE_CAPACITY = 256;

    /**
     * 报告 §04#20（P2）：单条 MQTT 事件报文体上限 64 KiB。
     *
     * <p>此前 MQTT 与 WS 都没设上限（WS 只有 idle timeout）。设备凭据一旦被滥用，单条几 MB 的
     * JSON 会在 {@code objectMapper.readTree} 处先放大成数倍临时对象，既拖慢 Paho 回调线程
     * （会导致后续 ACK 排队），也可被当作低成本内存放大手段。正常门磁/心跳/告警报文都在 1 KiB
     * 量级，64 KiB 留足余量。超限的报文重投也只会再次超限 ⇒ 立刻 ACK 丢弃并记指标，
     * 不对它做任何解析（也不进 deliveryFailures，避免把攻击流量记成「业务处理失败」）。</p>
     */
    private static final int MAX_PAYLOAD_BYTES = 64 * 1024;


    private static final Logger log = LoggerFactory.getLogger(MqttEventListener.class);

    private final ObjectMapper objectMapper;
    private final TradeServiceClient tradeServiceClient;
    private final MqttProperties mqttProperties;
    private final MqttConnectOptionsFactory connectOptionsFactory;
    private final MqttConnectionRegistry connectionRegistry;
    private final DeviceMqttMetrics metrics;
    private final DoorEventDeduplicator deduplicator;
    private final DeviceCommandTracker commandTracker;
    private final String clientId;
    /** R20-10：所有出站 trade HTTP 只能在这条 executor 上跑，Paho 回调线程一律不碰网络。 */
    private final Executor forwardExecutor;

    /**
     * C11：手动 ACK 模式下记录各消息连续处理失败次数（key = topic#messageId，重投之间保留）。
     * U-D10：messageId 仅 16 位会回绕，且未重投消息的条目此前永不清理——残留计数会串到
     * 后来同 id 的不同消息上提前触发 ACK 丢弃。条目带报文指纹+时刻：指纹不同或超 TTL
     * 即重置计数，表超阈值机会式清过期条目。
     */
    private record DeliveryFailure(int count, long lastFailureAtMs, int bodyHash) {}

    private static final long DELIVERY_FAILURE_TTL_MS = 10 * 60_000L;
    private final ConcurrentHashMap<String, DeliveryFailure> deliveryFailures = new ConcurrentHashMap<>(); 

    private MqttClient client;

    /** 生产构造器。铁律 71：双构造器类必须显式 @Autowired，别让 Spring 猜。 */
    @Autowired
    public MqttEventListener(
            ObjectMapper objectMapper,
            TradeServiceClient tradeServiceClient,
            MqttProperties mqttProperties,
            MqttConnectOptionsFactory connectOptionsFactory,
            MqttConnectionRegistry connectionRegistry,
            DeviceMqttMetrics metrics,
            DoorEventDeduplicator deduplicator,
            DeviceCommandTracker commandTracker) {
        this(objectMapper, tradeServiceClient, mqttProperties, connectOptionsFactory,
                connectionRegistry, metrics, deduplicator, commandTracker, defaultForwardExecutor());
    }

    /** 测试注入口：传 {@code Runnable::run} 保持同步确定性，或传自定义 Executor 模拟拒绝。 */
    MqttEventListener(
            ObjectMapper objectMapper,
            TradeServiceClient tradeServiceClient,
            MqttProperties mqttProperties,
            MqttConnectOptionsFactory connectOptionsFactory,
            MqttConnectionRegistry connectionRegistry,
            DeviceMqttMetrics metrics,
            DoorEventDeduplicator deduplicator,
            DeviceCommandTracker commandTracker,
            Executor forwardExecutor) {
        this.objectMapper = objectMapper;
        this.tradeServiceClient = tradeServiceClient;
        this.mqttProperties = mqttProperties;
        this.connectOptionsFactory = connectOptionsFactory;
        this.connectionRegistry = connectionRegistry;
        this.metrics = metrics;
        this.deduplicator = deduplicator;
        this.commandTracker = commandTracker;
        this.forwardExecutor = forwardExecutor;
        // A7/P3：原随机 8 位后缀 + cleanSession=false ⇒ broker 侧每次重启遗留一个死会话无限堆积。
        // 改稳定后缀（容器 HOSTNAME；非容器环境退回随机）：同容器重启复用会话不再堆积，
        // 多实例部署（共享订阅）各实例 hostname 不同亦不互踢。
        String host = System.getenv("HOSTNAME");
        String clientIdSuffix = (host != null && !host.isBlank())
                ? host
                : UUID.randomUUID().toString().substring(0, 8);
        this.clientId = mqttProperties.clientId() + "-evt-" + clientIdSuffix;
    }

    /**
     * R20-10：有界池 + AbortPolicy。MqttEventListener 原先把 notifyDoorEvent（3 次退避重试、
     * 每次 2s/5s 超时）连同 notifyOpsAlert/notifyHeartbeat 全放在 Paho 回调线程里同步跑，
     * trade 抖动时单条最坏占住回调线程 ~21s，期间全设备门磁/心跳/ACK 全部排队且不 ACK。
     * 实证：Paho 1.2.5 的 CommsCallback.messageArrivedComplete(qos=1) 只做
     * clientComms.internalSend(new MqttPubAck(messageId), token)，不依赖回调线程，
     * 因此「转发成功后由工作线程发 ACK」是安全的，C11 的不丢消息语义得以保留。
     */
    /** 包级可见：供同包测试直接断言生产池的「有界 + Abort」两条硬约束。 */
    static ExecutorService defaultForwardExecutor() {
        return new ThreadPoolExecutor(
                FORWARD_POOL_SIZE, FORWARD_POOL_SIZE, 60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(FORWARD_QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, "mqtt-trade-forward");
                    t.setDaemon(true);
                    return t;
                },
                // CallerRunsPolicy 会把 HTTP 压回 Paho 回调线程——那就等于没修，必须 AbortPolicy。
                new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * 唯一的转发提交口。队列满＝背压，既不能丢消息也不该压回回调线程：
     * 直接留作未 ACK（broker 重连后重投），且**不计入 deliveryFailures**——
     * 背压不是「处理失败」，不该把消息推到「连续 3 次失败 ACK 丢弃」的阈值里。
     */
    private boolean submitForward(String topic, MqttMessage message, Runnable task) {
        try {
            forwardExecutor.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            metrics.recordForwardRejected();
            log.warn("mqtt forward queue full, left unacked for redelivery topic={} messageId={}",
                    topic, message.getId());
            return false;
        }
    }

    @PostConstruct
    public void connect() throws MqttException {
        client = new MqttClient(mqttProperties.broker(), clientId, filePersistence("listener"));
        // C11：手动 ACK——处理成功/忽略/去重命中后显式 messageArrivedComplete，
        // 处理失败不 ACK，broker 重连后重投，避免 QoS1 消息被自动 PUBACK 而永久丢失。
        client.setManualAcks(true);
        client.setCallback(this);
        client.connect(connectOptionsFactory.create());
        subscribeEvents();
        connectionRegistry.setListenerConnected(true);
        log.info("MQTT event listener connected, subscribed {}", MqttTopics.ALL_EVENTS_SHARED);
    }

    @PreDestroy
    public void disconnect() throws MqttException {
        connectionRegistry.setListenerConnected(false);
        if (client != null && client.isConnected()) {
            client.disconnect();
        }
        // R20-10：shutdown() 温和收尾，已在队列里的转发任务仍能跑完并 ACK；
        // 生产构造器建的池是 daemon 线程，JVM 退出不受阻，这里主要是归还资源。
        if (forwardExecutor instanceof ExecutorService es) {
            es.shutdown();
        }
    }

    @Override
    public void connectionLost(Throwable cause) {
        connectionRegistry.setListenerConnected(false);
        log.warn("MQTT event connection lost", cause);
    }

    @Override
    public void connectComplete(boolean reconnect, String serverURI) {
        connectionRegistry.setListenerConnected(true);
        try {
            subscribeEvents();
            log.info("MQTT event listener {}connected to {}, subscribed {}",
                    reconnect ? "re" : "", serverURI, MqttTopics.ALL_EVENTS_SHARED);
        } catch (MqttException e) {
            connectionRegistry.setListenerConnected(false);
            log.error("failed to resubscribe MQTT events after reconnect", e);
        }
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) {
        metrics.recordMessageIn();
        int payloadBytes = message.getPayload() == null ? 0 : message.getPayload().length;
        if (payloadBytes > MAX_PAYLOAD_BYTES) {
            metrics.recordMessageOversized();
            log.warn("oversized mqtt message dropped topic={} bytes={} limit={}",
                    topic, payloadBytes, MAX_PAYLOAD_BYTES);
            acknowledgeMessage(topic, message);
            return;
        }
        String body = new String(message.getPayload(), StandardCharsets.UTF_8);
        JsonNode node;
        try {
            node = objectMapper.readTree(body);
        } catch (Exception e) {
            // C11：报文不可解析，重投也无法恢复，ACK 丢弃
            log.warn("unparseable mqtt message topic={} dropped: {}", topic, e.toString());
            acknowledgeMessage(topic, message);
            return;
        }
        try {
            String type = node.path("type").asText("");
            if (CabinetConstants.MQTT_EVENT_TYPE_DOOR.equals(type)) {
                handleDoorEvent(topic, node, message, body);
            } else if (CabinetConstants.MQTT_EVENT_TYPE_HEARTBEAT.equals(type)) {
                // R20-10：心跳/告警同样是出站 HTTP，与门磁同族；ACK 随任务在工作线程里发。
                handleHeartbeat(topic, node, message);
            } else if (CabinetConstants.MQTT_EVENT_TYPE_ACK.equals(type)) {
                handleAck(topic, node);
                acknowledgeMessage(topic, message);
            } else if (CabinetConstants.MQTT_EVENT_TYPE_ALERT.equals(type)) {
                handleAlert(topic, node, message, body);
            } else {
                log.debug("ignored mqtt message topic={} type={}", topic, type);
                acknowledgeMessage(topic, message);
            }
        } catch (Exception e) {
            onProcessingFailure(topic, body, message, e);
        }
    }

    /**
     * C11：手动 ACK 成功出口。处理成功 / 忽略 / 去重命中后必须调用，
     * 否则 broker 会在重连后重投该消息。
     */
    void acknowledgeMessage(String topic, MqttMessage message) {
        deliveryFailures.remove(failureKey(topic, message));
        if (client == null) {
            return;
        }
        try {
            client.messageArrivedComplete(message.getId(), message.getQos());
        } catch (MqttException e) {
            log.warn("manual ack failed topic={} messageId={}: {}", topic, message.getId(), e.toString());
        }
    }

    /**
     * C11：处理失败不 ACK（broker 重连后重投）；同一消息连续失败达阈值则 ACK 丢弃并记 error。
     */
    private void onProcessingFailure(String topic, String body, MqttMessage message, Exception e) {
        String key = failureKey(topic, message);
        long now = System.currentTimeMillis();
        int bodyHash = body == null ? 0 : body.hashCode();
        if (deliveryFailures.size() > 1024) {
            deliveryFailures.entrySet().removeIf(
                    en -> now - en.getValue().lastFailureAtMs() > DELIVERY_FAILURE_TTL_MS);
        }
        // U-D10：同 key 但报文指纹不同（messageId 回绕串账）或条目已过期 → 计数从 1 起
        DeliveryFailure updated = deliveryFailures.compute(key, (k, prev) ->
                (prev == null || prev.bodyHash() != bodyHash
                        || now - prev.lastFailureAtMs() > DELIVERY_FAILURE_TTL_MS)
                        ? new DeliveryFailure(1, now, bodyHash)
                        : new DeliveryFailure(prev.count() + 1, now, bodyHash));
        int failures = updated.count(); 
        if (failures >= MAX_DELIVERY_FAILURES) {
            deliveryFailures.remove(key);
            log.error("mqtt message processing failed {} times, ack-drop topic={} messageId={} body={}",
                    failures, topic, message.getId(), LogBodySummary.summarize(body), e);
            acknowledgeMessage(topic, message);
            return;
        }
        log.error("failed to handle mqtt message topic={} messageId={} body={} failures={}/{} (left unacked for redelivery)",
                topic, message.getId(), LogBodySummary.summarize(body), failures, MAX_DELIVERY_FAILURES, e);
    }

    private static String failureKey(String topic, MqttMessage message) {
        return topic + "#" + message.getId();
    }

    /** H55：ACK 携带 topic，从 topic 解析 deviceId 与命令登记的 deviceId 比对，伪造来源被拒。 */
    private void handleAck(String topic, JsonNode node) {
        metrics.recordAck();
        String commandId = node.path("commandId").asText("");
        if (commandId.isBlank()) {
            return;
        }
        // commandId 会被 tracker 原样拼进 Redis key（命令 hash TTL 1h）：不合法即丢弃并计数，
        // 不抛异常（抛出会打断 Paho 订阅循环），消息仍由调用方 ACK。
        if (!SafeKeyParts.isSafe(commandId)) {
            metrics.recordMessageInvalidKey();
            log.warn("device ACK dropped: unsafe commandId len={} topic={}", commandId.length(), topic);
            return;
        }
        // U-D3：success 缺失/非布尔（字符串/数字/null）视为未知，不判失败——
        // 此前 asBoolean(false) 把畸形 ACK 当设备拒绝置 FAILED 并通知 trade 杀会话。
        // 未知 ACK 只告警丢弃，命令保持 PENDING 由 ACK 超时兜底裁定。
        JsonNode successNode = node.get("success");
        if (successNode == null || !successNode.isBoolean()) {
            log.warn("device ACK dropped: success missing/non-boolean commandId={} topic={}",
                    commandId, topic);
            return;
        }
        boolean success = successNode.asBoolean();
        String ackSessionId = textOrNull(node, "sessionId");
        commandTracker.recordAck(commandId, success, extractDeviceId(topic), ackSessionId);
        log.debug("device ACK commandId={} success={}", commandId, success);
    }

    /**
     * 审计 P2-12：body.deviceId 与 topic 来源不符时丢弃事件（对齐 {@link #handleDoorEvent} 的口径）。
     * topic 来源解析不出（"unknown"）时 fail-closed 丢弃（中危：旧放行口径已废弃，
     * 不靠 ACL 假设兜底；与 handleDoorEvent 同口径）。
     */
    private static boolean rejectDeviceIdMismatch(String topic, JsonNode node, String topicDeviceId, String kind) {
        String bodyDeviceId = node.path("deviceId").asText("");
        if ("unknown".equals(topicDeviceId)) {
            log.warn("{} event unknown topic device dropped topic={}", kind, topic);
            return true;
        }
        if (bodyDeviceId.isBlank() || bodyDeviceId.equals(topicDeviceId)) {
            return false;
        }
        log.warn("{} event deviceId mismatch topic={} body={} — dropped", kind, topicDeviceId, bodyDeviceId);
        return true;
    }

    /** H62a：edge 告警事件（如 EDGE_QUEUE_ABANDON）转发到运营告警通道（经 trade 内部端点）。 */
    private void handleAlert(String topic, JsonNode node, MqttMessage mqttMessage, String body) {
        String alertType = node.path("alertType").asText("");
        String message = node.path("message").asText("");
        String deviceId = extractDeviceId(topic);
        // 审计 P2-12：与 door 事件同口径——body.deviceId 与 topic 来源不符即丢弃，
        // 防持本柜凭据者伪造他柜告警（刷飞书/运营通道噪音）
        if (rejectDeviceIdMismatch(topic, node, deviceId, "alert")) {
            acknowledgeMessage(topic, mqttMessage);
            return;
        }
        log.warn("edge alert received device={} alertType={} message={}", deviceId, alertType, message);
        submitForward(topic, mqttMessage,
                () -> forwardAlert(topic, body, mqttMessage, alertType, message, deviceId));
    }

    /** R20-10：告警 HTTP 只在工作线程跑；失败不 ACK，交 C11 走重投/阈值丢弃。 */
    private void forwardAlert(String topic, String body, MqttMessage mqttMessage,
                              String alertType, String message, String deviceId) {
        try {
            tradeServiceClient.notifyOpsAlert(alertType, message, deviceId);
            acknowledgeMessage(topic, mqttMessage);
        } catch (Exception e) {
            onProcessingFailure(topic, body, mqttMessage, e);
        }
    }

    private void handleHeartbeat(String topic, JsonNode node, MqttMessage mqttMessage) {
        String deviceId = extractDeviceId(topic);
        // 审计 P2-12：与 door 事件同口径——心跳不得用 body.deviceId 覆盖 topic 来源（伪造他柜在线状态）
        if (rejectDeviceIdMismatch(topic, node, deviceId, "heartbeat")) {
            acknowledgeMessage(topic, mqttMessage);
            return;
        }
        String appVersionValue = textOrNull(node, "appVersion");
        final String appVersion = appVersionValue != null
                ? appVersionValue : textOrNull(node, "app_version");
        String firmwareVersionValue = textOrNull(node, "firmwareVersion");
        final String firmwareVersion = firmwareVersionValue != null
                ? firmwareVersionValue : textOrNull(node, "firmware_version");
        Integer currentTempC = parseTemp(node);
        Double humidityPct = parseDouble(node, "humidityPct", "humidity_pct");
        Double voltageV = parseDouble(node, "voltageV", "voltage_v");
        Double powerW = parseDouble(node, "powerW", "power_w");
        submitForward(topic, mqttMessage, () -> {
            // forwardHeartbeat 自己吞掉 trade 不可达（心跳不影响开门购物），故这里总是 ACK。
            forwardHeartbeat(deviceId, appVersion, firmwareVersion, currentTempC,
                    humidityPct, voltageV, powerW);
            acknowledgeMessage(topic, mqttMessage);
        });
    }

    private static Integer parseTemp(JsonNode node) {
        if (node.has(CURRENTTEMPC) && !node.get(CURRENTTEMPC).isNull()) {
            return node.path(CURRENTTEMPC).asInt();
        }
        if (node.has(CURRENT_TEMP_C) && !node.get(CURRENT_TEMP_C).isNull()) {
            return node.path(CURRENT_TEMP_C).asInt();
        }
        return null;
    }

    private static Double parseDouble(JsonNode node, String camel, String snake) {
        if (node.has(camel) && !node.get(camel).isNull()) {
            return node.path(camel).asDouble();
        }
        if (node.has(snake) && !node.get(snake).isNull()) {
            return node.path(snake).asDouble();
        }
        return null;
    }

    /** 心跳仅用于运营后台在线状态，trade 短暂不可达时不影响开门购物流程。 */
    private void forwardHeartbeat(String deviceId, String appVersion, String firmwareVersion, Integer currentTempC,
                                  Double humidityPct, Double voltageV, Double powerW) {
        try {
            tradeServiceClient.notifyHeartbeat(deviceId, appVersion, firmwareVersion, currentTempC,
                    humidityPct, voltageV, powerW);
            metrics.recordHeartbeatForwarded();
        } catch (Exception e) {
            metrics.recordHeartbeatDropped();
            log.warn("heartbeat forward skipped device={} (trade-service unreachable?): {}",
                    deviceId, e.getMessage());
        }
    }

    private void handleDoorEvent(String topic, JsonNode node, MqttMessage message, String body) {
        String topicDeviceId = extractDeviceId(topic);
        String bodyDeviceId = textOrNull(node, "deviceId");
        String deviceId = topicDeviceId;
        if ("unknown".equals(topicDeviceId)) {
            log.warn("door event unknown topic device dropped topic={}", topic);
            acknowledgeMessage(topic, message);
            return;
        }
        if (bodyDeviceId != null && !bodyDeviceId.isBlank()) {
            if (!bodyDeviceId.equals(topicDeviceId)) {
                log.warn("door event deviceId mismatch topic={} body={} session={}",
                        topicDeviceId, bodyDeviceId, node.path("sessionId").asText(null));
                acknowledgeMessage(topic, message);
                return;
            }
            deviceId = bodyDeviceId;
        }
        String sessionId = node.path("sessionId").asText(null);
        String doorStateStr = node.path("doorState").asText(null);
        if (sessionId == null || doorStateStr == null) {
            log.warn("invalid door event: {}", node);
            acknowledgeMessage(topic, message);
            return;
        }
        // 旧视频链已退役（2026-10-11 批6）：videoUri/uploadStatus/videoClips/cameraFusion
        // 不再解析转发；设备侧遗留上报字段直接忽略
        String gravityDeltasJson = textOrNull(node, "gravityDeltasJson");
        if (gravityDeltasJson == null) {
            gravityDeltasJson = textOrNull(node, "gravity_deltas");
        }
        // 稳定幂等键：session + 门状态 + 事件序号（有则用）；视频元数据易变不参与（B-2）
        String eventSeq = textOrNull(node, "eventSeq");
        if (eventSeq == null) {
            eventSeq = textOrNull(node, "event_seq");
        }
        // sessionId/doorState/eventSeq 都会被原样拼进 Redis 去重键与本地限流窗口键：不合白名单即
        // 丢弃并计数（不抛异常，避免打断 Paho 订阅循环；消息在此直接 ACK，重投也只会再次不合规）。
        if (!SafeKeyParts.isSafe(sessionId) || !SafeKeyParts.isSafe(doorStateStr)
                || (eventSeq != null && !SafeKeyParts.isSafe(eventSeq))) {
            metrics.recordMessageInvalidKey();
            log.warn("door event dropped: unsafe key part sessionLen={} stateLen={} seqLen={} topic={}",
                    sessionId.length(), doorStateStr.length(),
                    eventSeq == null ? -1 : eventSeq.length(), topic);
            acknowledgeMessage(topic, message);
            return;
        }
        String fingerprint = eventSeq != null
                ? "seq:" + eventSeq
                : String.join("|", nonNull(gravityDeltasJson));
        if (deduplicator.seen(sessionId, doorStateStr, fingerprint)) {
            metrics.recordDoorDeduped();
            log.info("duplicate door event ignored session={} state={}", sessionId, doorStateStr);
            acknowledgeMessage(topic, message);
            return;
        }
        // A6：去重键含设备可控 eventSeq（重投幂等所必需），改值可绕过去重——
        // 第二层同 session+state 滑动窗口限流截断刷量（超限丢弃+ACK+rate_limited 指标）
        if (!deduplicator.tryAcquireForwardSlot(sessionId, doorStateStr)) {
            metrics.recordDoorRateLimited();
            log.warn("door event rate limited session={} state={} topic={} (eventSeq churn?)",
                    sessionId, doorStateStr, topic);
            acknowledgeMessage(topic, message);
            return;
        }
        DoorState doorState;
        try {
            doorState = DoorState.valueOf(doorStateStr);
        } catch (IllegalArgumentException e) {
            // M11：seen() 不写键，无需 clear
            log.warn("invalid doorState={} session={} topic={}", doorStateStr, sessionId, topic);
            acknowledgeMessage(topic, message);
            return;
        }
        // R20-10：回调线程到此为止——只做 JSON 解析/去重/限流等纯内存操作，
        // 出站 HTTP 与随后的 mark/ACK 全部交给工作线程。
        // §04#18：转发前先抢占 in-flight 键（SET NX PX）。seen() 只是「读」，重投并发时
        // 双方都读不到键 ⇒ 同一事件被转发两次；抢占成功的那一份才有权调 trade。
        DoorEventDeduplicator.ForwardClaim claim =
                deduplicator.tryClaimForward(sessionId, doorStateStr, fingerprint).orElse(null);
        if (claim == null) {
            metrics.recordDoorDeduped();
            log.info("door event already in flight, duplicated delivery dropped session={} state={}",
                    sessionId, doorStateStr);
            acknowledgeMessage(topic, message);
            return;
        }
        DoorEventRequest request = new DoorEventRequest(
                sessionId, deviceId, doorState, System.currentTimeMillis(), gravityDeltasJson);
        boolean submitted = submitForward(topic, message, () -> forwardDoorEvent(topic, body, message, request,
                sessionId, doorStateStr, fingerprint, claim));
        if (!submitted) {
            // 提交被拒（队列满）：消息留作未 ACK 等重投，必须立刻归还 in-flight 抢占，
            // 否则重投会在 2 分钟 TTL 内被自己挡住（假去重，事件被拖到超时才处理）。
            deduplicator.releaseForward(sessionId, doorStateStr, fingerprint, claim);
        }
    }

    /** R20-10：ACK 与幂等键仍严格排在 HTTP 成功之后（C11 + M11），只是换了线程。 */
    private void forwardDoorEvent(String topic, String body, MqttMessage message,
                                  DoorEventRequest request, String sessionId,
                                  String doorStateStr, String fingerprint,
                                  DoorEventDeduplicator.ForwardClaim claim) {
        try {
            tradeServiceClient.notifyDoorEvent(request);
            // M11：转发成功后才写幂等键；失败不 mark，重投后 seen=false 可再处理
            deduplicator.mark(sessionId, doorStateStr, fingerprint);
            metrics.recordDoorForwarded();
            acknowledgeMessage(topic, message);
        } catch (Exception e) {
            // C11/M11：转发失败不 ACK 也不 mark，broker 重连后重投（B-2）
            metrics.recordTradeFailure();
            onProcessingFailure(topic, body, message, e);
        } finally {
            // 成功/失败都要归还抢占：失败后重投必须能重新抢占（失败不等于「已转发」）
            deduplicator.releaseForward(sessionId, doorStateStr, fingerprint, claim);
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        if (!node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String value = node.path(field).asText(null);
        return value != null && !value.isBlank() ? value : null;
    }

    private static String nonNull(String value) {
        return value != null ? value : "";
    }

    private String extractDeviceId(String topic) {
        String t = topic == null ? "" : topic.trim();
        // 共享订阅投递偶发带 $share/{group}/ 前缀（B-4）
        if (t.startsWith("$share/")) {
            String[] shareParts = t.split("/", 3);
            t = shareParts.length >= 3 ? shareParts[2] : t;
        }
        String[] parts = t.split("/");
        if (parts.length >= 2 && "cabinet".equals(parts[0]) && !parts[1].isBlank()) {
            return parts[1];
        }
        return "unknown";
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
        // no-op
    }

    private void subscribeEvents() throws MqttException {
        if (client != null && client.isConnected()) {
            // Shared subscription: only one instance receives each event with replicas
            client.subscribe(MqttTopics.ALL_EVENTS_SHARED, 1);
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
        } catch (Exception e) {
            throw new IllegalStateException("failed to create MQTT persistence dir " + dir, e);
        }
        return new MqttDefaultFilePersistence(dir.toString());
    }
}

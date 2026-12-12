package com.aicabinet.device.service;

import com.aicabinet.device.client.TradeServiceClient;
import com.aicabinet.device.mqtt.MqttCommandPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DeviceCommandService {

    private final MqttCommandPublisher mqttPublisher;
    private final DeviceCommandTracker commandTracker;
    private final TradeServiceClient tradeServiceClient;

    public DeviceCommandService(MqttCommandPublisher mqttPublisher,
                                DeviceCommandTracker commandTracker,
                                TradeServiceClient tradeServiceClient) {
        this.mqttPublisher = mqttPublisher;
        this.commandTracker = commandTracker;
        this.tradeServiceClient = tradeServiceClient;
    }

    public String openDoor(String deviceId, String sessionId, Long userId, boolean operatorMode) {
        assertDeviceRegistered(deviceId);
        // 🔴 2026-12-12：先登记后发布。旧序（先发 MQTT、后写 Redis）在 prod 严格模式下
        // Redis 抖动会让 recordPublished 抛 500，trade 侧重试 3 次各发一条 OPEN_DOOR，
        // 随后会话被置 FAILED（兜账只救 CANCELLED）⇒ 门已开、货已取、无结算。
        // 现在登记失败即拒绝下发：没有可追踪的命令就不开门。
        // 残留：登记成功但发布失败时，该命令会在 ACK 阈值后回调一次 openDoorFailed（trade 侧幂等）。
        String commandId = MqttCommandPublisher.newCommandId();
        commandTracker.recordPublished(commandId, deviceId, sessionId);
        mqttPublisher.publishOpenDoor(commandId, deviceId, sessionId, userId, operatorMode);
        return commandId;
    }

    public String setTargetTemp(String deviceId, int targetTempC) {
        assertDeviceRegistered(deviceId);
        String commandId = mqttPublisher.publishSetTargetTemp(deviceId, targetTempC);
        commandTracker.recordPublished(commandId, deviceId, null);
        return commandId;
    }

    public String sendOpsCommand(String deviceId, String commandType) {
        assertDeviceRegistered(deviceId);
        String commandId = mqttPublisher.publishOpsCommand(deviceId, commandType);
        commandTracker.recordPublished(commandId, deviceId, null);
        return commandId;
    }

    public DeviceCommandTracker.CommandStatus getCommandStatus(String commandId) {
        return commandTracker.getStatus(commandId);
    }

    /** B-22：未知柜机不发 MQTT，避免污染 broker / 误操作。 */
    private void assertDeviceRegistered(String deviceId) {
        if (deviceId == null || deviceId.isBlank() || !tradeServiceClient.deviceExists(deviceId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "device not found");
        }
    }
}

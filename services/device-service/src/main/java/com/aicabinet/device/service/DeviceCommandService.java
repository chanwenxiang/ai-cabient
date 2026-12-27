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
        // 第10轮批次2：以 sessionId 为幂等键 claim——HTTP 响应丢失时 trade 重试
        // 同 session 只回首次 commandId，不再双发 OPEN_DOOR。无 sessionId 的
        // 调用保持旧口径（无幂等键可依）。
        boolean claimed = false;
        boolean republish = false;
        if (sessionId != null && !sessionId.isBlank()) {
            DeviceCommandTracker.OpenDoorClaim claim =
                    commandTracker.claimOpenDoor(sessionId, deviceId, commandId);
            if (claim == null || (!claim.claimed() && claim.commandId() == null)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "open-door session already claimed by another device");
            }
            if (!claim.claimed() && claim.publishStarted()) {
                return claim.commandId();
            }
            // U-D11：既有 claim 未发布（首次 publish 抛错未封）→ 同 commandId 补发，
            // 不再只回 commandId 让会话等 ACK 超时判死。
            republish = !claim.claimed();
            commandId = claim.commandId();
            claimed = true;
        }
        if (republish) {
            DeviceCommandTracker.CommandStatus existing = commandTracker.getStatus(commandId);
            if (existing != null && !"PENDING".equals(existing.status())) {
                // 已 ACK/失败/超时终态：不补发，回既有 commandId
                return commandId;
            }
            if (existing == null) {
                commandTracker.recordPublished(commandId, deviceId, sessionId);
            }
        } else {
            try {
                commandTracker.recordPublished(commandId, deviceId, sessionId);
            } catch (RuntimeException e) {
                // 登记失败=尚未发布：释放 claim 让重试真正下发
                if (claimed) {
                    commandTracker.releaseOpenDoorClaim(sessionId, commandId);
                }
                throw e;
            }
        }
        if (claimed && !commandTracker.tryBeginOpenDoorPublish(sessionId, commandId)) {
            // 并发重试已抢到发布权/已发布：回既有 commandId 不双发
            return commandId;
        }
        try {
            mqttPublisher.publishOpenDoor(commandId, deviceId, sessionId, userId, operatorMode);
        } catch (RuntimeException e) {
            // U-D11：发布抛错不封 PUBLISHED，解封回 CLAIMED 供重试同 commandId 补发。
            // 残留：抛错也可能已达 broker，补发同 commandId 依赖设备按 commandId 去重；
            // 真未达时补发救回会话，优于旧口径直接等 ACK 超时判死。
            if (claimed) {
                commandTracker.revertOpenDoorPublish(sessionId, commandId);
            }
            throw e;
        }
        if (claimed) {
            commandTracker.markOpenDoorPublished(sessionId, commandId);
        }
        return commandId;
    }

    public String setTargetTemp(String deviceId, int targetTempC) {
        assertDeviceRegistered(deviceId);
        // 批次A：与开门同序「先登记后发布」——原先先发 MQTT 后写 Redis，登记失败/重试会
        // 重复下发且命令不可追踪（调温/LOCK/REBOOT 均非幂等到可盲重试）。
        // 登记失败即拒绝下发；登记成功但发布失败时命令停在待 ACK，由 ACK 阈值兜底。
        String commandId = MqttCommandPublisher.newCommandId();
        commandTracker.recordPublished(commandId, deviceId, null);
        mqttPublisher.publishSetTargetTemp(commandId, deviceId, targetTempC);
        return commandId;
    }

    public String sendOpsCommand(String deviceId, String commandType) {
        assertDeviceRegistered(deviceId);
        // 同上：LOCK/UNLOCK/REBOOT 先登记后发布，登记失败不下发。
        String commandId = MqttCommandPublisher.newCommandId();
        commandTracker.recordPublished(commandId, deviceId, null);
        mqttPublisher.publishOpsCommand(commandId, deviceId, commandType);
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

package com.aicabinet.device.service;

import com.aicabinet.device.client.TradeServiceClient;
import com.aicabinet.device.mqtt.MqttCommandPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeviceCommandServiceTest {

    @Mock MqttCommandPublisher mqttPublisher;
    @Mock DeviceCommandTracker commandTracker;
    @Mock TradeServiceClient tradeServiceClient;

    private DeviceCommandService service;

    @BeforeEach
    void setUp() {
        service = new DeviceCommandService(mqttPublisher, commandTracker, tradeServiceClient);
        // 第10轮批次2：默认 session claim 成功（本次抢到下发权）
        org.mockito.Mockito.lenient()
                .when(commandTracker.claimOpenDoor(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> new DeviceCommandTracker.OpenDoorClaim(
                        true, inv.getArgument(2), false));
        org.mockito.Mockito.lenient()
                .when(commandTracker.tryBeginOpenDoorPublish(anyString(), anyString()))
                .thenReturn(true);
    }

    @Test
    void openDoor_duplicateSession_returnsExistingCommandWithoutSecondPublish() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        when(commandTracker.claimOpenDoor(eq("S-1"), eq("CAB-001"), anyString()))
                .thenReturn(new DeviceCommandTracker.OpenDoorClaim(false, "cmd-first"));

        String commandId = service.openDoor("CAB-001", "S-1", 7L, false);

        // HTTP 响应丢失重试：回首次 commandId，不双发 OPEN_DOOR、不重复登记
        assertEquals("cmd-first", commandId);
        verify(mqttPublisher, never()).publishOpenDoor(anyString(), anyString(), anyString(),
                anyLong(), anyBoolean());
        verify(commandTracker, never()).recordPublished(anyString(), anyString(), anyString());
    }

    @Test
    void openDoor_recordFailure_releasesClaimForRetry() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        doThrow(new IllegalStateException("redis command publish unavailable"))
                .when(commandTracker).recordPublished(anyString(), anyString(), anyString());

        assertThrows(IllegalStateException.class, () -> service.openDoor("CAB-001", "S-1", 7L, false));

        verify(commandTracker).releaseOpenDoorClaim(eq("S-1"), anyString());
        verify(mqttPublisher, never()).publishOpenDoor(anyString(), anyString(), anyString(),
                anyLong(), anyBoolean());
    }

    /** Q8: 未知柜 OPEN_DOOR → 404，不向 broker 发令。 */
    @Test
    void openDoor_unknownDevice_returns404_withoutMqtt() {
        when(tradeServiceClient.deviceExists("CAB-UNKNOWN")).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.openDoor("CAB-UNKNOWN", "S-1", 7L, false));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        verify(mqttPublisher, never()).publishOpenDoor(anyString(), anyString(), anyLong(), anyBoolean());
        verify(mqttPublisher, never()).publishOpenDoor(anyString(), anyString(), anyString(), anyLong(), anyBoolean());
        verify(commandTracker, never()).recordPublished(anyString(), anyString(), anyString());
    }

    @Test
    void openDoor_registeredDevice_recordsBeforePublish() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        when(mqttPublisher.publishOpenDoor(anyString(), eq("CAB-001"), eq("S-1"), eq(7L), eq(false)))
                .thenAnswer(inv -> inv.getArgument(0));

        String commandId = service.openDoor("CAB-001", "S-1", 7L, false);

        assertNotNull(commandId);
        // 2026-12-12：先登记后发布——没有可追踪的命令就不开门（否则 Redis 抖动会让 trade 重试 3 次各发一条）。
        org.mockito.InOrder order = inOrder(commandTracker, mqttPublisher);
        order.verify(commandTracker).recordPublished(commandId, "CAB-001", "S-1");
        order.verify(mqttPublisher).publishOpenDoor(commandId, "CAB-001", "S-1", 7L, false);
    }

    @Test
    void openDoor_recordFailure_doesNotPublish() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        doThrow(new IllegalStateException("redis command publish unavailable"))
                .when(commandTracker).recordPublished(anyString(), anyString(), anyString());

        assertThrows(IllegalStateException.class, () -> service.openDoor("CAB-001", "S-1", 7L, false));

        verify(mqttPublisher, never()).publishOpenDoor(anyString(), anyString(), anyString(), anyLong(), anyBoolean());
    }

    /** 批次A：调温与开门同序——先登记后发布。 */
    @Test
    void setTargetTemp_recordsBeforePublish() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        when(mqttPublisher.publishSetTargetTemp(anyString(), eq("CAB-001"), eq(4)))
                .thenAnswer(inv -> inv.getArgument(0));

        String commandId = service.setTargetTemp("CAB-001", 4);

        org.mockito.InOrder order = inOrder(commandTracker, mqttPublisher);
        order.verify(commandTracker).recordPublished(commandId, "CAB-001", null);
        order.verify(mqttPublisher).publishSetTargetTemp(commandId, "CAB-001", 4);
    }

    /** 批次A：运维指令登记失败即不下发（LOCK/REBOOT 不可盲重试）。 */
    @Test
    void sendOpsCommand_recordFailure_doesNotPublish() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        doThrow(new IllegalStateException("redis command publish unavailable"))
                .when(commandTracker).recordPublished(anyString(), anyString(), isNull());

        assertThrows(IllegalStateException.class, () -> service.sendOpsCommand("CAB-001", "REBOOT"));

        verify(mqttPublisher, never()).publishOpsCommand(anyString(), anyString(), anyString());
    }

    /** U-D11：首次发布抛错不封 PUBLISHED，解封供重试补发。 */
    @Test
    void openDoor_publishFailure_revertsClaimNotPublished() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        doThrow(new IllegalStateException("broker down"))
                .when(mqttPublisher).publishOpenDoor(anyString(), anyString(), anyString(),
                        anyLong(), anyBoolean());

        assertThrows(IllegalStateException.class,
                () -> service.openDoor("CAB-001", "S-1", 7L, false));

        verify(commandTracker).revertOpenDoorPublish(eq("S-1"), anyString());
        verify(commandTracker, never()).markOpenDoorPublished(anyString(), anyString());
    }

    /** U-D11：重试命中未发布 claim → 同 commandId 补发并封存。 */
    @Test
    void openDoor_retryUnpublishedClaim_republishesSameCommand() {
        when(tradeServiceClient.deviceExists("CAB-001")).thenReturn(true);
        when(commandTracker.claimOpenDoor(eq("S-1"), eq("CAB-001"), anyString()))
                .thenReturn(new DeviceCommandTracker.OpenDoorClaim(false, "cmd-first", false));
        when(commandTracker.getStatus("cmd-first")).thenReturn(
                new DeviceCommandTracker.CommandStatus(
                        "cmd-first", "CAB-001", "S-1", "PENDING", null, 1L, null));

        String commandId = service.openDoor("CAB-001", "S-1", 7L, false);

        assertEquals("cmd-first", commandId);
        verify(mqttPublisher).publishOpenDoor("cmd-first", "CAB-001", "S-1", 7L, false);
        verify(commandTracker).markOpenDoorPublished("S-1", "cmd-first");
        verify(commandTracker, never()).recordPublished(anyString(), anyString(), anyString());
    }
}

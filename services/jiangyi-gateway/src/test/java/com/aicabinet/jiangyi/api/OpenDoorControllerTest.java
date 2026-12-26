package com.aicabinet.jiangyi.api;

import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.tracker.CommandTracker;
import com.aicabinet.jiangyi.ws.DeviceWebSocketHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第16轮开门命令幂等：重复请求不重发帧、已完成/他机占用拒绝、非法 session 不下发。 */
@ExtendWith(MockitoExtension.class)
class OpenDoorControllerTest {

    @Mock private TradeInternalClient tradeInternalClient;
    @Mock private DeviceWebSocketHandler deviceWebSocketHandler;
    @Mock private CommandTracker commandTracker;

    private OpenDoorController controller() {
        return new OpenDoorController(tradeInternalClient, deviceWebSocketHandler, commandTracker);
    }

    private void boundDevice() {
        TradeInternalClient.JiangyiDeviceView device = new TradeInternalClient.JiangyiDeviceView(
                "DEV-1", "SN-1", "ID-1", "model", "v1", "BOUND", 1L, null, null, true);
        when(tradeInternalClient.device("DEV-1")).thenReturn(Optional.of(device));
    }

    @Test
    void openDoor_duplicatePending_suppressedWithoutResend() {
        boundDevice();
        when(commandTracker.registerClaim(CommandTracker.Kind.OPEN, "123", "DEV-1", "ID-1"))
                .thenReturn(CommandTracker.RegisterOutcome.EXISTING);

        controller().openDoor("DEV-1",
                new OpenDoorController.OpenDoorRequest("123", 1L, false, false));

        verify(deviceWebSocketHandler, never()).sendOpenDoor(any(), any());
        verify(deviceWebSocketHandler, never()).sendOpenStockDoor(any(), any());
    }

    @Test
    void openDoor_alreadyAckedOrForeign_rejectedWithoutSend() {
        boundDevice();
        when(commandTracker.registerClaim(CommandTracker.Kind.OPEN, "123", "DEV-1", "ID-1"))
                .thenReturn(CommandTracker.RegisterOutcome.REJECTED);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller().openDoor("DEV-1",
                        new OpenDoorController.OpenDoorRequest("123", 1L, false, false)));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(deviceWebSocketHandler, never()).sendOpenDoor(any(), any());
    }

    @Test
    void openDoor_unsafeSessionId_rejectedBeforeDispatch() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller().openDoor("DEV-1",
                        new OpenDoorController.OpenDoorRequest("bad session!", 1L, false, false)));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(deviceWebSocketHandler, never()).sendOpenDoor(any(), any());
        verify(commandTracker, never()).registerClaim(any(), any(), any(), any());
    }

    @Test
    void openDoor_firstDispatch_sendsOnce() {
        boundDevice();
        when(commandTracker.registerClaim(CommandTracker.Kind.OPEN, "123", "DEV-1", "ID-1"))
                .thenReturn(CommandTracker.RegisterOutcome.NEW);
        when(deviceWebSocketHandler.isOnline("ID-1")).thenReturn(true);
        when(deviceWebSocketHandler.sendOpenDoor("ID-1", "123")).thenReturn(true);

        controller().openDoor("DEV-1",
                new OpenDoorController.OpenDoorRequest("123", 1L, false, false));

        verify(deviceWebSocketHandler).sendOpenDoor("ID-1", "123");
    }
}

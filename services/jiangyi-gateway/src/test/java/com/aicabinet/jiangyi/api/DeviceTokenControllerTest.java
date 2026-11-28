package com.aicabinet.jiangyi.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.client.TradeInternalClient.JiangyiDeviceView;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class DeviceTokenControllerTest {

    private DeviceTokenService tokenService;
    private TradeInternalClient tradeClient;
    private StringRedisTemplate redis;
    private DeviceTokenController controller;

    @BeforeEach
    void setUp() {
        tokenService = mock(DeviceTokenService.class);
        tradeClient = mock(TradeInternalClient.class);
        redis = mock(StringRedisTemplate.class);
        controller = new DeviceTokenController(tokenService, tradeClient, redis, "test-secret");
        when(tradeClient.deviceBySn("SN-1")).thenReturn(Optional.of(device()));
        when(tokenService.issue(any())).thenReturn("jwt-token");
    }

    private static JiangyiDeviceView device() {
        return new JiangyiDeviceView("D-1", "SN-1", "identifier-1", "M-1", "v1",
                "BOUND", 1L, null, Instant.now(), true);
    }

    @Test
    void issueToken_allowsTwoWithinWindowAndRejectsThird() {
        doReturn(1L, 2L, 3L).when(redis)
                .execute(any(RedisScript.class), any(), anyString());

        assertEquals(200, controller.issueToken(new DeviceTokenController.TokenIssueRequest("SN-1")).get("status"));
        assertEquals(200, controller.issueToken(new DeviceTokenController.TokenIssueRequest("SN-1")).get("status"));
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller.issueToken(new DeviceTokenController.TokenIssueRequest("SN-1")));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, error.getStatusCode());
        verify(tokenService, times(2)).issue(any());
    }

    @Test
    void issueToken_redisFailureFailsClosed() {
        doThrow(new IllegalStateException("redis down")).when(redis)
                .execute(any(RedisScript.class), any(), anyString());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller.issueToken(new DeviceTokenController.TokenIssueRequest("SN-1")));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
        verify(tokenService, never()).issue(any());
    }
}

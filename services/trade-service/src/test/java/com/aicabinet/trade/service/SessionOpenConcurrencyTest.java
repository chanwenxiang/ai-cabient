package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateSessionRequest;
import com.aicabinet.common.dto.SessionDto;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 开门并发锁：固定顺序 用户锁 → 设备开门锁；任一抢不到明确 409 且不下发开门。
 * 用户锁防同用户双柜并发（设备锁按柜分开，挡不住双柜）；锁内二次查幂等键防同键双发。
 */
@ExtendWith(MockitoExtension.class)
class SessionOpenConcurrencyTest {

    @Mock private ShoppingSessionMapper repository;
    @Mock private DeviceServiceClient deviceClient;
    @Mock private SessionOpenService sessionOpenService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApiRateLimitService apiRateLimitService;

    private SessionService service;

    @BeforeEach
    void setUp() {
        service = new SessionService(
                repository, deviceClient, null, null, null, null, null, null,
                sessionOpenService, null, null, null, null, null, null, null, null,
                distributedLockService, null, apiRateLimitService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void createSession_whenUserOpenLockBusy_rejectsAndNeverTriesDeviceLock() {
        when(distributedLockService.tryLock(SessionService.userOpenLockKey(1L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createSession(1L, new CreateSessionRequest("CAB-002", null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("您有一笔开门正在处理中，请稍后重试", ex.getReason());
        verify(distributedLockService, never())
                .tryLock(eq(SessionService.sessionOpenLockKey("CAB-002")), eq(60L), eq(5L));
        verify(sessionOpenService, never()).persistConsumerOpeningSession(any(), any());
    }

    @Test
    void createSession_whenDeviceOpenLockBusy_rejectsWithConflictAndReleasesUserLock() {
        when(distributedLockService.tryLock(SessionService.userOpenLockKey(1L), 60L, 5L))
                .thenReturn(true);
        when(distributedLockService.tryLock(
                SessionService.sessionOpenLockKey("CAB-001"), 60L, 5L))
                .thenReturn(false);

        CreateSessionRequest request = new CreateSessionRequest("CAB-001", null);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createSession(1L, request));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("设备开门处理中，请稍后重试", ex.getReason());
        verify(distributedLockService).unlockAfterTransaction(eq(SessionService.userOpenLockKey(1L)), org.mockito.ArgumentMatchers.any());
        verify(sessionOpenService, never()).persistConsumerOpeningSession(any(), any());
    }

    @Test
    void createSession_acquiresUserLockBeforeDeviceLockAndReleasesBoth() {
        when(distributedLockService.tryLock(SessionService.userOpenLockKey(1L), 60L, 5L))
                .thenReturn(true);
        when(distributedLockService.tryLock(SessionService.sessionOpenLockKey("CAB-001"), 60L, 5L))
                .thenReturn(true);
        SessionDto dto = new SessionDto("S-1", 1L, "CAB-001", SessionState.OPENING,
                null, null, null, null, null, null);
        when(sessionOpenService.persistConsumerOpeningSession(eq(1L), any())).thenReturn(dto);

        SessionDto out = service.createSession(1L, new CreateSessionRequest("CAB-001", null));

        assertEquals("S-1", out.sessionId());
        InOrder order = inOrder(distributedLockService);
        order.verify(distributedLockService).tryLock(SessionService.userOpenLockKey(1L), 60L, 5L);
        order.verify(distributedLockService).tryLock(SessionService.sessionOpenLockKey("CAB-001"), 60L, 5L);
        order.verify(distributedLockService).unlockAfterTransaction(eq(SessionService.sessionOpenLockKey("CAB-001")), org.mockito.ArgumentMatchers.any());
        order.verify(distributedLockService).unlockAfterTransaction(eq(SessionService.userOpenLockKey(1L)), org.mockito.ArgumentMatchers.any());
        verify(deviceClient).requestOpenDoor("S-1", "CAB-001", 1L, false);
    }

    @Test
    void createSession_sameKeyRacedInsideLocks_replaysInsteadOfDoubleOpen() {
        // 快路径未命中（先到者未提交），进双锁后二次查命中先到者会话 ⇒ 回放，不再落库/下发
        ShoppingSession raced = new ShoppingSession();
        raced.setSessionId("S-RACED");
        raced.setUserId(1L);
        raced.setDeviceId("CAB-001");
        raced.setIdempotencyKey("K-RACE");
        raced.setState(SessionState.OPENING);
        when(repository.findByIdempotencyKey("K-RACE"))
                .thenReturn(Optional.empty(), Optional.of(raced));
        when(distributedLockService.tryLock(SessionService.userOpenLockKey(1L), 60L, 5L))
                .thenReturn(true);
        when(distributedLockService.tryLock(SessionService.sessionOpenLockKey("CAB-001"), 60L, 5L))
                .thenReturn(true);

        SessionDto out = service.createSession(1L, new CreateSessionRequest("CAB-001", "K-RACE"));

        assertEquals("S-RACED", out.sessionId());
        verify(sessionOpenService, never()).persistConsumerOpeningSession(any(), any());
        verify(deviceClient, never()).requestOpenDoor(any(), any(), any(), eq(false));
    }
}

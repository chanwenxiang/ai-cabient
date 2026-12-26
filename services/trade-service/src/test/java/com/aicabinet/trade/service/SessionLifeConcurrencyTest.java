package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionLifeConcurrencyTest {

    @Mock private ShoppingSessionMapper repository;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private DistributedLockService distributedLockService;

    private SessionService service;

    @BeforeEach
    void setUp() {
        service = new SessionService(
                repository,
                null, null, null, null, null, null, null,
                null, null, null, null, null, null,
                null, orderRepository, null,
                distributedLockService, null, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        SessionSettleService settleService = new SessionSettleService(
                repository, null, null, null, service);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sessionSettleService", settleService);
    }

    @Test
    void settleAfterClose_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                SessionService.sessionLifeLockKey("S-LOCK-1"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.settleAfterClose("S-LOCK-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void cancelSession_whenSessionNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                SessionService.sessionLifeLockKey("S-LOCK-2"), 60L, 5L))
                .thenReturn(true);
        when(repository.findByIdForUpdate("S-LOCK-2")).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.cancelSession(1L, "S-LOCK-2"));

        verify(distributedLockService).unlockAfterTransaction(eq(SessionService.sessionLifeLockKey("S-LOCK-2")), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void settleAfterClose_whenNotRecognizing_unlocksWithoutSettling() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-LOCK-3");
        session.setState(SessionState.COMPLETED);
        when(distributedLockService.tryLock(
                SessionService.sessionLifeLockKey("S-LOCK-3"), 60L, 5L))
                .thenReturn(true);
        when(repository.findById("S-LOCK-3")).thenReturn(Optional.of(session));

        service.settleAfterClose("S-LOCK-3");

        verify(distributedLockService).unlockAfterTransaction(eq(SessionService.sessionLifeLockKey("S-LOCK-3")), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void lifeLock_startsAndStopsHeartbeatAroundAction() {
        LockHeartbeat heartbeat = org.mockito.Mockito.mock(LockHeartbeat.class);
        java.util.concurrent.ScheduledFuture<?> future = org.mockito.Mockito.mock(java.util.concurrent.ScheduledFuture.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "lifeLockHeartbeat", heartbeat);
        when(distributedLockService.tryLock(SessionService.sessionLifeLockKey("S-HEARTBEAT"), 60L, 5L))
                .thenReturn(true);
        org.mockito.Mockito.doReturn(future).when(heartbeat)
                .start(eq(SessionService.sessionLifeLockKey("S-HEARTBEAT")), anyLong());

        assertEquals("ok", service.runWithSessionLifeLock("S-HEARTBEAT", () -> "ok"));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(heartbeat, distributedLockService);
        order.verify(heartbeat).start(eq(SessionService.sessionLifeLockKey("S-HEARTBEAT")), anyLong());
        // 心跳活到事务完成：unlockAfterTransaction 携带同一 future，由事务同步器 afterCompletion 停心跳并解锁
        order.verify(distributedLockService).unlockAfterTransaction(
                eq(SessionService.sessionLifeLockKey("S-HEARTBEAT")), eq(future));
    }

    @Test
    void forceCancel_whenOrderExistsOnlyBySession_rejectsWithoutCancelling() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-LINKED");
        session.setState(SessionState.SETTLING);
        com.aicabinet.trade.domain.CabinetOrder order = new com.aicabinet.trade.domain.CabinetOrder();
        order.setOrderId("O-LINKED");
        order.setStatus("PAID");
        when(distributedLockService.tryLock(SessionService.sessionLifeLockKey("S-LINKED"), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate("S-LINKED")).thenReturn(Optional.of(session));
        when(orderRepository.findBySessionId("S-LINKED")).thenReturn(Optional.of(order));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.forceCancelForOperations("S-LINKED", "test"));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertEquals(SessionState.SETTLING, session.getState());
        verify(distributedLockService).unlockAfterTransaction(eq(SessionService.sessionLifeLockKey("S-LINKED")), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void forceCancel_whenChargePending_rejectsConflictAndReleasesLock() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-CHARGE");
        session.setState(SessionState.SHOPPING);
        session.setOrderId("O-CHARGE");
        when(distributedLockService.tryLock(
                SessionService.sessionLifeLockKey("S-CHARGE"), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate("S-CHARGE")).thenReturn(Optional.of(session));
        when(orderRepository.existsChargePending(
                OrderPaymentService.chargePendingIdempotencyKey("O-CHARGE"))).thenReturn(true);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.forceCancelForOperations("S-CHARGE", "test"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(distributedLockService).unlockAfterTransaction(eq(SessionService.sessionLifeLockKey("S-CHARGE")), org.mockito.ArgumentMatchers.any());
    }
}

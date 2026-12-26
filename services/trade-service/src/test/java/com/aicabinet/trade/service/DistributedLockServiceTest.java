package com.aicabinet.trade.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.mockito.Mockito.lenient;

/**
 * 分布式锁租约与解锁行为单测（BE-003）。
 */
@ExtendWith(MockitoExtension.class)
class DistributedLockServiceTest {

    @Mock RedissonClient redissonClient;
    @Mock RLock rLock;

    DistributedLockService lockService;

    @BeforeEach
    void setUp() {
        lockService = new DistributedLockService(redissonClient);
        lenient().when(redissonClient.getLock(startsWith("aicabinet:lock:"))).thenReturn(rLock);
    }

    @Test
    void tryLock_rejectsNonPositiveLease() {
        assertThrows(IllegalArgumentException.class, () -> lockService.tryLock("inv:CAB-001", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> lockService.tryLock("inv:CAB-001", -1));
    }

    @Test
    void tryLock_acquiresWithLease() throws Exception {
        when(rLock.tryLock(1L, 30L, TimeUnit.SECONDS)).thenReturn(true);
        assertTrue(lockService.tryLock("inv:CAB-001", 30, 1));
        verify(rLock).tryLock(1L, 30L, TimeUnit.SECONDS);
    }

    @Test
    void unlock_onlyWhenHeldByCurrentThread() {
        when(rLock.isHeldByCurrentThread()).thenReturn(false);
        lockService.unlock("inv:CAB-001");
        verify(rLock, never()).unlock();

        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        lockService.unlock("inv:CAB-001");
        verify(rLock).unlock();
    }

    @Test
    void unlock_insideTransaction_defersUntilAfterCompletion() {
        // @Transactional 体内 finally unlock：事务未提交前不得释放，afterCompletion 才真解锁
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        RScript script = mock(RScript.class);
        lenient().when(redissonClient.getId()).thenReturn("test-client");
        lenient().when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(script);
        lenient().when(script.eval(any(), anyString(), any(), anyList(), any(), any()))
                .thenReturn(1L);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            lockService.unlock("inv:CAB-001");
            verify(rLock, never()).unlock();
            List<TransactionSynchronization> syncs =
                    TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1, syncs.size());
            syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            verify(rLock).unlock();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void unlockImmediately_insideTransaction_releasesNowWithoutDeferring() {
        // afterCompletion 回调内入口：事务同步仍在也必须立即释放，不得二次延后漏放
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            lockService.unlockImmediately("inv:CAB-001");
            verify(rLock).unlock();
            assertEquals(0, TransactionSynchronizationManager.getSynchronizations().size());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void unlockAfterTransaction_insideTransaction_keepsHeartbeatUntilAfterCompletion() {
        // 第10轮批次2：心跳不得在 finally 停掉只靠续租60s——事务完成才停+解锁
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                mock(java.util.concurrent.ScheduledFuture.class);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            lockService.unlockAfterTransaction("inv:CAB-001", heartbeat);
            verify(rLock, never()).unlock();
            verify(heartbeat, never()).cancel(anyBoolean());
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            verify(heartbeat).cancel(false);
            verify(rLock).unlock();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void unlockAfterTransaction_noTransaction_releasesImmediately() {
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        java.util.concurrent.ScheduledFuture<?> heartbeat =
                mock(java.util.concurrent.ScheduledFuture.class);
        lockService.unlockAfterTransaction("inv:CAB-001", heartbeat);
        verify(heartbeat).cancel(false);
        verify(rLock).unlock();
    }

    @Test
    void releaseLock_insideTransaction_defersUntilAfterCompletion() {
        // acquireLock/releaseLock 同型包装不得绕过事务延后
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        when(rLock.getName()).thenReturn("aicabinet:lock:inv:CAB-001");
        RScript script = mock(RScript.class);
        lenient().when(redissonClient.getId()).thenReturn("test-client");
        lenient().when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(script);
        lenient().when(script.eval(any(), anyString(), any(), anyList(), any(), any()))
                .thenReturn(1L);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            lockService.releaseLock(rLock);
            verify(rLock, never()).unlock();
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            verify(rLock).unlock();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void unlock_deferredCallback_releasesExactlyOnce() {
        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            lockService.unlock("inv:CAB-001");
            verify(rLock, never()).unlock();
            List<TransactionSynchronization> syncs =
                    TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1, syncs.size());
            syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            verify(rLock, times(1)).unlock();
            // 回调执行后不得再注册新的延后回调（双重延后漏放的钉子）
            assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}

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
}

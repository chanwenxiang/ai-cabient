package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserBlacklist;
import com.aicabinet.trade.mapper.RiskEventMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-37 回归钉：**自动拉黑的分布式锁必须活到事务结束，不能活到方法结束**。
 *
 * <p>🔴 缺陷（2026-12-04 取证）：{@code RiskControlService.autoBlacklist} 在 {@code finally} 里
 * 就 {@code unlock}，而调用方 {@code DisputeService.saveOpenTicket → onDisputeCreated} 处在
 * 外层事务中。于是锁在事务提交**之前**释放：第二个线程拿到锁后
 * {@code findByIdForUpdate} 读不到尚未提交的黑名单行，继续 {@code save} 撞
 * {@code user_blacklist} 主键 → 申诉创建 500。</p>
 *
 * <p><b>为什么用 {@code TransactionSynchronizationManager.initSynchronization()} 而不是真事务</b>：
 * 判据只关心「锁释放挂在哪里」，与事务管理器、连接池无关。手工激活同步即可让
 * {@code isSynchronizationActive()} 为 true，再遍历 {@code getSynchronizations()} 触发
 * {@code afterCompletion} 模拟提交 —— 不需要 Spring 上下文，失败信息也直接指向锁时机。</p>
 *
 * <p><b>用「已存在则早退」分支</b>：让 {@code findByIdForUpdate} 返回有值，方法在
 * {@code save}/{@code recordEvent} 之前就 return，测试只聚焦锁释放时机，不牵连事件落库。</p>
 */
class RiskControlAutoBlacklistLockScopeTest {

    private static final Long USER_ID = 10001L;

    private UserBlacklistMapper blacklistRepository;
    private DistributedLockService distributedLockService;
    private RiskControlService service;
    private Method autoBlacklist;

    @BeforeEach
    void setUp() throws Exception {
        blacklistRepository = mock(UserBlacklistMapper.class);
        distributedLockService = mock(DistributedLockService.class);
        service = new RiskControlService(
                // properties 传 null：本类只走「已在黑名单 ⇒ 早退」分支，方法体不读配置。
                // （RiskControlProperties 是 trade.config 下的 record，与锁时机判据无关）
                null,
                blacklistRepository,
                mock(RiskEventMapper.class),
                mock(ShoppingSessionMapper.class),
                mock(ObjectMapper.class),
                distributedLockService);
        autoBlacklist = RiskControlService.class.getDeclaredMethod(
                "autoBlacklist", Long.class, String.class);
        autoBlacklist.setAccessible(true);

        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        // 已在黑名单 ⇒ 早退分支：不 save、不 recordEvent，只考察锁释放时机
        when(blacklistRepository.findByIdForUpdate(USER_ID))
                .thenReturn(Optional.of(new UserBlacklist()));
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private void invoke() {
        try {
            autoBlacklist.invoke(service, USER_ID, "risk");
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 🔴 主判据：有事务时，方法返回后锁**不得**释放 —— 必须等到 afterCompletion。 */
    @Test
    void withinTransaction_lockIsHeldUntilAfterCompletion() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            invoke();
            verify(distributedLockService, never()).unlock(anyString());

            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            assertFalse(syncs.isEmpty(), "没有注册任何事务同步回调 —— 锁会随方法返回而释放，P1-37 未修");

            // 模拟事务提交：此时才允许释放
            syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            verify(distributedLockService, times(1)).unlock(anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** 🔴 回滚路径同样要释放，否则锁泄漏到租约到期（60 秒）。 */
    @Test
    void withinTransaction_rollbackAlsoReleasesLock() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            invoke();
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            verify(distributedLockService, times(1)).unlock(anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** 无事务形态（定时任务等）：当场释放，不能因为改用回调而漏放。 */
    @Test
    void withoutTransaction_lockIsReleasedImmediately() {
        assertFalse(TransactionSynchronizationManager.isSynchronizationActive(),
                "前置条件：不应有激活的事务同步");
        invoke();
        verify(distributedLockService, times(1)).unlock(anyString());
    }

    /** 🔴 只释放一次：回调路径与 finally 路径不得重复 unlock。 */
    @Test
    void lockIsReleasedExactlyOnce_whenTransactionCompletes() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            invoke();
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            // 再触发一次也不应重复释放（released 标记）
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            verify(distributedLockService, times(1)).unlock(anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** 抢锁失败 ⇒ 直接返回，不注册回调、不释放（不能误解锁别人的锁）。 */
    @Test
    void lockBusy_doesNothing() {
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(false);
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertDoesNotThrow(this::invoke);
            verify(distributedLockService, never()).unlock(anyString());
            assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty(),
                    "抢锁失败却注册了事务同步回调 —— 会在提交时误解锁他人持有的锁");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}

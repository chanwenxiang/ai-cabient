package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.SessionExpireProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * C08/C09/M14：识别超时升级——会话/行锁、releaseIfFrozen、批处理失败计数。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SessionExpireRecognizingTest {

    @Mock private ShoppingSessionMapper repository;
    @Mock private CabinetOrderMapper orderRepository;
    @Mock private CabinetMetrics cabinetMetrics;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DisputeService disputeService;
    @Mock private ConsumerPreauthService consumerPreauthService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ScheduledTaskService taskService;
    @Mock private SessionService sessionService;

    private SessionExpireService expireService;

    @BeforeEach
    void setUp() {
        expireService = new SessionExpireService(
                repository,
                orderRepository,
                SessionExpireProperties.defaults(),
                cabinetMetrics,
                opsExceptionService,
                disputeService,
                consumerPreauthService,
                distributedLockService,
                taskService,
                sessionService,
                null);
        lenient().when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    private ShoppingSession staleRecognizing(String sessionId) {
        ShoppingSession s = new ShoppingSession();
        s.setSessionId(sessionId);
        s.setUserId(10001L);
        s.setDeviceId("CAB-001");
        s.setState(SessionState.RECOGNIZING);
        s.setUpdatedAt(Instant.now().minus(Duration.ofMinutes(30)));
        return s;
    }

    private void stubBatch(ShoppingSession... sessions) {
        when(repository.findByStateInAndUpdatedAtBefore(anyList(), any(Instant.class), eq(500)))
                .thenReturn(List.of(sessions));
    }

    /**
     * AP-02 同族（2026-12-08 detectUnpaidBeforeCharge 已改读 hold 表）：FAILED 会话的 preauth
     * 快照可能被旧副本整行覆盖成 0/NONE，而 consumer_preauth_hold 仍是 FROZEN。只按快照过滤
     * 会把这些会话漏掉 ⇒ 冻结资金悬挂，而这里是它唯一的自动出口。
     */
    @Test
    void releaseStaleFailedSessionHolds_picksUpSessionWhoseSnapshotLostFrozenState() {
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-F1");
        s.setUserId(10001L);
        s.setState(SessionState.FAILED);
        s.setPreauthStatus("NONE"); // 快照已被旧副本覆盖（AP-02 现场）
        s.setUpdatedAt(Instant.now().minus(Duration.ofHours(2)));
        stubBatch(s);
        // 2026-12-15（审查 P2）：冻结集合改为一次 IN 批量取（原先逐条 frozenHoldCents ⇒ N+1）
        when(consumerPreauthService.frozenHoldSessionIds(anyList())).thenReturn(java.util.Set.of("S-F1"));

        expireService.releaseStaleFailedSessionHolds();

        verify(consumerPreauthService).releaseIfFrozen(s);
    }

    /** 反向对照：快照非 FROZEN 且 hold 表也没有冻结额 ⇒ 不得白白走一遍释放链。 */
    @Test
    void releaseStaleFailedSessionHolds_skipsSessionWithNoFrozenHoldAnywhere() {
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-F2");
        s.setUserId(10001L);
        s.setState(SessionState.FAILED);
        s.setPreauthStatus("NONE");
        s.setUpdatedAt(Instant.now().minus(Duration.ofHours(2)));
        stubBatch(s);
        when(consumerPreauthService.frozenHoldSessionIds(anyList())).thenReturn(java.util.Set.of());

        expireService.releaseStaleFailedSessionHolds();

        verify(consumerPreauthService, never()).releaseIfFrozen(any());
    }

    /** C08：升级前抢 session:life 分布式锁并 findByIdForUpdate 行锁重查后再迁移。 */
    @Test
    void expireRecognizing_upgradesUnderSessionLifeLockAndRowLock() {
        ShoppingSession stale = staleRecognizing("S-R1");
        stubBatch(stale);
        when(repository.findByIdForUpdate("S-R1")).thenReturn(Optional.of(stale));

        expireService.expireStaleRecognizingSessions();

        verify(distributedLockService).tryLock(
                eq(SessionService.sessionLifeLockKey("S-R1")), eq(30L), eq(0L));
        verify(repository).findByIdForUpdate("S-R1");
        verify(sessionService).transition(stale, SessionState.DISPUTED);
        verify(disputeService).createTimeoutTicket(eq(stale), anyString());
        verify(taskService).finish(eq("session-recognizing-expire"), eq("SUCCESS"),
                contains("识别超时升级 1"), anyLong());
    }

    /** C08：抢锁失败跳过本会话（下轮重扫），不做任何迁移。 */
    @Test
    void expireRecognizing_lockBusy_skipsSession() {
        ShoppingSession stale = staleRecognizing("S-R2");
        stubBatch(stale);
        when(distributedLockService.tryLock(
                eq(SessionService.sessionLifeLockKey("S-R2")), eq(30L), eq(0L))).thenReturn(false);

        expireService.expireStaleRecognizingSessions();

        verify(repository, never()).findByIdForUpdate("S-R2");
        verify(sessionService, never()).transition(any(), any());
        verify(taskService).finish(eq("session-recognizing-expire"), eq("SUCCESS"),
                contains("本次无识别超时会话"), anyLong());
    }

    /**
     * C09（2026-12-15 审查 P1-3 修订）：预授权释放改到逐会话事务**提交之后**，其失败不阻断
     * 状态迁移、也不把本会话事务标成 rollback-only（releaseIfFrozen 是 REQUIRED，事务内 catch
     * 不住 —— 提交时仍炸 UnexpectedRollbackException，状态迁移被一起回滚）。
     */
    @Test
    void expireRecognizing_releaseFailureAfterCommit_doesNotBlockTransition() {
        ShoppingSession stale = staleRecognizing("S-R3");
        stubBatch(stale);
        when(repository.findByIdForUpdate("S-R3")).thenReturn(Optional.of(stale));
        doThrow(new RuntimeException("release failed"))
                .when(consumerPreauthService).releaseIfFrozen(stale);

        expireService.expireStaleRecognizingSessions();

        verify(sessionService).transition(stale, SessionState.DISPUTED);
        verify(disputeService).createTimeoutTicket(eq(stale), anyString());
        verify(taskService).finish(eq("session-recognizing-expire"), eq("SUCCESS"),
                contains("识别超时升级 1"), anyLong());
    }

    /** M14：单会话迁移异常计入 failures，任务置 FAILED 且 summary 带 failures=N。 */
    @Test
    void expireRecognizing_sessionFailure_countedInSummaryAndTaskFailed() {
        ShoppingSession stale = staleRecognizing("S-R4");
        stubBatch(stale);
        when(repository.findByIdForUpdate("S-R4")).thenReturn(Optional.of(stale));
        doThrow(new RuntimeException("transition failed"))
                .when(sessionService).transition(stale, SessionState.DISPUTED);
        doNothing().when(consumerPreauthService).releaseIfFrozen(stale);

        expireService.expireStaleRecognizingSessions();

        verify(taskService).finish(eq("session-recognizing-expire"), eq("FAILED"),
                contains("failures=1"), anyLong());
    }

    /** M14：升级成功不误报 failures。 */
    @Test
    void expireRecognizing_successSummaryHasNoFailuresSuffix() {
        ShoppingSession stale = staleRecognizing("S-R5");
        stubBatch(stale);
        when(repository.findByIdForUpdate("S-R5")).thenReturn(Optional.of(stale));

        expireService.expireStaleRecognizingSessions();

        verify(sessionService).transition(stale, SessionState.DISPUTED);
        verify(taskService).finish(eq("session-recognizing-expire"), eq("SUCCESS"),
                contains("识别超时升级 1"), anyLong());
    }

    @Test
    void expireSettling_withPaidOrder_bindsOrderAndDoesNotClaimUnpaid() {
        ShoppingSession stale = staleRecognizing("S-PAID");
        stale.setState(SessionState.SETTLING);
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-PAID");
        order.setSessionId("S-PAID");
        order.setStatus("PAID");
        stubBatch(stale);
        when(repository.findByIdForUpdate("S-PAID")).thenReturn(Optional.of(stale));
        when(orderRepository.findBySessionId("S-PAID")).thenReturn(Optional.of(order));

        expireService.expireStaleRecognizingSessions();

        assertEquals("O-PAID", stale.getOrderId());
        verify(disputeService).createTimeoutTicket(eq(stale),
                argThat(reason -> reason != null && reason.contains("结算收尾未完成")
                        && !reason.contains("暂未扣款")));
    }
}

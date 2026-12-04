package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CompensationTask;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.OrderSplitReturnLeg;
import com.aicabinet.trade.mapper.CompensationTaskMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.OrderSplitReturnLegMapper;
import com.aicabinet.trade.payment.WeChatProfitSharingService;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * L2-3：TCC/分布式事务重试下线后，调度器仅保留分账回退补偿语义。
 * R20-9：补偿任务按「腿」定位，新键 LEG:<legId>，存量裸 splitId 仍兼容。
 */
@ExtendWith(MockitoExtension.class)
class CompensationTaskSchedulerTest {

    @Mock private CompensationTaskMapper taskRepository;
    @Mock private MerchantMapper merchantRepository;
    @Mock private OrderRevenueSplitMapper splitRepository;
    @Mock private OrderSplitReturnLegMapper legRepository;
    @Mock private WeChatProfitSharingService profitSharingService;
    @Mock private ProfitSharingReturnAlertService profitSharingReturnAlertService;
    @Mock private ScheduledTaskService taskService;

    private CompensationTaskScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new CompensationTaskScheduler(taskRepository,
                taskService, splitRepository, merchantRepository, profitSharingService,
                profitSharingReturnAlertService, legRepository, null);
        ReflectionTestUtils.setField(scheduler, "self", scheduler);
        // F5：任务领取/收尾改条件更新；默认放行，具体用例可覆盖为 0 验证「已被别人推进」。
        lenient().when(taskRepository.claimIfPending(anyLong())).thenReturn(1);
        lenient().when(taskRepository.finishIfProcessing(anyLong(), anyString(), anyString(), any()))
                .thenReturn(1);
        lenient().when(taskRepository.rescheduleIfProcessing(anyLong(), any(), anyString())).thenReturn(1);
    }

    @Test
    void profitSharingReturnBackoffSeconds_shouldCapAt900() {
        assertEquals(60L, CompensationTaskScheduler.profitSharingReturnBackoffSeconds(1));
        assertEquals(240L, CompensationTaskScheduler.profitSharingReturnBackoffSeconds(2));
        assertEquals(540L, CompensationTaskScheduler.profitSharingReturnBackoffSeconds(3));
        assertEquals(900L, CompensationTaskScheduler.profitSharingReturnBackoffSeconds(4));
        assertEquals(900L, CompensationTaskScheduler.profitSharingReturnBackoffSeconds(10));
    }

    /** F5：条件领取失败（另一实例已接管/已终结）必须整体放弃，不得复活终态。 */
    @Test
    void processTask_whenAlreadyClaimed_skipsWithoutTouchingLeg() {
        CompensationTask task = pendingReturnTask(11L);
        when(taskRepository.claimIfPending(99L)).thenReturn(0);

        scheduler.processTask(task);

        verify(taskRepository, never()).finishIfProcessing(anyLong(), anyString(), anyString(), any());
        verify(taskRepository, never()).rescheduleIfProcessing(anyLong(), any(), anyString());
    }

    @Test
    void processTask_profitSharingReturn_shouldCompleteWhenReturnConfirmed() {
        CompensationTask task = pendingReturnTask(11L);
        OrderSplitReturnLeg leg = openLeg(11L, "PSR-X");
        when(legRepository.selectById(11L)).thenReturn(leg, confirmedLeg(leg));
        when(splitRepository.selectById("SPLIT-X")).thenReturn(pendingSplit());
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant()));
        when(profitSharingService.refreshPendingReturn(any(), eq(leg))).thenReturn(true);

        scheduler.processTask(task);

        assertEquals("COMPLETED", task.getStatus());
        assertEquals("return confirmed", task.getResult());
        verify(profitSharingService).refreshPendingReturn(any(), eq(leg));
    }

    @Test
    void processTask_profitSharingReturn_shouldFailAfterMaxRetries() {
        CompensationTask task = pendingReturnTask(11L);
        task.setRetryCount(4);
        OrderRevenueSplit split = pendingSplit();
        split.setFailureReason("分账回退未成功需人工处理");
        OrderSplitReturnLeg leg = openLeg(11L, "PSR-X");

        when(legRepository.selectById(11L)).thenReturn(leg);
        when(splitRepository.selectById("SPLIT-X")).thenReturn(split);
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant()));
        when(profitSharingService.refreshPendingReturn(any(), eq(leg))).thenReturn(false);
        when(profitSharingService.retryFailedReturnLegs(anyList(), anyMap())).thenReturn(0);
        when(legRepository.findOpenBySplitId("SPLIT-X")).thenReturn(List.of(leg));

        scheduler.processTask(task);

        assertEquals("FAILED", task.getStatus());
        assertEquals(5, task.getRetryCount());
        assertTrue(task.getResult().contains("max retries exceeded"));
        // R20-9：告警按腿聚合，钉住新重载（旧两参数入口不再从调度器调用）。
        verify(profitSharingReturnAlertService).sendCompensationExhausted(eq(task), eq(split), eq(List.of(leg)));
    }

    @Test
    void processTask_profitSharingReturn_shouldDeferWithBackoff() {
        CompensationTask task = pendingReturnTask(11L);
        OrderRevenueSplit split = pendingSplit();
        split.setFailureReason("分账回退未成功需人工处理");
        OrderSplitReturnLeg leg = openLeg(11L, "PSR-X");

        when(legRepository.selectById(11L)).thenReturn(leg);
        when(splitRepository.selectById("SPLIT-X")).thenReturn(split);
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant()));
        when(profitSharingService.refreshPendingReturn(any(), eq(leg))).thenReturn(false);
        when(profitSharingService.retryFailedReturnLegs(anyList(), anyMap())).thenReturn(0);

        scheduler.processTask(task);

        assertEquals("PENDING", task.getStatus());
        assertEquals(1, task.getRetryCount());
        assertTrue(task.getResult().contains("retry=1/5"));
    }

    /** R20-9 核心：两条腿各有独立任务，处理其中一条不得碰另一条。 */
    @Test
    void processTask_eachLegTask_onlyTouchesItsOwnLeg() {
        CompensationTask task = pendingReturnTask(22L);
        OrderSplitReturnLeg own = openLeg(22L, "PSR-2");
        OrderSplitReturnLeg sibling = openLeg(11L, "PSR-1");
        when(legRepository.selectById(22L)).thenReturn(own, confirmedLeg(own));
        when(splitRepository.selectById("SPLIT-X")).thenReturn(pendingSplit());
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant()));
        when(profitSharingService.refreshPendingReturn(any(), eq(own))).thenReturn(true);

        scheduler.processTask(task);

        verify(profitSharingService).refreshPendingReturn(any(), eq(own));
        verify(profitSharingService, never()).refreshPendingReturn(any(), eq(sibling));
        assertEquals("COMPLETED", task.getStatus());
    }

    /** 存量兼容：txId 还是裸 splitId 时，取该 split 最老一条开放腿跑完即止。 */
    @Test
    void processTask_legacySplitTxId_resolvesOldestOpenLeg() {
        CompensationTask task = pendingReturnTask(11L);
        task.setTxId("SPLIT-X");
        OrderSplitReturnLeg oldest = openLeg(11L, "PSR-1");
        OrderSplitReturnLeg newer = openLeg(22L, "PSR-2");
        when(legRepository.findOpenBySplitId("SPLIT-X")).thenReturn(List.of(oldest, newer));
        when(legRepository.selectById(11L)).thenReturn(oldest, confirmedLeg(oldest));
        when(splitRepository.selectById("SPLIT-X")).thenReturn(pendingSplit());
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant()));
        when(profitSharingService.refreshPendingReturn(any(), eq(oldest))).thenReturn(true);

        scheduler.processTask(task);

        verify(profitSharingService).refreshPendingReturn(any(), eq(oldest));
        verify(profitSharingService, never()).refreshPendingReturn(any(), eq(newer));
        assertEquals("COMPLETED", task.getStatus());
    }

    /** L2-3：未知任务类型防御性终态，不再尝试分布式事务补偿。 */
    @Test
    void processTask_unknownType_shouldFailDefensively() {
        CompensationTask task = pendingReturnTask(11L);
        task.setTaskType("SOME_LEGACY_TYPE");

        scheduler.processTask(task);

        assertEquals("FAILED", task.getStatus());
        assertTrue(task.getResult().contains("unsupported task type"));
    }

    /**
     * P2-93 回归钉：两次微信 HTTP 调用点**必须无活跃事务**。
     *
     * <p>这条比「断言 processTask 上没有 {@code @Transactional}」更强：后者只钉注解，
     * 挡不住「注解没了但外层被别的调用方包进事务」。这里直接在 HTTP 调用点读
     * {@code TransactionSynchronizationManager.isActualTransactionActive()} ——
     * 有人把 {@code @Transactional} 加回 {@code processTask}，或给它套一层事务代理，本条即红。
     *
     * <p>为什么无事务是对的：内层 {@code applyReturnOutcome} 等自带短事务（{@code self.} 自注入），
     * 而领取/收尾/重排三步都是 {@code WHERE status=<快照态>} 的条件 UPDATE，不依赖外层事务。
     */
    @Test
    void processTask_mustNotRunHttpInsideTransaction() {
        CompensationTask task = pendingReturnTask(11L);
        OrderSplitReturnLeg leg = openLeg(11L, "PSR-X");
        // 三次 selectById 都给开放腿 ⇒ 流程会依次走到 refreshPendingReturn 与 retryFailedReturnLegs
        when(legRepository.selectById(11L)).thenReturn(leg, leg, leg);
        when(splitRepository.selectById("SPLIT-X")).thenReturn(pendingSplit());
        when(merchantRepository.findById("M-1")).thenReturn(Optional.of(merchant()));

        when(profitSharingService.refreshPendingReturn(any(), eq(leg))).thenAnswer(inv -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),
                    "refreshPendingReturn（微信查单 HTTP）被包进了 DB 事务 —— P2-93 回归："
                            + "整个处理期会持连接跨 HTTP 超时，且已成功的 applyReturnOutcome 会被回滚");
            return true;
        });
        when(profitSharingService.retryFailedReturnLegs(anyList(), anyMap())).thenAnswer(inv -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),
                    "retryFailedReturnLegs（微信提交回退 HTTP）被包进了 DB 事务 —— P2-93 回归");
            return 0;
        });

        scheduler.processTask(task);

        verify(profitSharingService).refreshPendingReturn(any(), eq(leg));
        verify(profitSharingService).retryFailedReturnLegs(anyList(), anyMap());
    }

    /**
     * P2-93 主判据（静态）：{@code processTask} 上**不得**有 {@code @Transactional}。
     *
     * <p>为什么必须配这条：{@link #processTask_mustNotRunHttpInsideTransaction} 读的是
     * {@code isActualTransactionActive()}，而本测试类直接 {@code new} 调度器、不经 Spring 代理 ——
     * 注解在单测里根本不生效，那条断言恒真。所以「有人把注解加回来」只能靠反射钉住。
     * 两条各管一半：反射钉注解，行为钉「即使有代理也无事务」（后者在集成测试里才真正生效）。
     */
    @Test
    void processTask_mustNotCarryTransactionalAnnotation() throws Exception {
        Method m = CompensationTaskScheduler.class.getMethod("processTask", CompensationTask.class);
        assertNull(m.getAnnotation(Transactional.class),
                "processTask 又带上了 @Transactional —— P2-93 回归：内层那些「短事务」会按 REQUIRED "
                        + "加入外层事务，微信查单/提交回退 HTTP 就被包进 DB 事务（持连接跨 HTTP 超时，"
                        + "且已成功的 applyReturnOutcome 会被回滚）。修法见方法上的 javadoc。");
    }

    private static CompensationTask pendingReturnTask(long legId) {
        CompensationTask task = new CompensationTask();
        task.setTaskId(99L);
        task.setTxId(ProfitSharingReturnLegService.legTxId(legId));
        task.setTaskType(ProfitSharingReturnCompensationService.TASK_TYPE);
        task.setStatus("PENDING");
        task.setRetryCount(0);
        return task;
    }

    private static OrderSplitReturnLeg openLeg(long legId, String outReturnNo) {
        OrderSplitReturnLeg leg = new OrderSplitReturnLeg();
        leg.setLegId(legId);
        leg.setSplitId("SPLIT-X");
        leg.setOutReturnNo(outReturnNo);
        leg.setCents(500L);
        leg.setStatus(ProfitSharingReturnLegService.STATUS_PROCESSING);
        return leg;
    }

    private static OrderSplitReturnLeg confirmedLeg(OrderSplitReturnLeg leg) {
        OrderSplitReturnLeg done = new OrderSplitReturnLeg();
        done.setLegId(leg.getLegId());
        done.setSplitId(leg.getSplitId());
        done.setOutReturnNo(leg.getOutReturnNo());
        done.setCents(leg.getCents());
        done.setStatus(ProfitSharingReturnLegService.STATUS_SUCCESS);
        return done;
    }

    private static OrderRevenueSplit pendingSplit() {
        OrderRevenueSplit split = new OrderRevenueSplit();
        split.setSplitId("SPLIT-X");
        split.setMerchantId("M-1");
        split.setWechatPendingReturnNo("PSR-X");
        split.setWechatPendingReturnCents(500L);
        return split;
    }

    private static Merchant merchant() {
        Merchant merchant = new Merchant();
        merchant.setMerchantId("M-1");
        merchant.setWechatReceiverId("1900000109");
        return merchant;
    }
}

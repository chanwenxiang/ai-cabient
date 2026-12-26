package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateSessionRequest;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.event.DomainEventPublisher;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionServiceRecoveryTest {

    @Mock ShoppingSessionMapper repository;
    @Mock DeviceServiceClient deviceClient;
    @Mock UserValidationService userValidationService;
    @Mock DeviceValidationService deviceValidationService;
    @Mock SettlementService settlementService;
    @Mock CabinetMetrics cabinetMetrics;
    @Mock DomainEventPublisher domainEventPublisher;
    @Mock GravitySettlementHelper gravityHelper;
    @Mock OpsExceptionService opsExceptionService;
    @Mock com.aicabinet.trade.mapper.UserInfoMapper userInfoRepository;
    @Mock com.aicabinet.trade.mapper.CabinetOrderMapper orderRepository;
    @Mock ConsumerPreauthService consumerPreauthService;
    @Mock DistributedLockService distributedLockService;
    @Mock ApiRateLimitService apiRateLimitService;
    @Mock ScheduledTaskService taskService;
    @Mock DisputeService disputeService;
    @Mock com.aicabinet.trade.mapper.PayScoreOrderMapper payScoreOrderMapper;

    private SessionService service;
    private SessionExpireService expireService;

    @BeforeEach
    void setUp() {
        service = new SessionService(repository, deviceClient, userValidationService, deviceValidationService,
                settlementService, cabinetMetrics, domainEventPublisher,
                gravityHelper, null, null, null, null, null, null, userInfoRepository, orderRepository,
                consumerPreauthService, distributedLockService, null, apiRateLimitService, payScoreOrderMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        SessionSettleService settleService = new SessionSettleService(
                repository, settlementService, cabinetMetrics, opsExceptionService, service);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sessionSettleService", settleService);
        expireService = new SessionExpireService(
                repository,
                orderRepository,
                com.aicabinet.trade.config.SessionExpireProperties.defaults(),
                cabinetMetrics,
                opsExceptionService,
                disputeService,
                consumerPreauthService,
                distributedLockService,
                taskService,
                service,
                null);
        // 第10轮批次2：transition 走状态 CAS，默认抢占成功
        org.mockito.Mockito.lenient().when(repository.saveWithStateCas(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(1);
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
    }

    @Test
    void idempotentReplay_returnsExistingSessionWithoutOpeningAgain() {
        ShoppingSession existing = session("S1", 7L, "CAB-001", SessionState.OPENING);
        existing.setIdempotencyKey("open-1");
        when(repository.findByIdempotencyKey("open-1")).thenReturn(Optional.of(existing));

        var result = service.createSession(7L, new CreateSessionRequest("CAB-001", " open-1 "));

        assertEquals("S1", result.sessionId());
        verify(deviceClient, never()).requestOpenDoor(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void idempotentReplay_rejectsDifferentOwnerOrDevice() {
        ShoppingSession existing = session("S1", 8L, "CAB-002", SessionState.OPENING);
        when(repository.findByIdempotencyKey("open-1")).thenReturn(Optional.of(existing));

        CreateSessionRequest request = new CreateSessionRequest("CAB-001", "open-1");
        assertThrows(ResponseStatusException.class, () -> service.createSession(7L, request));
    }

    @Test
    void activeSession_returnsNullWhenUserHasNoOpenFlow() {
        when(repository.findFirstByUserIdAndStateInOrderByCreatedAtDesc(
                org.mockito.ArgumentMatchers.eq(7L), anyCollection())).thenReturn(Optional.empty());

        assertNull(service.getActiveSession(7L));
    }

    @Test
    void cancelOpening_isIdempotent() {
        ShoppingSession existing = session("S1", 7L, "CAB-001", SessionState.CANCELLED);
        when(repository.findByIdForUpdate("S1")).thenReturn(Optional.of(existing));

        assertEquals(SessionState.CANCELLED, service.cancelSession(7L, "S1").state());
        verify(repository, never()).save(existing);
    }

    /** F6：开门期支付分单还没有 orderId，取消必须按 sessionId(out_order_no) 找到它。 */
    @Test
    void cancelOpening_cancelsPayscoreOrderBySessionIdEvenWithoutOrderId() {
        ShoppingSession existing = session("S-PS-CANCEL", 7L, "CAB-001", SessionState.CREATED);
        com.aicabinet.trade.domain.PayScoreOrder po = new com.aicabinet.trade.domain.PayScoreOrder();
        po.setPayscoreOrderId("PS-1");
        po.setOutOrderNo("S-PS-CANCEL");
        po.setOrderState("CREATED");
        when(repository.findByIdForUpdate("S-PS-CANCEL")).thenReturn(Optional.of(existing));
        when(payScoreOrderMapper.findByOutOrderNo("S-PS-CANCEL")).thenReturn(java.util.List.of(po));

        assertEquals(SessionState.CANCELLED,
                service.cancelSession(7L, "S-PS-CANCEL").state());

        assertEquals("CANCELLED", po.getOrderState());
        verify(payScoreOrderMapper).updateById(po);
    }

    /** F5：会话已有 PAID 订单时禁止强杀，否则留下「钱收了、会话取消」的无主单。 */
    @Test
    void forceCancel_withPaidOrder_rejected() {
        ShoppingSession existing = session("S-FORCE", 7L, "CAB-001", SessionState.SHOPPING);
        existing.setOrderId("O-FORCE");
        when(distributedLockService.tryLock(
                SessionService.sessionLifeLockKey("S-FORCE"), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate("S-FORCE")).thenReturn(Optional.of(existing));
        com.aicabinet.trade.domain.CabinetOrder linked = new com.aicabinet.trade.domain.CabinetOrder();
        linked.setStatus("PAID");
        when(orderRepository.selectById("O-FORCE")).thenReturn(linked);

        org.springframework.web.server.ResponseStatusException ex =
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.forceCancelForOperations("S-FORCE", "ops kill"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("请先在订单页"));
        assertEquals(SessionState.SHOPPING, existing.getState());
    }

    @Test
    void recognitionDispute_createsHighPriorityOpsException() {
        ShoppingSession existing = session("S-DISPUTED", 7L, "CAB-001", SessionState.RECOGNIZING);
        when(repository.findById("S-DISPUTED")).thenReturn(Optional.of(existing));
        when(settlementService.settle(existing))
                .thenThrow(new DisputeRequiredException("识别服务暂时不可用，已转人工审核，本次暂未扣款"));

        var result = service.settleAfterClose("S-DISPUTED");

        assertEquals(SessionState.DISPUTED, result.state());
        verify(opsExceptionService).report("RECOGNITION_FAILED", "HIGH",
                new OpsExceptionService.ExceptionReport.ExceptionRefs("CAB-001", "S-DISPUTED", null, 7L),
                "识别结果需人工审核", "识别服务暂时不可用，已转人工审核，本次暂未扣款");
    }

    @Test
    void expireStaleConsumerShopping_disputesAndResolvesDoorOpenAlert() {
        ShoppingSession stale = session("S-OPEN", 7L, "CAB-001", SessionState.SHOPPING);
        stale.setOpenTime(java.time.Instant.now().minus(java.time.Duration.ofMinutes(11)));
        when(taskService.tryBegin("session-door-open-expire", 600)).thenReturn(true);
        when(repository.findByStateAndOpenTimeBefore(
                org.mockito.ArgumentMatchers.eq(SessionState.SHOPPING),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(500)))
                .thenReturn(java.util.List.of(stale));
        when(repository.findByIdForUpdate("S-OPEN")).thenReturn(Optional.of(stale));

        expireService.expireStaleConsumerShoppingSessions();

        // F2 免单旁路修复：开门超时转 DISPUTED 并开超时争议单（对齐识别超时路径），不再直接 CANCELLED
        assertEquals(SessionState.DISPUTED, stale.getState());
        assertEquals("开门超时自动关闭（超过10分钟未关门），已转人工审核", stale.getFailReason());
        verify(consumerPreauthService).releaseIfFrozen(stale);
        verify(disputeService).createTimeoutTicket(org.mockito.ArgumentMatchers.eq(stale),
                org.mockito.ArgumentMatchers.contains("开门超时"));
        verify(repository).saveWithStateCas(stale, SessionState.SHOPPING);
        verify(opsExceptionService).report(
                org.mockito.ArgumentMatchers.eq("DOOR_OPEN_TOO_LONG"),
                org.mockito.ArgumentMatchers.eq("CRITICAL"),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("柜门长时间未关闭"),
                org.mockito.ArgumentMatchers.contains("已自动关闭会话"));
        verify(opsExceptionService).resolveSystem("DOOR_OPEN_TOO_LONG", "S-OPEN",
                "开门超时已自动关闭会话并转人工审核");
        verify(taskService).finish(
                org.mockito.ArgumentMatchers.eq("session-door-open-expire"),
                org.mockito.ArgumentMatchers.eq("SUCCESS"),
                org.mockito.ArgumentMatchers.contains("关闭开门超时购物会话 1"),
                org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void transition_casLostToTerminal_throwsAndRestoresCurrentState() {
        // 迟到识别 vs 清扫竞态：清扫已转 COMPLETED，旧副本 RECOGNIZING->DISPUTED
        // CAS 零行重读后明确冲突，整行不得盖回
        ShoppingSession stale = session("S-CAS", 7L, "CAB-001", SessionState.RECOGNIZING);
        ShoppingSession current = session("S-CAS", 7L, "CAB-001", SessionState.COMPLETED);
        when(repository.saveWithStateCas(stale, SessionState.RECOGNIZING)).thenReturn(0);
        when(repository.findById("S-CAS")).thenReturn(Optional.of(current));

        assertThrows(ResponseStatusException.class,
                () -> service.transition(stale, SessionState.DISPUTED));
        assertEquals(SessionState.COMPLETED, stale.getState());
        verify(domainEventPublisher, never()).publish(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyMap());
    }

    @Test
    void transition_casLostButAlreadyAtTarget_isIdempotent() {
        ShoppingSession stale = session("S-CAS2", 7L, "CAB-001", SessionState.RECOGNIZING);
        ShoppingSession current = session("S-CAS2", 7L, "CAB-001", SessionState.DISPUTED);
        when(repository.saveWithStateCas(stale, SessionState.RECOGNIZING)).thenReturn(0);
        when(repository.findById("S-CAS2")).thenReturn(Optional.of(current));

        service.transition(stale, SessionState.DISPUTED);

        assertEquals(SessionState.DISPUTED, stale.getState());
        verify(domainEventPublisher, never()).publish(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyMap());
    }

    private ShoppingSession session(String id, Long userId, String deviceId, SessionState state) {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId(id);
        session.setUserId(userId);
        session.setDeviceId(deviceId);
        session.setState(state);
        return session;
    }
}

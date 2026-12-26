package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateSessionRequest;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 渠道失败/熔断降级余额冻结；收尾失败补偿标 FAILED。 */
@ExtendWith(MockitoExtension.class)
class SessionOpenChannelDegradeTest {

    @Mock private ShoppingSessionMapper repository;
    @Mock private UserValidationService userValidationService;
    @Mock private DeviceValidationService deviceValidationService;
    @Mock private MerchantOpsPolicyService opsPolicyService;
    @Mock private ConsumerPreauthService consumerPreauthService;
    @Mock private DisplaySnapshotHelper displaySnapshotHelper;
    @Mock private SessionService sessionService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private OpsAlertDispatcher opsAlertDispatcher;
    @Mock private PayScoreService payScoreService;

    private SessionOpenService service;
    private PayChannelCircuitBreaker breaker;

    @BeforeEach
    void setUp() {
        service = new SessionOpenService(repository, userValidationService, deviceValidationService,
                opsPolicyService, consumerPreauthService, displaySnapshotHelper, sessionService,
                distributedLockService, opsAlertDispatcher, payScoreService);
        breaker = new PayChannelCircuitBreaker(1, 60_000L, new AtomicLong(0L)::get);
        service.setPayChannelCircuitBreaker(breaker);
        // L-13：停售闸强注入 + fail-closed，直构单测须显式注入 mock（默认不停售）。
        service.setGlobalSalesStopService(mock(GlobalSalesStopService.class));
        when(repository.findByIdForUpdate(anyString())).thenAnswer(inv -> {
            ShoppingSession s = new ShoppingSession();
            s.setSessionId(inv.getArgument(0));
            s.setDeviceId("CAB-001");
            s.setState(SessionState.CREATED);
            return Optional.of(s);
        });
        when(consumerPreauthService.resolvePreauthCents("CAB-001")).thenReturn(1000);
    }

    @Test
    void channelFailure_degradesToBalanceFreezeAndOpensBreaker() {
        doThrow(new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "微信免密确认失败"))
                .when(payScoreService).openServiceOrderForShopping(any(), anyInt());
        when(payScoreService.hasOpenWechatOrderForSession(anyString())).thenReturn(false);

        service.persistConsumerOpeningSession(7L, new CreateSessionRequest("CAB-001", null, "wechat"));

        verify(consumerPreauthService).freezeForOpen(any(), eq(false));
        assertTrue(breaker.isOpen());

        // 熔断打开后第二次开门不再撞渠道，直接降级余额
        service.persistConsumerOpeningSession(7L, new CreateSessionRequest("CAB-001", null, "wechat"));
        verify(payScoreService, times(1)).openServiceOrderForShopping(any(), anyInt());
        verify(consumerPreauthService, times(2)).freezeForOpen(any(), eq(false));
    }

    @Test
    void finalizeFreezeFailure_compensatesByMarkingSessionFailed() {
        when(payScoreService.hasOpenWechatOrderForSession(anyString())).thenReturn(false);
        doThrow(new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "可用余额不足"))
                .when(consumerPreauthService).freezeForOpen(any(), eq(false));
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);

        assertThrows(ResponseStatusException.class,
                () -> service.persistConsumerOpeningSession(7L,
                        new CreateSessionRequest("CAB-001", null, "wechat")));

        verify(sessionService).transition(any(), eq(SessionState.FAILED));
        verify(consumerPreauthService).releaseIfFrozen(any());
    }
}

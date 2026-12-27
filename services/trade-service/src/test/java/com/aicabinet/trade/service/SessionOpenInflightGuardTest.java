package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreateSessionRequest;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 2026-12-07：**已有进行中会话时禁止再开新门**的守卫用例。
 *
 * <p>背景（用户实测提问「扣完 3 元后返回柜子页再点开门会怎样」）：原来只靠 idempotencyKey 去重，
 * 换 key 再点就会新建第二个会话 ⇒ 双冻结、双结算、库存重复扣。余额不足时被余额闸挡着看不出来，
 * 余额充足时才暴露。守卫窗口 30 分钟，超窗视为卡死会话交给超时收敛。
 */
class SessionOpenInflightGuardTest {

    private SessionOpenService build(ShoppingSessionMapper repo) {
        SessionOpenService svc = new SessionOpenService(repo, mock(UserValidationService.class),
                null, null, null, null, null, null, null, null);
        // L-13：停售闸强注入 + fail-closed，直构单测须显式注入 mock（默认不停售）。
        svc.setGlobalSalesStopService(mock(GlobalSalesStopService.class));
        return svc;
    }

    private ShoppingSession inflight(String deviceId, long minutesAgo) {
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-INFLIGHT");
        s.setDeviceId(deviceId);
        s.setState(SessionState.SHOPPING);
        s.setCreatedAt(Instant.now().minusSeconds(minutesAgo * 60));
        return s;
    }

    @Test
    void sameDevice_otherKey_rejectsWithPreconditionFailed() {
        ShoppingSessionMapper repo = mock(ShoppingSessionMapper.class);
        when(repo.findFirstByUserIdAndStateInOrderByCreatedAtDesc(eq(1L), anyCollection()))
                .thenReturn(Optional.of(inflight("CAB-1", 2)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> build(repo).persistConsumerOpeningSession(1L, new CreateSessionRequest("CAB-1", "k-new")));
        assertEquals(HttpStatus.PRECONDITION_FAILED, ex.getStatusCode());
        assertEquals("您有一笔正在进行的取货，请先关门完成结算后再开门", ex.getReason());
    }

    @Test
    void otherDevice_rejectsWithDistinctMessage() {
        ShoppingSessionMapper repo = mock(ShoppingSessionMapper.class);
        when(repo.findFirstByUserIdAndStateInOrderByCreatedAtDesc(eq(1L), anyCollection()))
                .thenReturn(Optional.of(inflight("CAB-1", 2)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> build(repo).persistConsumerOpeningSession(1L, new CreateSessionRequest("CAB-2", "k-new")));
        assertEquals(HttpStatus.PRECONDITION_FAILED, ex.getStatusCode());
        assertEquals("您有一笔正在进行的取货（其他柜机），请先完成该笔后再开新柜", ex.getReason());
    }

    @Test
    void createdState_otherDevice_rejectsAndGuardStatesIncludeCreated() {
        // CREATED 是落库后转 OPENING 前的窗口态：守卫不含它时同用户可在此窗口再开第二柜
        ShoppingSessionMapper repo = mock(ShoppingSessionMapper.class);
        ShoppingSession created = inflight("CAB-1", 1);
        created.setState(SessionState.CREATED);
        org.mockito.ArgumentCaptor<java.util.Collection> statesCaptor =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        when(repo.findFirstByUserIdAndStateInOrderByCreatedAtDesc(eq(1L), statesCaptor.capture()))
                .thenReturn(Optional.of(created));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> build(repo).persistConsumerOpeningSession(1L, new CreateSessionRequest("CAB-2", "k-new")));
        assertEquals(HttpStatus.PRECONDITION_FAILED, ex.getStatusCode());
        assertEquals(true, statesCaptor.getValue().contains(SessionState.CREATED));
        assertEquals(true, statesCaptor.getValue().contains(SessionState.OPENING));
        assertEquals(true, statesCaptor.getValue().contains(SessionState.SHOPPING));
    }

    @Test
    void staleInflight_beyondWindow_isNotBlocked() {
        // 超窗（>30 分钟）视为卡死会话：不该无限拦住用户，交给超时收敛任务。
        ShoppingSessionMapper repo = mock(ShoppingSessionMapper.class);
        when(repo.findFirstByUserIdAndStateInOrderByCreatedAtDesc(eq(1L), anyCollection()))
                .thenReturn(Optional.of(inflight("CAB-1", 45)));

        // 守卫放行后继续往下走，会因为依赖为 null 抛 NPE/其它异常 —— 只要不是那条 412 就算放行
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> build(repo).persistConsumerOpeningSession(1L, new CreateSessionRequest("CAB-1", "k-new")));
        String msg = String.valueOf(ex.getMessage());
        assertEquals(false, msg.contains("进行中的取货"));
    }
}

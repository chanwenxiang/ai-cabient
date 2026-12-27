package com.aicabinet.trade.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.service.ExternalNotificationDispatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

@ExtendWith(MockitoExtension.class)
class NotificationDispatchListenerIdempotencyTest {

    private static final String PAYLOAD = "{\"templateCode\":\"order_paid\",\"userId\":100,"
            + "\"title\":\"订单支付成功\",\"body\":\"已支付 12 元\",\"bizType\":\"ORDER\",\"bizId\":\"O1\"}";

    @Mock private ExternalNotificationDispatcher dispatcher;
    @Mock private RedissonClient redisson;
    @Mock private RScript script;

    private NotificationDispatchListener listener;

    @BeforeEach
    void setUp() {
        // WA-021：注入 no-op 睡眠，BUSY 有界等待在单测中不真实 sleep。
        listener = new NotificationDispatchListener(dispatcher, new ObjectMapper(), redisson, millis -> { });
        when(redisson.getScript(StringCodec.INSTANCE)).thenReturn(script);
    }

    private void scriptReturns(Long... results) {
        when(script.eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.INTEGER),
                anyList(), any(Object[].class))).thenReturn(results[0],
                        (Long[]) Arrays.copyOfRange(results, 1, results.length));
    }

    @Test
    void onMessage_firstDelivery_dispatchesAndMarksDone() {
        scriptReturns(1L, 1L);

        listener.onMessage(PAYLOAD);

        verify(dispatcher).dispatch(any(NotificationDispatchMessage.class));
        ArgumentCaptor<String> lua = ArgumentCaptor.forClass(String.class);
        verify(script, times(2)).eval(eq(RScript.Mode.READ_WRITE), lua.capture(),
                eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class));
        assertTrue(lua.getAllValues().get(0).contains("|PROCESSING"));
        assertTrue(lua.getAllValues().get(1).contains("|DONE"));
    }

    @Test
    void onMessage_donePayload_skipsDispatch() {
        scriptReturns(0L);

        listener.onMessage(PAYLOAD);

        verify(dispatcher, never()).dispatch(any());
    }

    @Test
    void onMessage_processingPayload_boundedWaitThenThrows() {
        // WA-021：首次 BUSY 后有界等待重查 30 次（每次新 owner），仍 BUSY 才抛错（1 次首 claim + 30 次重 claim）。
        scriptReturns(2L);

        assertThatThrownBy(() -> listener.onMessage(PAYLOAD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("still processing");

        verify(script, times(1 + NotificationDispatchListener.BUSY_MAX_WAIT_ATTEMPTS)).eval(
                eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.INTEGER),
                anyList(), any(Object[].class));
        verify(dispatcher, never()).dispatch(any());
    }

    @Test
    void onMessage_busyThenDone_skipsDispatch() {
        // WA-021：等待期间槽位变 DONE → 按重复消息跳过。
        scriptReturns(2L, 0L);

        listener.onMessage(PAYLOAD);

        verify(dispatcher, never()).dispatch(any());
    }

    @Test
    void onMessage_busyThenAcquired_dispatchesWithNewOwnerAndMarksDone() {
        // WA-021：等待期间接管成功 → 用新 owner 继续正常处理并 markDone。
        scriptReturns(2L, 1L, 1L);

        listener.onMessage(PAYLOAD);

        verify(dispatcher).dispatch(any(NotificationDispatchMessage.class));
        ArgumentCaptor<String> lua = ArgumentCaptor.forClass(String.class);
        verify(script, times(3)).eval(eq(RScript.Mode.READ_WRITE), lua.capture(),
                eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class));
        assertTrue(lua.getAllValues().get(1).contains("|PROCESSING"));
        assertTrue(lua.getAllValues().get(2).contains("|DONE"));
    }

    @Test
    void onMessage_busyWaitReclaimError_keepsWaitingUntilTimeout() {
        // WA-021：首次 claim 命中 BUSY（2）后，等待期间 Redis 抖动按仍 BUSY 继续等，超时后保持原抛错语义。
        when(script.eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.INTEGER),
                anyList(), any(Object[].class))).thenReturn(2L)
                .thenThrow(new RuntimeException("redis flaky"));

        assertThatThrownBy(() -> listener.onMessage(PAYLOAD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("still processing");

        verify(dispatcher, never()).dispatch(any());
    }

    @Test
    void onMessage_dispatchFails_releasesOwnedSlotAndRethrows() {
        scriptReturns(1L, 0L);
        org.mockito.Mockito.doThrow(new RuntimeException("sms gateway down"))
                .when(dispatcher).dispatch(any(NotificationDispatchMessage.class));

        assertThatThrownBy(() -> listener.onMessage(PAYLOAD))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("sms gateway down");

        ArgumentCaptor<String> lua = ArgumentCaptor.forClass(String.class);
        verify(script, times(2)).eval(eq(RScript.Mode.READ_WRITE), lua.capture(),
                eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class));
        assertTrue(lua.getAllValues().get(1).contains("DEL"));
    }

    @Test
    void onMessage_unparseablePayload_releasesOwnedSlotAndRethrows() {
        scriptReturns(1L, 0L);

        assertThatThrownBy(() -> listener.onMessage("{not-json"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("notification dispatch failed");

        ArgumentCaptor<String> lua = ArgumentCaptor.forClass(String.class);
        verify(script, times(2)).eval(eq(RScript.Mode.READ_WRITE), lua.capture(),
                eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class));
        assertTrue(lua.getAllValues().get(1).contains("DEL"));
    }

    @Test
    void onMessage_releaseFailure_doesNotMaskOriginalDispatchFailure() {
        org.mockito.Mockito.doThrow(new RuntimeException("sms gateway down"))
                .when(dispatcher).dispatch(any(NotificationDispatchMessage.class));
        when(script.eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.INTEGER),
                anyList(), any(Object[].class))).thenReturn(1L).thenThrow(new RuntimeException("redis down"));

        assertThatThrownBy(() -> listener.onMessage(PAYLOAD))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("sms gateway down");
    }

    @Test
    void onMessage_markDoneFailure_releasesAndRethrows() {
        scriptReturns(1L, 0L, 0L);

        assertThatThrownBy(() -> listener.onMessage(PAYLOAD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lost dedupe ownership");

        verify(dispatcher).dispatch(any(NotificationDispatchMessage.class));
        verify(script, times(3)).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class));
    }

    @Test
    void onMessage_claimFailure_doesNotDispatch() {
        when(script.eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.INTEGER),
                anyList(), any(Object[].class))).thenThrow(new RuntimeException("redis down"));

        assertThatThrownBy(() -> listener.onMessage(PAYLOAD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("claim failed");

        verify(dispatcher, never()).dispatch(any());
    }

    @Test
    void onMessage_externalClaimBusy_releasesSlotRethrowsWithoutMarkDone() {
        // WA-024：声明锁被并发发送方持有（dispatch 抛 NotifyClaimBusyException）⇒
        // 不 markDone（不会有 |DONE 槽），release 本实例去重槽后原样上抛让 Kafka 重投。
        scriptReturns(1L, 0L);
        org.mockito.Mockito.doThrow(new NotifyClaimBusyException(
                "external notification claim busy channel=SMS clientMsgId=CM-1"))
                .when(dispatcher).dispatch(any(NotificationDispatchMessage.class));

        assertThatThrownBy(() -> listener.onMessage(PAYLOAD))
                .isInstanceOf(NotifyClaimBusyException.class)
                .hasMessageContaining("claim busy");

        ArgumentCaptor<String> lua = ArgumentCaptor.forClass(String.class);
        verify(script, times(2)).eval(eq(RScript.Mode.READ_WRITE), lua.capture(),
                eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class));
        assertTrue(lua.getAllValues().get(0).contains("|PROCESSING"));
        assertTrue(lua.getAllValues().get(1).contains("DEL"));
        // markDone 的 LUA 特征是「SET ... '|DONE', 'PX'」；只有 claim（ACQUIRED）+ release（DEL）两次
        // eval ⇒ markDone 未调用（claim lua 里的 '|DONE' 是比较字面量，不算命中）。
        for (String evaluated : lua.getAllValues()) {
            assertTrue(!evaluated.contains("|DONE', 'PX'"), "claim busy 绝不 markDone");
        }
        verify(dispatcher).dispatch(any(NotificationDispatchMessage.class));
    }

    @Test
    void onMessage_externalClaimBusy_afterHolderDone_redeliverySkipsAsDuplicate() {
        // WA-024：持锁方随后发送成功（槽位 |DONE）→ Kafka 重投的下一条消息 claim=DONE 按重复跳过，
        // 不再 dispatch（防重发）；若持锁方发送失败释放了槽位，重投会 claim=ACQUIRED 正常补发——
        // 两条路径由同一 claim 语义收敛，这里钉死 DONE 分支。
        scriptReturns(0L);

        listener.onMessage(PAYLOAD);

        verify(dispatcher, never()).dispatch(any());
        ArgumentCaptor<String> lua = ArgumentCaptor.forClass(String.class);
        verify(script, times(1)).eval(eq(RScript.Mode.READ_WRITE), lua.capture(),
                eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class));
        assertTrue(lua.getAllValues().get(0).contains("|PROCESSING"));
    }

    @Test
    void onMessage_sameBizDifferentBody_usesSameSemanticDedupeKey() {
        // 消息重复修复（lane D）：去重键是语义幂等键而非整包哈希——同一订单同一模板
        // 正文渲染不同（金额/文案变化）仍是同一逻辑消息，第二次 claim=DONE 跳过不重发。
        scriptReturns(1L, 1L, 0L);
        String reRendered = "{\"templateCode\":\"order_paid\",\"userId\":100,"
                + "\"title\":\"订单支付成功\",\"body\":\"已支付 12.00 元（重渲染）\","
                + "\"bizType\":\"ORDER\",\"bizId\":\"O1\"}";

        listener.onMessage(PAYLOAD);
        listener.onMessage(reRendered);

        verify(dispatcher, times(1)).dispatch(any(NotificationDispatchMessage.class));
        @SuppressWarnings({"unchecked", "rawtypes"})
        ArgumentCaptor<java.util.List> keys = ArgumentCaptor.forClass(java.util.List.class);
        verify(script, times(3)).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                eq(RScript.ReturnType.INTEGER), keys.capture(), any(Object[].class));
        assertTrue(keys.getAllValues().get(0).equals(keys.getAllValues().get(2)),
                "两次 claim 必须用同一语义去重键: " + keys.getAllValues());
    }
}

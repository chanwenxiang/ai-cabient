package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.OpsMonitoringProperties;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpsExceptionScannerServiceTest {
    @Test
    void scanReportsStuckSettlementSession() {
        ShoppingSessionMapper sessions = mock(ShoppingSessionMapper.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S1"); session.setDeviceId("D1"); session.setUserId(1L);
        session.setState(SessionState.SETTLING);
        setUpdatedAt(session, Instant.now().minusSeconds(600));
        when(sessions.findByStateAndOpenTimeBefore(any(), any(), anyInt())).thenReturn(List.of());
        when(sessions.findByStateAndUpdatedAtBefore(any(), any(), anyInt())).thenAnswer(invocation ->
                invocation.getArgument(0) == SessionState.SETTLING ? List.of(session) : List.of());
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(anyString(), anyLong())).thenReturn(true);
        SystemConfigService cfg = mock(SystemConfigService.class);
        when(cfg.getInt(anyString(), anyInt())).thenAnswer(i -> i.getArgument(1));
        PayScoreOrderMapper payScores = mock(PayScoreOrderMapper.class);
        when(payScores.findByOrderStates(anyCollection(), anyInt())).thenReturn(List.of());
        var scanner = new OpsExceptionScannerService(sessions, payScores, exceptions,
                new OpsMonitoringProperties(true, 10, 3, 3), tasks, cfg);

        scanner.scan();

        verify(exceptions).report(eq("SETTLEMENT_STUCK"), eq("CRITICAL"),
                eq(new OpsExceptionService.ExceptionReport.ExceptionRefs("D1", "S1", null, 1L)),
                eq("订单结算滞留"), contains("超过 3 分钟"));
    }

    private static void setUpdatedAt(ShoppingSession session, Instant value) {
        try {
            var field = ShoppingSession.class.getDeclaredField("updatedAt");
            field.setAccessible(true); field.set(session, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** 批次B：CANCEL_FAILED / REFUND_REQUIRED 支付分单必须落运营异常卡（此前只留状态+日志）。 */
    @Test
    void scanReportsPayScoreCancelFailedAndRefundRequired() {
        ShoppingSessionMapper sessions = mock(ShoppingSessionMapper.class);
        when(sessions.findByStateAndOpenTimeBefore(any(), any(), anyInt())).thenReturn(List.of());
        when(sessions.findByStateAndUpdatedAtBefore(any(), any(), anyInt())).thenReturn(List.of());
        PayScoreOrder cancelFailed = new PayScoreOrder();
        cancelFailed.setPayscoreOrderId("PS1"); cancelFailed.setOutOrderNo("S9");
        cancelFailed.setUserId(7L); cancelFailed.setOrderState("CANCEL_FAILED");
        cancelFailed.setTotalAmountCents(1200);
        PayScoreOrder refundRequired = new PayScoreOrder();
        refundRequired.setPayscoreOrderId("PS2"); refundRequired.setOrderId("O9");
        refundRequired.setUserId(8L); refundRequired.setOrderState("REFUND_REQUIRED");
        refundRequired.setTotalAmountCents(3400);
        PayScoreOrderMapper payScores = mock(PayScoreOrderMapper.class);
        when(payScores.findByOrderStates(anyCollection(), anyInt()))
                .thenReturn(List.of(cancelFailed, refundRequired));
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(anyString(), anyLong())).thenReturn(true);
        SystemConfigService cfg = mock(SystemConfigService.class);
        when(cfg.getInt(anyString(), anyInt())).thenAnswer(i -> i.getArgument(1));
        var scanner = new OpsExceptionScannerService(sessions, payScores, exceptions,
                new OpsMonitoringProperties(true, 10, 3, 3), tasks, cfg);

        scanner.scan();

        verify(exceptions).report(eq("PAYSCORE_CANCEL_FAILED"), eq("HIGH"),
                eq(new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, 7L)),
                eq("PS1"), eq("支付分订单渠道取消失败待人工处置"), contains("amountCents=1200"));
        verify(exceptions).report(eq("PAYSCORE_REFUND_REQUIRED"), eq("CRITICAL"),
                eq(new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, 8L)),
                eq("PS2"), eq("支付分已扣款待渠道退款"), contains("amountCents=3400"));
    }

    /**
     * P3-72（2026-12-05）：开关关闭不是「执行成功」——原实现落到 finally 的 finish(SUCCESS)
     * 假绿且推进 last_run_at（看护永不告警）。必须记 SKIPPED（调度台渲染 warning 色）。
     */
    @Test
    void scanDisabledRecordsSkippedNotSuccess() {
        ShoppingSessionMapper sessions = mock(ShoppingSessionMapper.class);
        OpsExceptionService exceptions = mock(OpsExceptionService.class);
        ScheduledTaskService tasks = mock(ScheduledTaskService.class);
        when(tasks.tryBegin(anyString(), anyLong())).thenReturn(true);
        SystemConfigService cfg = mock(SystemConfigService.class);
        PayScoreOrderMapper payScores = mock(PayScoreOrderMapper.class);
        var scanner = new OpsExceptionScannerService(sessions, payScores, exceptions,
                new OpsMonitoringProperties(false, 10, 3, 3), tasks, cfg);

        scanner.scan();

        verify(tasks).finish(eq("ops-exception-scanner"),
                eq(ScheduledTaskService.RESULT_SKIPPED), contains("ops-monitoring.enabled=false"), anyLong());
        verify(tasks, never()).finish(anyString(), eq(ScheduledTaskService.RESULT_SUCCESS), anyString(), anyLong());
        verifyNoInteractions(sessions, exceptions);
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.OpsMonitoringProperties;
import com.aicabinet.trade.domain.ShoppingSession;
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
        var scanner = new OpsExceptionScannerService(sessions, exceptions,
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
        var scanner = new OpsExceptionScannerService(sessions, exceptions,
                new OpsMonitoringProperties(false, 10, 3, 3), tasks, cfg);

        scanner.scan();

        verify(tasks).finish(eq("ops-exception-scanner"),
                eq(ScheduledTaskService.RESULT_SKIPPED), contains("ops-monitoring.enabled=false"), anyLong());
        verify(tasks, never()).finish(anyString(), eq(ScheduledTaskService.RESULT_SUCCESS), anyString(), anyLong());
        verifyNoInteractions(sessions, exceptions);
    }
}

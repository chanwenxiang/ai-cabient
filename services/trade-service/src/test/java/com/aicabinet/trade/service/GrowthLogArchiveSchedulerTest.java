package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GrowthLogArchiveSchedulerTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final ScheduledTaskService tasks = mock(ScheduledTaskService.class);
    private final GrowthLogArchiveScheduler scheduler = new GrowthLogArchiveScheduler(jdbc, config, tasks);

    @Test
    void archivesOnlyNotificationAndTemperatureTablesNeverMemberPointsLog() {
        when(tasks.tryBegin("growth-log-archive", 600)).thenReturn(true);
        when(config.getInt("ops.log_retention.notify_months", 6)).thenReturn(6);
        when(config.getInt("ops.log_retention.temperature_days", 90)).thenReturn(90);
        when(config.getInt("ops.log_retention.sms_code_days", 30)).thenReturn(30);
        doAnswer(inv -> {
            String sql = inv.getArgument(0);
            return sql.contains("notification_log") ? 7 : 5;
        }).when(jdbc).update(anyString(), any(Object[].class));

        scheduler.archive();

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(3)).update(sqlCaptor.capture(), any(Object[].class));
        List<String> sqls = sqlCaptor.getAllValues();
        assertTrue(sqls.stream().anyMatch(s -> s.contains("DELETE FROM notification_log")));
        assertTrue(sqls.stream().anyMatch(s -> s.contains("DELETE FROM device_temperature_reading")));
        assertTrue(sqls.stream().anyMatch(s -> s.contains("DELETE FROM sms_verification_code")));
        for (String sql : sqls) {
            assertTrue(!sql.contains("member_points_log"), "积分流水与余额对账依赖，严禁 DELETE");
            assertTrue(sql.contains("LIMIT"), "必须 LIMIT 分批删除，禁止长事务全表删");
        }
        verify(tasks).finish(eq("growth-log-archive"), eq("SUCCESS"), contains("归档删除 17 条"), anyLong());
    }

    @Test
    void zeroRetentionWindowDisablesDeleteWithoutTouchingJdbc() {
        when(tasks.tryBegin("growth-log-archive", 600)).thenReturn(true);
        when(config.getInt("ops.log_retention.notify_months", 6)).thenReturn(0);
        when(config.getInt("ops.log_retention.temperature_days", 90)).thenReturn(0);
        when(config.getInt("ops.log_retention.sms_code_days", 30)).thenReturn(0);

        scheduler.archive();

        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(tasks).finish(eq("growth-log-archive"), eq("SUCCESS"), anyString(), anyLong());
    }

    @Test
    void jdbcFailurePerTableIsolatedRecordsFailedWithoutRethrowing() {
        // 第19轮接缝复核：B 面逐表隔离后单表抛错被 deleteTableQuietly 吞为失败计数，
        // archive() 不再向上抛（其余表照常清理）；任务结果记 FAILED 且摘要带失败表数。
        // 原断言（抛错 + finish 摘要=deadlock）是隔离前语义，与现实现矛盾必红。
        when(tasks.tryBegin("growth-log-archive", 600)).thenReturn(true);
        when(config.getInt(anyString(), anyInt())).thenReturn(6);
        doAnswer(inv -> { throw new IllegalStateException("deadlock"); })
                .when(jdbc).update(anyString(), any(Object[].class));

        scheduler.archive();

        // 三张表各自尝试（逐表隔离：一表失败不阻断其余表）
        verify(jdbc, org.mockito.Mockito.times(3)).update(anyString(), any(Object[].class));
        verify(tasks).finish(eq("growth-log-archive"), eq("FAILED"), contains("失败 3 张表"), anyLong());
        verify(tasks, never()).finish(eq("growth-log-archive"), eq("SUCCESS"), anyString(), anyLong());
    }
}

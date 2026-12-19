package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ReplenishmentStaffRowDto;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReplenishmentStaffReportServiceTest {

    @Mock private ReplenishmentTaskMapper taskRepository;
    @Mock private UserInfoMapper userInfoRepository;

    private static ReplenishmentTask task(Long assignee, String status, Instant createdAt,
                                          Instant checkInAt, Instant completedAt) {
        ReplenishmentTask t = new ReplenishmentTask();
        t.setAssigneeUserId(assignee);
        t.setStatus(status);
        t.setCreatedAt(createdAt);
        t.setCheckInAt(checkInAt);
        t.setCompletedAt(completedAt);
        return t;
    }

    @Test
    void report_shouldAggregateCompletionRateAndAvgDuration() {
        ReplenishmentStaffReportService service =
                new ReplenishmentStaffReportService(taskRepository, userInfoRepository);
        Instant now = Instant.now();
        Instant checkIn = now.minus(40, ChronoUnit.MINUTES);
        Instant completed = now.minus(10, ChronoUnit.MINUTES);

        when(taskRepository.findByCreatedAtAfter(any())).thenReturn(List.of(
                task(7L, "COMPLETED", now.minus(2, ChronoUnit.HOURS), checkIn, completed),
                task(7L, "COMPLETED", now.minus(1, ChronoUnit.HOURS), checkIn.minus(5, ChronoUnit.MINUTES), completed.minus(5, ChronoUnit.MINUTES)),
                task(7L, "PENDING", now, null, null),
                task(8L, "PENDING", now, null, null)
        ));
        when(taskRepository.findByCompletedAtAfter(any())).thenReturn(List.of());

        List<ReplenishmentStaffRowDto> rows = service.report(30);

        assertEquals(2, rows.size());
        ReplenishmentStaffRowDto staff7 = rows.stream()
                .filter(r -> r.userId() == 7L).findFirst().orElseThrow();
        assertEquals(3, staff7.totalTasks());
        assertEquals(2, staff7.completedTasks());
        assertEquals(1, staff7.openTasks());
        assertEquals(2.0 / 3.0, staff7.completionRate(), 0.001);
        assertEquals(30.0, staff7.avgDurationMinutes(), 0.001); // (40-10 + 40-10) / 2 = 30
        ReplenishmentStaffRowDto staff8 = rows.stream()
                .filter(r -> r.userId() == 8L).findFirst().orElseThrow();
        assertEquals(0.0, staff8.completionRate(), 0.001);
        assertNull(staff8.avgDurationMinutes());
    }

    /** 窗口下限由 7 天放宽到 1 天：选「今天」时窗口必须按 1 天计算，而不是被 clamp 回 7 天。 */
    @Test
    void report_shouldHonorSingleDayWindow() {
        ReplenishmentStaffReportService service =
                new ReplenishmentStaffReportService(taskRepository, userInfoRepository);
        when(taskRepository.findByCreatedAtAfter(any())).thenReturn(List.of(
                task(9L, "PENDING", Instant.now(), null, null)
        ));
        when(taskRepository.findByCompletedAtAfter(any())).thenReturn(List.of());

        List<ReplenishmentStaffRowDto> rows = service.report(1);

        ReplenishmentStaffRowDto staff9 = rows.stream()
                .filter(r -> r.userId() == 9L).findFirst().orElseThrow();
        assertEquals(1.0, staff9.avgDailyTasks(), 0.001);
    }

    /**
     * MA-658：历史自助补货任务（如任务 1119）assignee_user_id 为空，但 notes 带发起人；
     * 报表须按 operation 兜底归属，否则真机补货在补货员效率报表不可见。
     */
    @Test
    void report_resolvesSelfInitiatedLegacyTaskFromNotes() {
        ReplenishmentStaffReportService service =
                new ReplenishmentStaffReportService(taskRepository, userInfoRepository);
        Instant now = Instant.now();
        ReplenishmentTask legacy = task(null, "COMPLETED", now.minus(10, ChronoUnit.MINUTES),
                null, now.minus(5, ChronoUnit.MINUTES));
        legacy.setNotes("self-initiated by user 100000007");
        when(taskRepository.findByCreatedAtAfter(any())).thenReturn(List.of(legacy));
        when(taskRepository.findByCompletedAtAfter(any())).thenReturn(List.of());

        List<ReplenishmentStaffRowDto> rows = service.report(30);

        assertEquals(1, rows.size());
        assertEquals(100000007L, rows.get(0).userId());
        assertEquals(1L, rows.get(0).totalTasks());
        assertEquals(1L, rows.get(0).completedTasks());
    }

    @Test
    void report_resolvesSelfInitiatedNotesWithExtraWhitespace() {
        ReplenishmentStaffReportService service =
                new ReplenishmentStaffReportService(taskRepository, userInfoRepository);
        Instant now = Instant.now();
        ReplenishmentTask legacy = task(null, "PENDING", now.minus(10, ChronoUnit.MINUTES), null, null);
        // 与理货台账同一口径：trim 后允许 userId 前有多个空白
        legacy.setNotes("  self-initiated by user   100000007  ");
        when(taskRepository.findByCreatedAtAfter(any())).thenReturn(List.of(legacy));
        when(taskRepository.findByCompletedAtAfter(any())).thenReturn(List.of());

        List<ReplenishmentStaffRowDto> rows = service.report(30);

        assertEquals(1, rows.size());
        assertEquals(100000007L, rows.get(0).userId());
    }
}

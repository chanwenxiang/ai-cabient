package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Announcement;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第五轮路A 全局停售：默认关放行、开启 503 带错误码、开启生成公告草稿+审计。 */
@ExtendWith(MockitoExtension.class)
class GlobalSalesStopServiceTest {

    @Mock private SystemConfigService systemConfigService;
    @Mock private AnnouncementService announcementService;
    @Mock private AdminAuditService auditService;

    private GlobalSalesStopService service;

    @BeforeEach
    void setUp() {
        service = new GlobalSalesStopService(systemConfigService, announcementService, auditService);
    }

    @Test
    void stoppedOff_allowsSales() {
        when(systemConfigService.getBoolean(SystemConfigService.SALES_GLOBAL_STOP, false))
                .thenReturn(false);
        service.assertSalesAllowed();
    }

    @Test
    void stoppedOn_rejects503WithCodeAndReason() {
        when(systemConfigService.getBoolean(SystemConfigService.SALES_GLOBAL_STOP, false))
                .thenReturn(true);
        when(systemConfigService.getValue(SystemConfigService.SALES_GLOBAL_STOP_REASON, ""))
                .thenReturn("系统维护");
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.assertSalesAllowed());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatusCode());
        assertTrue(e.getReason().contains("SALES_GLOBAL_STOP"));
        assertTrue(e.getReason().contains("系统维护"));
    }

    @Test
    void onEnabled_createsUrgentDraftAndAudit() {
        when(systemConfigService.getValue(SystemConfigService.SALES_GLOBAL_STOP_REASON, ""))
                .thenReturn("系统维护");
        Announcement draft = new Announcement();
        draft.setAnnounceId(42L);
        when(announcementService.create(any(), any(), eq("ALL"), eq("URGENT"), eq(7L)))
                .thenReturn(draft);

        service.onStopEnabled(7L);

        verify(announcementService).create(any(), any(), eq("ALL"), eq("URGENT"), eq(7L));
        verify(auditService).appendLog(eq(7L), eq(GlobalSalesStopService.AUDIT_ACTION_ENABLED),
                eq("SALES_GLOBAL_STOP"), eq(SystemConfigService.SALES_GLOBAL_STOP), any());
    }

    @Test
    void onEnabled_draftFailureStillAudits() {
        when(systemConfigService.getValue(SystemConfigService.SALES_GLOBAL_STOP_REASON, ""))
                .thenReturn("");
        when(announcementService.create(any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("db down"));

        service.onStopEnabled(7L);

        verify(auditService).appendLog(eq(7L), eq(GlobalSalesStopService.AUDIT_ACTION_ENABLED),
                any(), any(), any());
    }

    /** L-13：停售闸未注入时启动断言必须抛错（fail-closed），注入后放行。 */
    @Test
    void unwiredSessionOpenService_failsClosedAtStartupAssertion() {
        SessionOpenService open = new SessionOpenService(
                null, null, null, null, null, null, null, null, null, null);
        assertThrows(IllegalStateException.class, open::assertGlobalSalesStopWired);
        open.setGlobalSalesStopService(service);
        open.assertGlobalSalesStopWired();
    }

    @Test
    void onDisabled_auditsWithoutDraft() {
        service.onStopDisabled(7L);
        verify(announcementService, never()).create(any(), any(), any(), any(), any());
        verify(auditService).appendLog(eq(7L), eq(GlobalSalesStopService.AUDIT_ACTION_DISABLED),
                any(), any(), any());
    }
}

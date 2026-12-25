package com.aicabinet.trade.api;

import com.aicabinet.common.dto.DriftMonitorReportDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.BatchRefundService;
import com.aicabinet.trade.service.DriftMonitorService;
import com.aicabinet.trade.service.MerchantScopeService;
import com.aicabinet.trade.support.ApiMessages;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 漂移报表 scope 负向：report(days, null) 是全量口径，requireDeviceFilter 空参放行
 * 不能直接套用——非全局运营空参必须 403（此前不带 deviceId 即可看全部柜机）。
 */
@ExtendWith(MockitoExtension.class)
class AdminDriftMonitorControllerTest {

    private static final long OPERATOR_ID = 42L;

    @Mock private DriftMonitorService driftMonitorService;
    @Mock private BatchRefundService batchRefundService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private AdminAuditService auditService;
    @Mock private HttpServletRequest request;

    private AdminDriftMonitorController controller;

    @BeforeEach
    void setUp() {
        controller = new AdminDriftMonitorController(
                driftMonitorService, batchRefundService, merchantScopeService, auditService);
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(OPERATOR_ID);
    }

    @Test
    void driftReport_nonGlobalWithoutDeviceId_forbiddenAndNeverQueriesFullReport() {
        when(merchantScopeService.isGlobalScope(OPERATOR_ID)).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.driftReport(request, 7, null));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals(ApiMessages.PERMISSION_DENIED, ex.getReason());
        verify(driftMonitorService, never()).report(anyInt(), any());
    }

    @Test
    void driftReport_nonGlobalWithBlankDeviceId_forbidden() {
        when(merchantScopeService.isGlobalScope(OPERATOR_ID)).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.driftReport(request, 7, "  "));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(driftMonitorService, never()).report(anyInt(), any());
    }

    @Test
    void driftReport_globalWithoutDeviceId_fullReportAllowed() {
        when(merchantScopeService.isGlobalScope(OPERATOR_ID)).thenReturn(true);
        DriftMonitorReportDto report = new DriftMonitorReportDto(7, null, null, java.util.List.of(), java.util.List.of());
        when(driftMonitorService.report(7, null)).thenReturn(report);

        assertEquals(report, controller.driftReport(request, 7, null).data());
        verify(driftMonitorService).report(7, null);
    }

    @Test
    void driftReport_scopedWithDeviceId_passesScopeGate() {
        DriftMonitorReportDto report = new DriftMonitorReportDto(7, null, null, java.util.List.of(), java.util.List.of());
        when(driftMonitorService.report(7, "CAB-001")).thenReturn(report);

        assertEquals(report, controller.driftReport(request, 7, "CAB-001").data());
        verify(merchantScopeService).requireDeviceFilter(OPERATOR_ID, "CAB-001");
        verify(driftMonitorService).report(7, "CAB-001");
    }

    @Test
    void driftReport_scopedWithOutOfScopeDeviceId_forbiddenAndNeverQueriesReport() {
        // 指名越界柜机：requireDeviceFilter 抛 403 后不得再查报表（防先查后拦/吞异常放行）。
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED))
                .when(merchantScopeService).requireDeviceFilter(OPERATOR_ID, "CAB-OTHER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.driftReport(request, 7, "CAB-OTHER"));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals(ApiMessages.PERMISSION_DENIED, ex.getReason());
        verify(driftMonitorService, never()).report(anyInt(), any());
    }
}

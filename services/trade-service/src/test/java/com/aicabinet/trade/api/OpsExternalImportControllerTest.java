package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.ExternalChannelImportService;
import com.aicabinet.trade.service.OpsWarehouseAdminService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA-640（2026-12-12）：外部导入流水列表必须过仓范围闸。
 *
 * <p>原先 {@code flows} 只按 warehouseId 过滤、不下传 operatorId ⇒ 域受限账号不传仓号
 * 就能看全平台渠道流水（check-scope-gate-coverage 扫出）。
 */
@ExtendWith(MockitoExtension.class)
class OpsExternalImportControllerTest {

    @Mock ExternalChannelImportService importService;
    @Mock AdminAuditService auditService;
    @Mock OpsWarehouseAdminService warehouseAdminService;
    @Mock HttpServletRequest request;

    private OpsExternalImportController controller;

    @BeforeEach
    void setUp() {
        controller = new OpsExternalImportController(importService, auditService, warehouseAdminService);
    }

    @Test
    void flows_scopedOperatorWithoutWarehouseId_pushesDownScope() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(warehouseAdminService.pushdownWarehouseIds(9L)).thenReturn(Set.of("WH-MINE"));

        controller.flows("2026-11", null, null, request);

        verify(importService).listFlowsInScope("2026-11", Set.of("WH-MINE"), null);
        verify(importService, never()).listFlows(any(), any(), any());
    }

    @Test
    void flows_scopedOperatorNamedWarehouse_checksScope() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(warehouseAdminService.pushdownWarehouseIds(9L)).thenReturn(Set.of("WH-MINE"));

        controller.flows(null, "WH-MINE", "IN", request);

        verify(warehouseAdminService).requireWarehouseInScope(9L, "WH-MINE");
        verify(importService).listFlows(null, "WH-MINE", "IN");
    }

    @Test
    void flows_scopedOperatorOutOfScopeWarehouse_isRejected() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(warehouseAdminService.pushdownWarehouseIds(9L)).thenReturn(Set.of("WH-MINE"));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(warehouseAdminService).requireWarehouseInScope(9L, "WH-OTHER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.flows(null, "WH-OTHER", null, request));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(importService, never()).listFlows(any(), any(), any());
        verify(importService, never()).listFlowsInScope(any(), any(), any());
    }

    @Test
    void flows_globalOperator_keepsUnfiltered() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(1L);
        when(warehouseAdminService.pushdownWarehouseIds(1L)).thenReturn(null);

        controller.flows("2026-11", null, null, request);

        verify(importService).listFlows("2026-11", null, null);
        verify(importService, never()).listFlowsInScope(any(), any(), any());
    }
}

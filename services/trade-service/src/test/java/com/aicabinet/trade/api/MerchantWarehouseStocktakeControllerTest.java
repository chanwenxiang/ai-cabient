package com.aicabinet.trade.api;

import com.aicabinet.common.dto.StocktakeLineDto;
import com.aicabinet.common.dto.WarehouseBinDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.FileAttachmentService;
import com.aicabinet.trade.service.ProcurementService;
import com.aicabinet.trade.service.WarehouseStocktakeService;
import com.aicabinet.trade.support.MerchantPortalGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 商户盘盈加行端点：权限双检 + 分仓归属 fail-closed + 审计留痕。 */
@ExtendWith(MockitoExtension.class)
class MerchantWarehouseStocktakeControllerTest {

    @Mock private WarehouseStocktakeService stocktakeService;
    @Mock private ProcurementService procurementService;
    @Mock private FileAttachmentService fileAttachmentService;
    @Mock private MerchantPortalGuard portalGuard;
    @Mock private AdminAuditService auditService;
    @Mock private HttpServletRequest request;

    private MerchantWarehouseStocktakeController controller;

    @BeforeEach
    void setUp() {
        controller = new MerchantWarehouseStocktakeController(stocktakeService, procurementService,
                fileAttachmentService, portalGuard, auditService);
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(7L);
    }

    @Test
    void addSurplusLine_requiresMerchantRequestPermissionAndDelegatesWithAudit() throws Exception {
        Method method = MerchantWarehouseStocktakeController.class.getMethod(
                "addSurplusLine", HttpServletRequest.class, Long.class,
                WarehouseStocktakeService.SurplusLineRequest.class);
        assertEquals("merchant:replenishment:request",
                method.getAnnotation(RequiresPermissions.class).value()[0]);
        assertEquals("/{stocktakeId}/surplus-lines",
                method.getAnnotation(PostMapping.class).value()[0]);

        var body = new WarehouseStocktakeService.SurplusLineRequest("SKU-1", "B1", 5L, 3,
                null, java.time.LocalDate.now().plusDays(10), "MISENTRY_GAIN", null);
        StocktakeLineDto dto = new StocktakeLineDto(21L, 9L, 5L, "A-01", "SKU-1", "测试",
                "B1", null, body.expiryDate(), 0, 3, 3, "DIFF", null, "MISENTRY_GAIN", null);
        when(stocktakeService.addSurplusLine(eq(7L), eq(9L), any())).thenReturn(dto);

        var response = controller.addSurplusLine(request, 9L, body);

        assertEquals(0, response.code());
        verify(portalGuard).requireAccess(7L);
        verify(stocktakeService).requireManagedWarehouseId(7L, 9L);
        verify(stocktakeService).addSurplusLine(7L, 9L, body);
        verify(auditService).appendLog(eq(7L), eq("MERCHANT_STOCKTAKE_SURPLUS_LINE_ADD"),
                eq("WAREHOUSE_STOCKTAKE"), eq("9"), eq("行=21"));
    }

    @Test
    void addSurplusLine_otherWarehouseOwnership_deniedBeforeWrite() {
        when(stocktakeService.requireManagedWarehouseId(7L, 9L))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "非本人负责分仓"));

        assertThrows(ResponseStatusException.class, () -> controller.addSurplusLine(request, 9L,
                new WarehouseStocktakeService.SurplusLineRequest("SKU-1", "B1", 5L, 3,
                        null, java.time.LocalDate.now().plusDays(10), "MISENTRY_GAIN", null)));

        verify(stocktakeService, never()).addSurplusLine(any(), any(), any());
        verify(auditService, never()).appendLog(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void surplusBins_requiresViewPermissionAndReturnsManagedBins() throws Exception {
        Method method = MerchantWarehouseStocktakeController.class.getMethod(
                "surplusBins", HttpServletRequest.class, Long.class);
        assertEquals("merchant:replenishment:view",
                method.getAnnotation(RequiresPermissions.class).value()[0]);
        when(stocktakeService.listActiveBins(7L, 9L))
                .thenReturn(List.of(new WarehouseBinDto(5L, "WH-001", "测试仓", "A-01", "一号位",
                        "ACTIVE", null)));

        var response = controller.surplusBins(request, 9L);

        assertEquals(1, response.data().size());
        verify(portalGuard).requireAccess(7L);
    }
}

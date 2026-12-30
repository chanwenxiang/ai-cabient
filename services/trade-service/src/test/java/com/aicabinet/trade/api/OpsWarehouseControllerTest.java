package com.aicabinet.trade.api;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.ReplenishmentTask;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.WarehouseDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.OpsCsvExportService;
import com.aicabinet.trade.service.OpsWarehouseAdminService;
import com.aicabinet.trade.service.WarehouseBinService;
import com.aicabinet.trade.service.WarehouseStocktakeService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * G6 / 路由契约：warehouse 域抽出后 URL/权限不变；出库 ship 仍走 Facade。
 */
@ExtendWith(MockitoExtension.class)
class OpsWarehouseControllerTest {
    static {
        // M01 门禁修复引入 LambdaUpdateWrapper：纯 Mockito 环境需手动注册 TableInfo 缓存
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ReplenishmentTask.class);
    }


    @Mock WarehouseStocktakeService warehouseStocktakeService;
    @Mock WarehouseBinService warehouseBinService;
    @Mock OpsCsvExportService csvExportService;
    @Mock OpsWarehouseAdminService warehouseAdminService;
    @Mock com.aicabinet.trade.service.WarehouseMonthlyCloseSheetService monthlyCloseSheetService;
    @Mock com.aicabinet.trade.service.AdminAuditService auditService;
    @Mock HttpServletRequest request;

    private OpsWarehouseController controller;

    @BeforeEach
    void setUp() {
        controller = new OpsWarehouseController(
                warehouseStocktakeService, warehouseBinService, csvExportService, warehouseAdminService,
                monthlyCloseSheetService, auditService);
    }

    @Test
    void classKeepsSameAdminBasePath() {
        RequestMapping mapping = OpsWarehouseController.class.getAnnotation(RequestMapping.class);
        assertNotNull(mapping);
        assertEquals("/api/v2/ops/admin", mapping.value()[0]);
        assertNotNull(OpsWarehouseController.class.getAnnotation(RestController.class));
    }

    @Test
    void warehouses_keepsOrPermissionAndDelegatesToFacade() throws Exception {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        Method method = OpsWarehouseController.class.getMethod(
                "warehouses", HttpServletRequest.class, String.class, int.class, int.class);
        RequiresPermissions perm = method.getAnnotation(RequiresPermissions.class);
        assertEquals(RequiresPermissions.Logical.OR, perm.logical());
        assertTrue(List.of(perm.value()).contains("ops:warehouse:list"));
        assertEquals("/warehouse/list", method.getAnnotation(GetMapping.class).value()[0]);

        when(warehouseAdminService.listWarehousesPage(9L, null, 0, 20)).thenReturn(new PageResult<>(List.of(), 0, 20, 0));
        ApiResponse<PageResult<WarehouseDto>> response = controller.warehouses(request, null, 0, 20);
        assertEquals(0, response.code());
        verify(warehouseAdminService).listWarehousesPage(9L, null, 0, 20);
    }

    @Test
    void stocktakes_delegatesToStocktakeService() throws Exception {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        Method method = OpsWarehouseController.class.getMethod(
                "stocktakes", HttpServletRequest.class, String.class, String.class, String.class, int.class, int.class);
        assertEquals("ops:warehouse:list", method.getAnnotation(RequiresPermissions.class).value()[0]);
        assertEquals("/warehouse/stocktakes", method.getAnnotation(GetMapping.class).value()[0]);

        when(warehouseStocktakeService.listPage(9L, null, null, null, 0, 20))
                .thenReturn(new PageResult<>(List.of(), 0, 20, 0));
        assertEquals(0, controller.stocktakes(request, null, null, null, 0, 20).code());
        verify(warehouseStocktakeService).listPage(9L, null, null, null, 0, 20);
    }

    @Test
    void shipOutbound_keepsAdminOrchestration() throws Exception {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        Method method = OpsWarehouseController.class.getMethod(
                "shipOutbound", HttpServletRequest.class, Long.class);
        assertEquals("/warehouse/outbounds/{outboundId}/ship",
                method.getAnnotation(PostMapping.class).value()[0]);
        when(warehouseAdminService.shipWarehouseOutbound(9L, 55L)).thenReturn(null);
        assertEquals(0, controller.shipOutbound(request, 55L).code());
        verify(warehouseAdminService).shipWarehouseOutbound(9L, 55L);
    }

    @Test
    void commercialController_noLongerOwnsWarehouseList() {
        for (Method method : OpsCommercialController.class.getDeclaredMethods()) {
            GetMapping get = method.getAnnotation(GetMapping.class);
            if (get == null) {
                continue;
            }
            for (String path : get.value()) {
                assertTrue(!path.startsWith("/warehouse/"),
                        () -> "warehouse path still on OpsCommercialController: " + path);
            }
        }
    }

    // ── 月结单范围闸（审计 2026-12 §11 权限缺陷 #1）──────────────────────────
    // 月结单端点直连 WarehouseMonthlyCloseSheetService，此前不判仓库范围。
    // 这里用**真** OpsWarehouseAdminService + mock MerchantScopeService，
    // 钉「先按 closeId 取归属仓 → 过范围闸 → 才落业务」。

    @Test
    void closeSheetDetail_deniesScopedOperatorOnOtherWarehouse() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(monthlyCloseSheetService.sheetWarehouseId(11L)).thenReturn("WH-OTHER");
        var scope = mock(com.aicabinet.trade.service.MerchantScopeService.class);
        when(scope.isGlobalScope(9L)).thenReturn(false);
        when(scope.allowedDevices(9L)).thenReturn(devicesOf("WH-MINE"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controllerWithScope(scope).closeSheetDetail(request, 11L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(monthlyCloseSheetService, never()).getSheet(any());
    }

    @Test
    void closeSheetDetail_allowsGlobalOperator() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(monthlyCloseSheetService.sheetWarehouseId(11L)).thenReturn("WH-OTHER");
        when(monthlyCloseSheetService.getSheet(11L)).thenReturn(null);
        var scope = mock(com.aicabinet.trade.service.MerchantScopeService.class);
        when(scope.isGlobalScope(9L)).thenReturn(true);

        assertEquals(0, controllerWithScope(scope).closeSheetDetail(request, 11L).code());
        verify(monthlyCloseSheetService).getSheet(11L);
    }

    @Test
    void approveCloseSheet_deniesScopedOperatorOnOtherWarehouse() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(monthlyCloseSheetService.sheetWarehouseId(11L)).thenReturn("WH-OTHER");
        var scope = mock(com.aicabinet.trade.service.MerchantScopeService.class);
        when(scope.isGlobalScope(9L)).thenReturn(false);
        when(scope.allowedDevices(9L)).thenReturn(devicesOf("WH-MINE"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controllerWithScope(scope).approveCloseSheet(request, 11L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(monthlyCloseSheetService, never()).approve(any(), any());
    }

    @Test
    void closeSheets_scopedOperatorWithoutWarehouseId_pushesDownScope() {
        // 2026-12-12 改判：范围账号的「全部仓库」= 我管的全部仓库（范围下推），不再是 403。
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(monthlyCloseSheetService.listSheetsInScope(any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageResult<>(List.of(), 0, 20, 0));
        var scope = mock(com.aicabinet.trade.service.MerchantScopeService.class);
        when(scope.isGlobalScope(9L)).thenReturn(false);
        when(scope.allowedDevices(9L)).thenReturn(devicesOf("WH-MINE"));

        assertEquals(0, controllerWithScope(scope).closeSheets(request, null, null, null, 0, 20).code());
        verify(monthlyCloseSheetService).listSheetsInScope(java.util.Set.of("WH-MINE"), null, null, 0, 20);
        verify(monthlyCloseSheetService, never()).listSheets(any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void closeSheets_deniesScopedOperatorOnOutOfScopeWarehouse() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        var scope = mock(com.aicabinet.trade.service.MerchantScopeService.class);
        when(scope.isGlobalScope(9L)).thenReturn(false);
        when(scope.allowedDevices(9L)).thenReturn(devicesOf("WH-MINE"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controllerWithScope(scope).closeSheets(request, "WH-OTHER", null, null, 0, 20));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(monthlyCloseSheetService, never()).listSheets(any(), any(), any(), anyInt(), anyInt());
        verify(monthlyCloseSheetService, never()).listSheetsInScope(any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void closeSheets_allowsInScopeWarehouse() {
        when(request.getAttribute(AuthInterceptor.ATTR_USER_ID)).thenReturn(9L);
        when(monthlyCloseSheetService.listSheets("WH-MINE", null, null, 0, 20))
                .thenReturn(new PageResult<>(List.of(), 0, 20, 0));
        var scope = mock(com.aicabinet.trade.service.MerchantScopeService.class);
        when(scope.isGlobalScope(9L)).thenReturn(false);
        when(scope.allowedDevices(9L)).thenReturn(devicesOf("WH-MINE"));

        assertEquals(0, controllerWithScope(scope).closeSheets(request, "WH-MINE", null, null, 0, 20).code());
        verify(monthlyCloseSheetService).listSheets("WH-MINE", null, null, 0, 20);
    }

    private OpsWarehouseController controllerWithScope(com.aicabinet.trade.service.MerchantScopeService scope) {
        return new OpsWarehouseController(
                warehouseStocktakeService, warehouseBinService, csvExportService,
                new OpsWarehouseAdminService(
                        mock(com.aicabinet.trade.service.PermissionService.class),
                        mock(com.aicabinet.trade.service.WarehouseService.class),
                        mock(com.aicabinet.trade.service.ReplenishmentService.class),
                        mock(com.aicabinet.trade.service.InTransitService.class),
                        mock(com.aicabinet.trade.service.WarehouseMonthlyCloseService.class),
                        scope,
                        mock(com.aicabinet.trade.service.WarehouseInboundApprovalService.class)),
                monthlyCloseSheetService, auditService);
    }

    private List<DeviceInfo> devicesOf(String... warehouses) {
        return java.util.Arrays.stream(warehouses)
                .map(w -> {
                    DeviceInfo d = new DeviceInfo();
                    d.setHomeWarehouseId(w);
                    return d;
                })
                .toList();
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.RiskEvent;
import com.aicabinet.trade.mapper.RiskEventMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 审计 2026-12 §11（权限缺陷 #4）：风控 CSV 导出此前只查 {@code ops:risk:export}——
 * 单独授导出码（没有列表码）的角色可绕过 {@code ops:risk:list} / {@code ops:risk:blacklist}
 * 导出全平台数据（导出是列表的超集：不翻页、不计数、直接落盘）。
 */
@ExtendWith(MockitoExtension.class)
class OpsCsvExportServiceTest {

    private static final long OPERATOR = 100000003L;

    @Mock private PermissionService permissionService;
    @Mock private RiskEventMapper riskEventRepository;
    @Mock private UserBlacklistMapper blacklistRepository;
    @Mock private ReplenishmentService replenishmentService;
    @Mock private MerchantReplenishmentService merchantReplenishmentService;
    @Mock private WarehouseService warehouseService;
    @Mock private ProcurementService procurementService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private OpsWarehouseAdminService warehouseAdminService;

    private OpsCsvExportService service;

    @BeforeEach
    void setUp() {
        service = new OpsCsvExportService(permissionService, riskEventRepository, blacklistRepository,
                replenishmentService, merchantReplenishmentService, warehouseService, procurementService,
                merchantScopeService, warehouseAdminService);
    }

    @Test
    @DisplayName("风控事件导出：只有导出码、没有 ops:risk:list ⇒ 403，且一条事件都不读")
    void exportRiskEventsCsv_deniesWhenListPermissionMissing() {
        // lenient：服务先查导出码（未打桩、默认放行）再查列表码，严格桩会因首个调用参数不同而报 PotentialStubbingProblem。
        lenient().doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(permissionService).requirePermission(OPERATOR, "ops:risk:list");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportRiskEventsCsv(OPERATOR));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(riskEventRepository);
    }

    @Test
    @DisplayName("风控事件导出：导出码 + 列表码齐备 ⇒ 照常导出")
    void exportRiskEventsCsv_allowsWhenBothPermissionsHeld() {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, null)).thenReturn(List.of("DEV-1"));
        when(riskEventRepository.findAllByOrderByCreatedAtDesc(any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<RiskEvent>(List.of()));

        assertTrue(service.exportRiskEventsCsv(OPERATOR).length > 0);
        verify(permissionService).requirePermission(OPERATOR, "ops:risk:export");
        verify(permissionService).requirePermission(OPERATOR, "ops:risk:list");
    }

    @Test
    @DisplayName("黑名单导出：只有导出码、没有 ops:risk:blacklist ⇒ 403，且不读黑名单")
    void exportBlacklistCsv_deniesWhenBlacklistPermissionMissing() {
        lenient().doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(permissionService).requirePermission(OPERATOR, "ops:risk:blacklist");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportBlacklistCsv(OPERATOR));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(blacklistRepository);
    }

    @Test
    @DisplayName("黑名单导出：导出码 + 列表码齐备 ⇒ 照常导出")
    void exportBlacklistCsv_allowsWhenBothPermissionsHeld() {
        // 安全路2：黑名单导出改分页封顶查询（原 findAll 无上限）。
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.aicabinet.trade.domain.UserBlacklist> page =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, OpsCsvExportService.EXPORT_MAX_ROWS);
        page.setRecords(List.of());
        when(blacklistRepository.searchPage(0, OpsCsvExportService.EXPORT_MAX_ROWS)).thenReturn(page);    

        assertTrue(service.exportBlacklistCsv(OPERATOR).length > 0);
        verify(permissionService).requirePermission(OPERATOR, "ops:risk:export");
        verify(permissionService).requirePermission(OPERATOR, "ops:risk:blacklist");
    }

    // ── 仓域导出：范围判据必须与列表同源（OpsWarehouseAdminService），不得直读 WarehouseService ──

    @Test
    @DisplayName("仓档案导出：必须走范围下推的 listWarehouses，不得直读 warehouseService")
    void exportWarehousesCsv_routesThroughScopedAdminService() {
        when(warehouseAdminService.listWarehouses(OPERATOR)).thenReturn(List.of());

        assertTrue(service.exportWarehouseCsv(OPERATOR, "warehouses", null, null).length > 0);

        verify(warehouseAdminService).listWarehouses(OPERATOR);
        verifyNoInteractions(warehouseService);
    }

    @Test
    @DisplayName("库存导出：必须走范围闸后的 warehouseInventory，不得直读 warehouseService")
    void exportInventoryCsv_routesThroughScopedAdminService() {
        when(warehouseAdminService.warehouseInventory(OPERATOR, "WH-1")).thenReturn(List.of());

        assertTrue(service.exportWarehouseCsv(OPERATOR, "inventory", "WH-1", null).length > 0);

        verify(warehouseAdminService).warehouseInventory(OPERATOR, "WH-1");
        verifyNoInteractions(warehouseService);
    }

    @Test
    @DisplayName("库存流水导出：必须走范围闸后的 warehouseMovements，不得直读 warehouseService")
    void exportMovementsCsv_routesThroughScopedAdminService() {
        when(warehouseAdminService.warehouseMovements(OPERATOR, "WH-1")).thenReturn(List.of());

        assertTrue(service.exportWarehouseCsv(OPERATOR, "movements", "WH-1", null).length > 0);

        verify(warehouseAdminService).warehouseMovements(OPERATOR, "WH-1");
        verifyNoInteractions(warehouseService);
    }

    @Test
    @DisplayName("出库单导出：范围外仓 ⇒ 403，且一条出库单都不读")
    void exportOutboundsCsv_outOfScopeWarehouse_isRejected() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(warehouseAdminService).requireWarehouseInScope(OPERATOR, "WH-OTHER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportWarehouseCsv(OPERATOR, "outbounds", "WH-OTHER", null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(warehouseService);
    }

    @Test
    @DisplayName("出库单导出：空白仓号（原先会被后端兜底成默认仓）同样必须 403")
    void exportOutboundsCsv_blankWarehouseId_isRejected() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(warehouseAdminService).requireWarehouseInScope(OPERATOR, "");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportWarehouseCsv(OPERATOR, "outbounds", "", null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(warehouseService);
    }

    // ── 安全路2：补货/仓库导出双码（导出码 + 列表码）──

    @Test
    @DisplayName("补货路线导出：只有导出码、没有 ops:replenishment:list ⇒ 403")
    void exportReplenishmentRoutesCsv_deniesWhenListPermissionMissing() {
        lenient().doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(permissionService).requirePermission(OPERATOR, "ops:replenishment:list");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportReplenishmentRoutesCsv(OPERATOR));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(replenishmentService);
    }

    @Test
    @DisplayName("仓库导出：只有导出码、没有 ops:warehouse:list ⇒ 403")
    void exportWarehouseCsv_deniesWhenListPermissionMissing() {
        lenient().doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限"))
                .when(permissionService).requirePermission(OPERATOR, "ops:warehouse:list");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.exportWarehouseCsv(OPERATOR, "warehouses", null, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(warehouseAdminService);
    }
}

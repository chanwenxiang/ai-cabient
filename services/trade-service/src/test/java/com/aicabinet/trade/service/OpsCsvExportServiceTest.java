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

    private OpsCsvExportService service;

    @BeforeEach
    void setUp() {
        service = new OpsCsvExportService(permissionService, riskEventRepository, blacklistRepository,
                replenishmentService, merchantReplenishmentService, warehouseService, procurementService,
                merchantScopeService);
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
        when(blacklistRepository.findAll()).thenReturn(List.of());

        assertTrue(service.exportBlacklistCsv(OPERATOR).length > 0);
        verify(permissionService).requirePermission(OPERATOR, "ops:risk:export");
        verify(permissionService).requirePermission(OPERATOR, "ops:risk:blacklist");
    }
}

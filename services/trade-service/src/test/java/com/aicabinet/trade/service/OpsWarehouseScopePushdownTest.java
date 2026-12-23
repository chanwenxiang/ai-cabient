package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.WarehouseDto;
import com.aicabinet.common.dto.WarehouseOutboundDto;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.support.ApiMessages;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 审计 2026-12 §11 P2 #8：仓库域此前只有权限判定（ops:warehouse:list/edit），
 * 无商户/仓库数据范围下推——有仓库权限的非 admin 账号能读/动**全平台所有仓**。
 *
 * <p>范式照抄 {@link OpsReplenishmentScopePushdownTest}（C43/C44）：钉「传给下层 /
 * 放行前用的是什么范围」，而不是只钉「没抛异常」——把范围解析改回 null 或原始字符串都会红。
 * 判据与实现一致：仓库范围 = 账号可见设备（商户范围 ∩ 货柜范围）名下 device_info.home_warehouse_id 集合。
 */
@ExtendWith(MockitoExtension.class)
class OpsWarehouseScopePushdownTest {

    private static final long OPERATOR = 100000003L;

    @Mock private PermissionService permissionService;
    @Mock private WarehouseService warehouseService;
    @Mock private ReplenishmentService replenishmentService;
    @Mock private InTransitService inTransitService;
    @Mock private WarehouseMonthlyCloseService monthlyCloseService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private WarehouseInboundApprovalService warehouseInboundApprovalService;

    private OpsWarehouseAdminService service;

    @BeforeEach
    void setUp() {
        service = new OpsWarehouseAdminService(permissionService, warehouseService,
                replenishmentService, inTransitService, monthlyCloseService, merchantScopeService,
                warehouseInboundApprovalService);
    }

    private void scopedTo(String... warehouses) {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedDevices(OPERATOR)).thenReturn(devicesOf(warehouses));
    }

    @Test
    @DisplayName("指名仓读库存：范围外仓号 403，且不触发任何取数（不泄露这仓有没有货）")
    void warehouseInventoryPage_deniesOutOfScopeWarehouseBeforeQuery() {
        scopedTo("WH-MINE");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.warehouseInventoryPage(OPERATOR, "WH-OTHER", null, 0, 20));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertEquals(ApiMessages.PERMISSION_DENIED, ex.getReason());
        verifyNoInteractions(warehouseService);
    }

    @Test
    @DisplayName("指名仓读库存：范围内仓号放行，仓号原样下传")
    void warehouseInventoryPage_allowsInScopeWarehouse() {
        scopedTo("WH-MINE");
        when(warehouseService.listInventoryPage("WH-MINE", null, 0, 20))
                .thenReturn(new PageResult<>(List.of(), 0, 20, 0));

        service.warehouseInventoryPage(OPERATOR, "WH-MINE", null, 0, 20);

        verify(warehouseService).listInventoryPage("WH-MINE", null, 0, 20);
    }

    @Test
    @DisplayName("全局 admin 账号：null=不限，空白仓号保持旧行为（默认仓回退不受影响）")
    void globalScopeKeepsUnlimitedBehavior() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(true);
        when(warehouseService.listInventoryPage(null, null, 0, 20))
                .thenReturn(new PageResult<>(List.of(), 0, 20, 0));

        service.warehouseInventoryPage(OPERATOR, null, null, 0, 20);

        verify(warehouseService).listInventoryPage(null, null, 0, 20);
        verify(merchantScopeService, never()).allowedDevices(any());
    }

    @Test
    @DisplayName("仓库列表：范围账号只看到数据范围内的仓（内存过滤后 total 为过滤后真值）")
    void listWarehousesPage_filtersToScopedWarehouses() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedDevices(OPERATOR)).thenReturn(devicesOf("WH-MINE", "WH-ALSO"));
        // 2026-12-06：范围下推改为 Mapper 层 IN —— 断言仓号集合真的传进了分页查询
        when(warehouseService.listWarehousesPage(eq(null), eq(0), eq(20),
                argThat(c -> c != null && c.size() == 2 && c.containsAll(java.util.List.of("WH-MINE", "WH-ALSO"))))).thenReturn(new PageResult<>(
                List.of(wh("WH-MINE"), wh("WH-ALSO")), 0, 20, 2));

        PageResult<WarehouseDto> page = service.listWarehousesPage(OPERATOR, null, 0, 20);

        assertEquals(2, page.total(), "total 必须是过滤后的仓数，不是全平台仓数");
        assertEquals(List.of("WH-MINE", "WH-ALSO"),
                page.items().stream().map(WarehouseDto::warehouseId).toList());
    }

    @Test
    @DisplayName("零范围账号：仓库列表直接空页（deny-by-default，不是全量）")
    void listWarehousesPage_emptyScopeReturnsEmptyPage() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedDevices(OPERATOR)).thenReturn(List.of());
        when(warehouseService.listWarehousesPage(any(), anyInt(), anyInt(), argThat(java.util.Collection::isEmpty)))
                .thenReturn(new PageResult<>(List.of(), 0, 20, 0));

        PageResult<WarehouseDto> page = service.listWarehousesPage(OPERATOR, null, 0, 20);

        assertEquals(0, page.total());
        assertEquals(0, page.items().size());
    }

    @Test
    @DisplayName("出库单按单号写（拣货）：单据归属仓在范围外 403，一次拣货都不发生")
    void pickWarehouseOutbound_deniesOutboundOfOutOfScopeWarehouse() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedDevices(OPERATOR)).thenReturn(devicesOf("WH-MINE"));
        when(warehouseService.getOutbound(11L)).thenReturn(outbound(11L, "WH-OTHER"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.pickWarehouseOutbound(OPERATOR, 11L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(warehouseService, never()).markPicked(any());
        verifyNoInteractions(replenishmentService);
    }

    @Test
    @DisplayName("出库单按单号写（发运）：范围内放行，补货行生成链路不变")
    void shipWarehouseOutbound_allowsInScopeOutbound() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedDevices(OPERATOR)).thenReturn(devicesOf("WH-MINE"));
        when(warehouseService.getOutbound(11L)).thenReturn(outbound(11L, "WH-MINE"));
        when(warehouseService.shipOutbound(OPERATOR, 11L)).thenReturn(outbound(11L, "WH-MINE"));

        service.shipWarehouseOutbound(OPERATOR, 11L);

        verify(warehouseService).shipOutbound(OPERATOR, 11L);
        verify(replenishmentService).generateLinesFromOutbound(11L);
    }

    @Test
    @DisplayName("滞留出库单清理：跨仓全局动作，范围账号直接 403")
    void cleanupStaleWarehouseOutbounds_deniesScopedAccount() {
        when(merchantScopeService.isGlobalScope(OPERATOR)).thenReturn(false);
        when(merchantScopeService.allowedDevices(OPERATOR)).thenReturn(devicesOf("WH-MINE"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cleanupStaleWarehouseOutbounds(OPERATOR));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(warehouseService, never()).cleanupStaleOutbounds(any());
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

    private WarehouseDto wh(String id) {
        return new WarehouseDto(id, "仓-" + id, null, "ACTIVE", null, null, List.of());
    }

    private WarehouseOutboundDto outbound(Long id, String warehouseId) {
        return new WarehouseOutboundDto(id, warehouseId, null, "DRAFT", null, null, null, null, List.of());
    }
}

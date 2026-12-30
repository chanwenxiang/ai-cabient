package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ReplenishmentFulfillmentTaskDto;
import com.aicabinet.common.dto.ReplenishmentRouteDto;
import com.aicabinet.trade.support.ApiMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * R23X C43：补货三个列表（路线 / 履约任务 / 到期下架）+ 库存台账必须把**账号设备范围下推**，
 * 而不是把 {@code operatorId} 收下再丢掉。
 *
 * <p>为什么必须钉「下推的参数长什么样」而不只钉「没抛异常」：修复前的形态是
 * {@code listRoutesPage(deviceId, page, size)}——签名里根本没有范围位，任何断言都会绿。
 * 现在钉的是「传给下层的是 pushdownDeviceIds 的返回值」，所以把范围解析改成 {@code null}
 * 或改成原始 deviceId 字符串都会红。
 */
@ExtendWith(MockitoExtension.class)
class OpsReplenishmentScopePushdownTest {

    private static final long OPERATOR = 100000003L;

    @Mock private PermissionService permissionService;
    @Mock private ReplenishmentService replenishmentService;
    @Mock private InventoryOpsService inventoryOpsService;
    @Mock private DeviceSlotService deviceSlotService;
    @Mock private MerchantReplenishmentService merchantReplenishmentService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private InventoryAdjustmentService inventoryAdjustmentService;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private com.aicabinet.trade.mapper.DeviceSkuInventoryMapper inventoryRepository;

    private OpsReplenishmentAdminService service;

    @BeforeEach
    void setUp() {
        service = new OpsReplenishmentAdminService(permissionService, replenishmentService,
                inventoryOpsService, deviceSlotService, merchantReplenishmentService, merchantScopeService,
                inventoryAdjustmentService, inventoryLotService, inventoryRepository);
    }

    @Test
    @DisplayName("路线分页：范围集合原样下推，不退回单值 deviceId")
    void listRoutesPage_pushesDownScopeSet() {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, "DEV-1")).thenReturn(List.of("DEV-1"));
        when(replenishmentService.listRoutesPage(List.of("DEV-1"), null, 0, 20))
                .thenReturn(new PageResult<ReplenishmentRouteDto>(List.of(), 0, 20, 0));

        service.listRoutesPage(OPERATOR, "DEV-1", 0, 20);

        verify(replenishmentService).listRoutesPage(List.of("DEV-1"), null, 0, 20);
    }

    @Test
    @DisplayName("履约任务分页：不传柜号时下推的是「我的可见柜机」集合（不是 null=全平台）")
    void listFulfillmentTasksPage_pushesDownAllowedDevices() {
        Set<String> allowed = Set.of("DEV-A", "DEV-B");
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, null)).thenReturn(allowed);
        when(replenishmentService.listFulfillmentTasksPage(allowed, "OPEN", "柜", false, 0, 20))
                .thenReturn(new PageResult<ReplenishmentFulfillmentTaskDto>(List.of(), 0, 20, 0));

        service.listFulfillmentTasksPage(OPERATOR, null, "OPEN", "柜", false, 0, 20);

        verify(replenishmentService).listFulfillmentTasksPage(allowed, "OPEN", "柜", false, 0, 20);
    }

    @Test
    @DisplayName("到期下架分页：越权柜号 403 且不触发任何取数（不泄露「这柜有没有告警」）")
    void listExpiryAlertsPage_deniesOutOfScopeDeviceBeforeQuery() {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, "DEV-OTHER"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.listExpiryAlertsPage(OPERATOR, "DEV-OTHER", 0, 20));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(replenishmentService);
    }

    @Test
    @DisplayName("库存台账：全局账号（null=不限）保持不限，别把 null 当成「无可见柜机」返回空")
    void listInventory_keepsNullForGlobalScope() {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, null)).thenReturn(null);
        when(replenishmentService.listInventory(null, true)).thenReturn(List.of());

        service.listInventory(OPERATOR, null, true);

        verify(replenishmentService).listInventory(null, true);
    }

    @Test
    @DisplayName("履约任务分页：范围为空 ⇒ 空集下推（不是空指针，也不是全量）")
    void listFulfillmentTasksPage_emptyScopePushesEmptySet() {
        when(merchantScopeService.pushdownDeviceIds(OPERATOR, null)).thenReturn(Set.of());
        when(replenishmentService.listFulfillmentTasksPage(Set.of(), null, null, false, 0, 20))
                .thenReturn(new PageResult<ReplenishmentFulfillmentTaskDto>(List.of(), 0, 20, 0));

        var page = service.listFulfillmentTasksPage(OPERATOR, null, null, null, false, 0, 20);

        assertEquals(0, page.total());
        verify(replenishmentService).listFulfillmentTasksPage(Set.of(), null, null, false, 0, 20);
        verify(replenishmentService, never()).listRoutesPage(null, null, 0, 20);
    }

    // ── N-01 邻接（2026-11-17 F2）：三个**写**入口的请求体 deviceId 必须过范围闸 ──────
    // 为什么读面钉下推、写面必须单独钉：读面越权只是看不见，写面越权是**改别人的账/派别人的单**。
    // 这三个端点的 deviceId 都在 @RequestBody 里，OpsDeviceScopeInterceptor 只拦路径变量，
    // 所以「service 入口有没有调闸」是唯一可钉的地方。

    @Test
    @DisplayName("库存台账直写：越权柜号 403，且一次写都不发生")
    void upsertInventory_deniesOutOfScopeDeviceBeforeWrite() {
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED))
                .when(merchantScopeService).requireDeviceFilter(OPERATOR, "DEV-OTHER");
        var body = new com.aicabinet.common.dto.UpsertDeviceInventoryRequest(
                "DEV-OTHER", "SKU-1", 10, 20, 3, null, 0L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsertInventory(OPERATOR, body));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(replenishmentService);
    }

    @Test
    @DisplayName("建议建单：越权柜号 403，不生成路线也不派单")
    void createTaskFromSuggestion_deniesOutOfScopeDevice() {
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED))
                .when(merchantScopeService).requireDeviceFilter(OPERATOR, "DEV-OTHER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createTaskFromSuggestion(OPERATOR, "DEV-OTHER", 100000009L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(replenishmentService);
    }

    @Test
    @DisplayName("路线规划：批量柜号逐台过闸，越权一台即整体拒绝（不静默裁剪）")
    void planRoute_deniesWhenAnyDeviceOutOfScope() {
        // 批量入口走 requireDeviceAccess（非空柜号与 requireDeviceFilter 同判据，
        // 空值不跳过、直接拒）；lenient：先以 DEV-OK 调用同一个桩。
        org.mockito.Mockito.lenient()
                .doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED))
                .when(merchantScopeService).requireDeviceAccess(OPERATOR, "DEV-OTHER");
        var body = new com.aicabinet.common.dto.PlanRouteRequest(
                "路线A", 100000009L, null, List.of("DEV-OK", "DEV-OTHER"), 1.0, 2.0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.planRoute(OPERATOR, body));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        // 范围内的那台也要被检查过（顺序：先 OK 后 OTHER），且整条路线一条都不落库
        verify(merchantScopeService).requireDeviceAccess(OPERATOR, "DEV-OK");
        verifyNoInteractions(replenishmentService);
    }

    @Test
    @DisplayName("后台手工调库正向差额：落盘盈调整单待审批，当前库存不变")
    void upsertInventory_positiveDelta_requestsGainInsteadOfDirectIncrease() {
        when(inventoryRepository.findById(any())).thenReturn(java.util.Optional.empty());
        when(inventoryLotService.hasLotForSku("DEV-1", "SKU-1")).thenReturn(false);
        when(inventoryAdjustmentService.requestGains(
                org.mockito.ArgumentMatchers.eq("DEV-1"),
                org.mockito.ArgumentMatchers.eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY),
                org.mockito.ArgumentMatchers.eq(OPERATOR),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.argThat(lines -> lines != null && lines.size() == 1
                        && "SKU-1".equals(lines.get(0).skuId())
                        && lines.get(0).countedQuantity() == 5
                        && Integer.valueOf(0).equals(lines.get(0).expectedQuantity()))))
                .thenReturn(new InventoryAdjustmentService.GainRequestResult("IA-ADMIN-1", List.of()));
        when(replenishmentService.upsertInventory(
                org.mockito.ArgumentMatchers.eq(OPERATOR), any()))
                .thenReturn(new com.aicabinet.common.dto.DeviceInventoryDto(
                        "DEV-1", "SKU-1", 0, 8, 2, null, 0L));

        var body = new com.aicabinet.common.dto.UpsertDeviceInventoryRequest(
                "DEV-1", "SKU-1", 5, 8, 2, null, 0L);
        var dto = service.upsertInventory(OPERATOR, body);

        assertEquals(Boolean.TRUE, dto.pendingApproval());
        assertEquals("IA-ADMIN-1", dto.pendingApprovalDocNo());
        assertEquals(0, dto.quantity(), "审批前库存不增加");
        ArgumentCaptor<com.aicabinet.common.dto.DeviceInventoryDto> saved =
                ArgumentCaptor.forClass(com.aicabinet.common.dto.DeviceInventoryDto.class);
        verify(replenishmentService).upsertInventory(org.mockito.ArgumentMatchers.eq(OPERATOR), saved.capture());
        assertEquals(0, saved.getValue().quantity(), "传给账本写侧的数量必须保持当前 0，不得直接落 5");
    }

    @Test
    @DisplayName("M-9：正向调库后重读最新 inventoryVersion，不拿前端旧版本做 CAS")
    void upsertInventory_positiveDelta_passesFreshVersionAfterRequestGains() {
        com.aicabinet.trade.domain.DeviceSkuInventory before =
                new com.aicabinet.trade.domain.DeviceSkuInventory();
        before.setDeviceId("DEV-1");
        before.setSkuId("SKU-1");
        before.setQuantity(2);
        before.setVersion(3L);
        com.aicabinet.trade.domain.DeviceSkuInventory afterGain =
                new com.aicabinet.trade.domain.DeviceSkuInventory();
        afterGain.setDeviceId("DEV-1");
        afterGain.setSkuId("SKU-1");
        afterGain.setQuantity(2);
        afterGain.setVersion(4L);
        when(inventoryRepository.findById(any())).thenReturn(
                java.util.Optional.of(before), java.util.Optional.of(afterGain));
        when(inventoryLotService.hasLotForSku("DEV-1", "SKU-1")).thenReturn(false);
        when(inventoryAdjustmentService.requestGains(
                org.mockito.ArgumentMatchers.eq("DEV-1"),
                org.mockito.ArgumentMatchers.eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY),
                org.mockito.ArgumentMatchers.eq(OPERATOR),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(new InventoryAdjustmentService.GainRequestResult("IA-ADMIN-2", List.of()));
        when(replenishmentService.upsertInventory(
                org.mockito.ArgumentMatchers.eq(OPERATOR), any()))
                .thenReturn(new com.aicabinet.common.dto.DeviceInventoryDto(
                        "DEV-1", "SKU-1", 2, 8, 2, null, 4L));

        service.upsertInventory(OPERATOR, new com.aicabinet.common.dto.UpsertDeviceInventoryRequest(
                "DEV-1", "SKU-1", 5, 8, 2, null, 3L));

        ArgumentCaptor<com.aicabinet.common.dto.DeviceInventoryDto> saved =
                ArgumentCaptor.forClass(com.aicabinet.common.dto.DeviceInventoryDto.class);
        verify(replenishmentService).upsertInventory(org.mockito.ArgumentMatchers.eq(OPERATOR), saved.capture());
        assertEquals(4L, saved.getValue().inventoryVersion(),
                "必须使用 requestGains 之后重读的最新 version，避免旧的 3L 触发 409 回滚盘盈单");
        assertEquals(2, saved.getValue().quantity(), "正向盘盈只更新元数据，数量保持当前值");
    }

    @Test
    @DisplayName("边界防呆：未传 quantity 时只更新容量/阈值，不触发报损调库")
    void upsertInventory_omittedQuantity_updatesMetadataWithoutStockChange() {
        com.aicabinet.trade.domain.DeviceSkuInventory current =
                new com.aicabinet.trade.domain.DeviceSkuInventory();
        current.setDeviceId("DEV-1");
        current.setSkuId("SKU-1");
        current.setQuantity(3);
        current.setVersion(7L);
        when(inventoryRepository.findById(any())).thenReturn(java.util.Optional.of(current));
        when(inventoryLotService.hasLotForSku("DEV-1", "SKU-1")).thenReturn(false);
        when(replenishmentService.upsertInventory(
                org.mockito.ArgumentMatchers.eq(OPERATOR), any()))
                .thenReturn(new com.aicabinet.common.dto.DeviceInventoryDto(
                        "DEV-1", "SKU-1", 3, 8, 2, null, 7L));

        service.upsertInventory(OPERATOR, new com.aicabinet.common.dto.UpsertDeviceInventoryRequest(
                "DEV-1", "SKU-1", null, 8, 2, null, 99L,
                null, null, null, null, null, null));

        ArgumentCaptor<com.aicabinet.common.dto.DeviceInventoryDto> saved =
                ArgumentCaptor.forClass(com.aicabinet.common.dto.DeviceInventoryDto.class);
        verify(replenishmentService).upsertInventory(org.mockito.ArgumentMatchers.eq(OPERATOR), saved.capture());
        assertEquals(3, saved.getValue().quantity(), "未传 quantity 不得被当成目标 0 触发整柜报损");
        assertEquals(7L, saved.getValue().inventoryVersion(), "元数据保存使用当前行最新版本");
        assertEquals(8, saved.getValue().capacity());
        assertEquals(2, saved.getValue().lowThreshold());
        org.mockito.Mockito.verifyNoInteractions(inventoryAdjustmentService);
        org.mockito.Mockito.verify(inventoryLotService, org.mockito.Mockito.never())
                .pullOff(anyString(), anyString(), any(), anyInt(), any(), anyString());
    }
}

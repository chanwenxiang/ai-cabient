package com.aicabinet.trade.service;

import com.aicabinet.common.dto.WarehouseInboundRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.aicabinet.trade.domain.Warehouse;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * CODE_REVIEW_2026-12 §11.1 P1-31（2026-12-05）：写路径的仓解析与闸门。
 *
 * <p>原实现仓号空白时回退「库内任意一个 ACTIVE 仓」，闸门又只校验「该仓有负责人」（任一人）
 * ⇒ 多商户部署下不传仓就能把货入到别人的仓。这里钉住四条：
 * ① 空白 + 只负责 1 个仓 → 自动用那一个；② 空白 + 负责多个 → 400 要求显式选；
 * ③ 指定非本人负责的仓 → 403；④ 空白 + 未负责任何仓 → 403。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WarehouseWriteScopeTest {

    private static final Long OPERATOR = 7L;
    private static final String WH_A = "WH-A";
    private static final String WH_B = "WH-B";
    private static final String WH_OTHER = "WH-SOMEONE-ELSE";

    @Mock private com.aicabinet.trade.mapper.WarehouseMapper warehouseRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseInventoryMapper inventoryRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseInboundMapper inboundRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseInboundLineMapper inboundLineRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseOutboundMapper outboundRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseOutboundLineMapper outboundLineRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseMovementMapper movementRepository;
    @Mock private com.aicabinet.trade.mapper.DeviceSkuInventoryMapper deviceInventoryRepository;
    @Mock private com.aicabinet.trade.mapper.ReplenishmentTaskMapper taskRepository;
    @Mock private com.aicabinet.trade.mapper.ReplenishmentRouteMapper routeRepository;
    @Mock private com.aicabinet.trade.mapper.SkuCatalogMapper skuCatalogRepository;
    @Mock private DeviceSlotService deviceSlotService;
    @Mock private SalesVelocityService salesVelocityService;
    @Mock private InTransitService inTransitService;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private DisplaySnapshotHelper displaySnapshotHelper;
    @Mock private com.aicabinet.trade.mapper.WarehouseManagerMapper warehouseManagerRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseBinMapper binRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseBinStockMapper binStockRepository;

    private WarehouseService service;

    @BeforeEach
    void setUp() {
        service = new WarehouseService(warehouseRepository, inventoryRepository,
                inboundRepository, inboundLineRepository, outboundRepository, outboundLineRepository,
                movementRepository, deviceInventoryRepository, taskRepository, routeRepository, skuCatalogRepository,
                deviceSlotService, salesVelocityService, inTransitService, inventoryLotService, distributedLockService,
                displaySnapshotHelper,
                null /*deviceInfo*/, null /*supplierId*/, null /*userInfo*/, null /*permission*/,
                null /*scope*/, null /*audit*/, warehouseManagerRepository, binRepository,
                binStockRepository, null /*self*/);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    private static Warehouse warehouse(String id) {
        Warehouse w = new Warehouse();
        w.setWarehouseId(id);
        w.setStatus("ACTIVE");
        return w;
    }

    private static WarehouseInboundRequest inboundRequest(String warehouseId) {
        return new WarehouseInboundRequest(warehouseId, "REF-1", null, List.of(), "REQ-" + warehouseId, null);
    }

    /** ① 空白仓 + 本人正好负责一个仓 ⇒ 用那个仓（不再落到「任意 ACTIVE 仓」）。 */
    @Test
    void blankWarehouseFallsBackToSoleManagedWarehouse() {
        when(warehouseManagerRepository.listWarehouseIdsByUserId(OPERATOR)).thenReturn(List.of(WH_A));
        when(warehouseManagerRepository.isManager(WH_A, OPERATOR)).thenReturn(true);
        when(warehouseRepository.findByIdForUpdate(WH_A)).thenReturn(Optional.of(warehouse(WH_A)));

        // 走到下一层（lines 为空 → 400），关键是**没有**在仓解析处报「请选择仓库」
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.inbound(OPERATOR, inboundRequest(null)));
        assertTrue(!String.valueOf(ex.getReason()).contains("请选择仓库"), String.valueOf(ex.getReason()));
    }

    /** ② 空白仓 + 负责多个 ⇒ 必须显式选，绝不自动推断。 */
    @Test
    void blankWarehouseWithMultipleManagedRequiresExplicitChoice() {
        when(warehouseManagerRepository.listWarehouseIdsByUserId(OPERATOR)).thenReturn(List.of(WH_A, WH_B));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.inbound(OPERATOR, inboundRequest(null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("请选择仓库"), String.valueOf(ex.getReason()));
    }

    /** ③ 指定别人负责的仓 ⇒ 403（原实现只要「该仓有人负责」就放行）。 */
    @Test
    void specifiedWarehouseNotManagedByOperatorIsForbidden() {
        when(warehouseRepository.findById(WH_OTHER)).thenReturn(Optional.of(warehouse(WH_OTHER)));
        when(warehouseManagerRepository.isManager(WH_OTHER, OPERATOR)).thenReturn(false);
        when(warehouseManagerRepository.listByWarehouseId(WH_OTHER)).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.inbound(OPERATOR, inboundRequest(WH_OTHER)));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    /** ④ 空白仓 + 不是任何仓的负责人 ⇒ 403（不是 400，成因是权限不是参数）。 */
    @Test
    void blankWarehouseWithoutAnyManagedWarehouseIsForbidden() {
        when(warehouseManagerRepository.listWarehouseIdsByUserId(OPERATOR)).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.inbound(OPERATOR, inboundRequest(null)));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    /** 系统任务（operatorId=null）不接受空白仓：没有「本人负责的仓」这个概念。 */
    @Test
    void systemTaskWithBlankWarehouseIsRejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.inbound(null, inboundRequest("  ")));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("必须指定仓库"), String.valueOf(ex.getReason()));
    }

    /** 系统任务指定仓：退化为「该仓有人负责」（与改造前同宽严，不把自动链路挡死）。 */
    @Test
    void systemTaskWithUnmanagedWarehouseRejectedByManagerGate() {
        when(warehouseRepository.findByIdForUpdate(WH_A)).thenReturn(Optional.of(warehouse(WH_A)));
        when(warehouseManagerRepository.listByWarehouseId(WH_A)).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.inbound(null, inboundRequest(WH_A)));
        // 无主仓 ⇒ 闸门报「该仓未指定负责人」（400）；证明系统链路仍走的是「有人负责」这一档
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }
}

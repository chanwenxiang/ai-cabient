package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PurchaseOrderLineDto;
import com.aicabinet.trade.domain.PurchaseOrder;
import com.aicabinet.trade.domain.PurchaseOrderLine;
import com.aicabinet.trade.mapper.PurchaseOrderLineMapper;
import com.aicabinet.trade.mapper.PurchaseReceiveAllocationMapper;
import com.aicabinet.trade.mapper.PurchaseOrderMapper;
import com.aicabinet.trade.mapper.PurchaseReturnLineMapper;
import com.aicabinet.trade.mapper.PurchaseReturnMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProcurementServiceTest {

    @Mock private PermissionService permissionService;
    @Mock private SupplierMapper supplierRepository;
    @Mock private PurchaseOrderMapper purchaseOrderRepository;
    @Mock private PurchaseOrderLineMapper purchaseOrderLineRepository;
    @Mock private PurchaseReturnMapper purchaseReturnRepository;
    @Mock private PurchaseReturnLineMapper purchaseReturnLineRepository;
    @Mock private WarehouseMapper warehouseRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private WarehouseService warehouseService;
    @Mock private PurchaseReceiveAllocationMapper purchaseReceiveAllocationMapper;
    @Mock private SupplierPayableService supplierPayableService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private AdminAuditService auditService;

    private ProcurementService service;

    @BeforeEach
    void setUp() {
        service = new ProcurementService(permissionService, supplierRepository,
                purchaseOrderRepository, purchaseOrderLineRepository, purchaseReturnRepository,
                purchaseReturnLineRepository, warehouseRepository, skuCatalogRepository,
                warehouseService, purchaseReceiveAllocationMapper, supplierPayableService, distributedLockService,
                approvalWorkflowService, auditService, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        org.mockito.Mockito.lenient()
                .when(skuCatalogRepository.existsById(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);
        org.mockito.Mockito.lenient()
                .when(distributedLockService.tryLock(
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(true);
    }

    @Test
    void getPurchaseOrder_shouldReturnDtoWithLines() {
        PurchaseOrder order = new PurchaseOrder();
        order.setSupplierId("SUP-001");
        order.setWarehouseId("WH-001");
        order.setStatus("RECEIVED");

        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setSkuId("SKU-A");
        line.setBatchNo("B1");
        line.setOrderedQty(10);
        line.setReceivedQty(10);
        line.setUnitCostCents(120);
        line.setExpiryDate(LocalDate.now().plusDays(60));

        when(purchaseOrderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(any()))
                .thenReturn(List.of(line));

        var dto = service.getPurchaseOrder(1L, 1L);

        assertEquals("SUP-001", dto.supplierId());
        assertEquals("WH-001", dto.warehouseId());
        assertEquals("RECEIVED", dto.status());
        assertEquals(1, dto.lines().size());
        assertEquals("SKU-A", dto.lines().get(0).skuId());
        assertEquals(10, dto.lines().get(0).receivedQty());
        // 批次B 盲批闭合：明细读取放宽为任一列表/编辑/审批权限
        verify(permissionService).requireAnyPermission(1L,
                "ops:procurement:list", "ops:procurement:edit", "ops:approval:list");
    }

    @Test
    void getPurchaseOrder_shouldRejectUnknown() {
        when(purchaseOrderRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(ResponseStatusException.class, () -> service.getPurchaseOrder(1L, 99L));
    }

    private PurchaseOrderLineDto lineDto(String skuId, String batchNo, java.time.LocalDate expiry, int qty) {
        return new PurchaseOrderLineDto(null, skuId, batchNo, null, expiry, qty, 0, 120, 0, 1);
    }

    private void stubCreateHappyPath() {
        stubActiveSupplier();
        com.aicabinet.trade.domain.Warehouse warehouse = new com.aicabinet.trade.domain.Warehouse();
        warehouse.setWarehouseId("WH-1");
        warehouse.setStatus("ACTIVE");
        warehouse.setManagerUserId(9L);
        when(warehouseRepository.findById("WH-1")).thenReturn(java.util.Optional.of(warehouse));
        // V412：负责人判据改读 warehouse_manager 集合，受管仓必须显式挂人
        when(warehouseService.hasAnyManager("WH-1")).thenReturn(true);
        stubCreateSaves();
    }

    private void stubActiveSupplier() {
        com.aicabinet.trade.domain.Supplier supplier = new com.aicabinet.trade.domain.Supplier();
        supplier.setSupplierId("SUP-1");
        supplier.setStatus("ACTIVE");
        when(supplierRepository.findById("SUP-1")).thenReturn(java.util.Optional.of(supplier));
    }

    private void stubCreateSaves() {
        when(skuCatalogRepository.existsById(org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        when(purchaseOrderRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrder.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(purchaseOrderLineRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrderLine.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createPurchaseOrder_withoutBatch_succeedsDeferredToReceive() {
        stubCreateHappyPath();
        var request = new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                "SUP-1", "WH-1", null, null, List.of(lineDto("SKU-A", null, null, 10)));

        var dto = service.createPurchaseOrder(1L, request);

        assertEquals("PENDING_APPROVAL", dto.status());
        org.mockito.ArgumentCaptor<PurchaseOrderLine> captor =
                org.mockito.ArgumentCaptor.forClass(PurchaseOrderLine.class);
        verify(purchaseOrderLineRepository).save(captor.capture());
        assertEquals(null, captor.getValue().getBatchNo(), "P1-1：下单批次选填应落 null");
        verify(approvalWorkflowService).start(
                org.mockito.ArgumentMatchers.eq("PURCHASE_ORDER"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void createPurchaseOrder_rejectsWarehouseWithoutManager() {
        com.aicabinet.trade.domain.Warehouse unmanaged = new com.aicabinet.trade.domain.Warehouse();
        unmanaged.setWarehouseId("WH-1");
        unmanaged.setManagerUserId(null);
        when(warehouseRepository.findById("WH-1")).thenReturn(java.util.Optional.of(unmanaged));

        var ex = assertThrows(ResponseStatusException.class, () -> service.createPurchaseOrder(1L,
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                        "SUP-1", "WH-1", null, null, List.of(lineDto("SKU-A", null, null, 10)))));
        assertTrue(String.valueOf(ex.getReason()).contains("负责人"));
    }

    @Test
    void createPurchaseOrder_usesOperatorWarehouseWhenOmitted() {
        stubActiveSupplier();
        stubCreateSaves();
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(1L);
        mine.setStatus("ACTIVE");
        when(warehouseRepository.findFirstActiveByManagerUserId(1L)).thenReturn(java.util.Optional.of(mine));

        var dto = service.createPurchaseOrder(1L, new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                "SUP-1", null, null, null, List.of(lineDto("SKU-A", null, null, 10))));
        assertEquals("WH-MINE", dto.warehouseId());
    }

    @Test
    void createPurchaseOrder_blankWarehouseWithoutManager_rejected() {
        when(warehouseRepository.findFirstActiveByManagerUserId(1L)).thenReturn(java.util.Optional.empty());

        var ex = assertThrows(ResponseStatusException.class, () -> service.createPurchaseOrder(1L,
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                        "SUP-1", null, null, null, List.of(lineDto("SKU-A", null, null, 10)))));
        assertTrue(String.valueOf(ex.getReason()).contains("负责人"));
    }

    @Test
    void createSatellitePurchaseOrder_doesNotRequireOpsPermission() {
        stubActiveSupplier();
        stubCreateSaves();
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(40L);
        mine.setStatus("ACTIVE");
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(java.util.Optional.of(mine));
        // 审计 P1-8：分仓单价一律服务端目录价——夹具补目录（缺目录即 400 是预期行为）
        com.aicabinet.trade.domain.SkuCatalog sku = new com.aicabinet.trade.domain.SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setPurchaseCostCents(120);
        when(skuCatalogRepository.findById("SKU-A")).thenReturn(java.util.Optional.of(sku));

        var dto = service.createSatellitePurchaseOrder(40L, new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                "SUP-1", null, null, null, List.of(lineDto("SKU-A", null, null, 8))));
        assertEquals("WH-MINE", dto.warehouseId());
        org.mockito.Mockito.verify(permissionService, org.mockito.Mockito.never())
                .requirePermission(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void listSatelliteSkus_missingPurchaseCost_filteredNotThrown() {
        // 2026-10-14 修复：目录里个别 SKU 缺采购价（种子/同步路径漏维护）不应让整个
        // 「可采购商品」列表 400（小程序采购页曾因此整页加载失败）。列表过滤之，
        // 下单路径仍由 catalogUnitCost 阻断并提示补录。
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(40L);
        mine.setStatus("ACTIVE");
        when(warehouseRepository.findFirstActiveByManagerUserId(40L))
                .thenReturn(java.util.Optional.of(mine));

        com.aicabinet.trade.domain.SkuCatalog ok = new com.aicabinet.trade.domain.SkuCatalog();
        ok.setSkuId("SKU-OK");
        ok.setSkuName("有采购价");
        ok.setStatus("ACTIVE");
        ok.setPurchaseCostCents(120);
        com.aicabinet.trade.domain.SkuCatalog noCost = new com.aicabinet.trade.domain.SkuCatalog();
        noCost.setSkuId("SKU-NOCOST");
        noCost.setSkuName("缺采购价");
        noCost.setStatus("ACTIVE");
        noCost.setPurchaseCostCents(null);
        com.aicabinet.trade.domain.SkuCatalog inactive = new com.aicabinet.trade.domain.SkuCatalog();
        inactive.setSkuId("SKU-INACTIVE");
        inactive.setSkuName("已下架但有价");
        inactive.setStatus("INACTIVE");
        inactive.setPurchaseCostCents(50);
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc())
                .thenReturn(java.util.List.of(ok, noCost, inactive));

        var options = service.listSatelliteSkus(40L);

        assertEquals(1, options.size());
        assertEquals("SKU-OK", options.get(0).skuId());
        assertEquals(120, options.get(0).unitCostCents());
    }

    /**
     * R2-B14：客户端幂等键（refNo=MP-xxx）命中同仓既有单时**必须回放**，不得再建一张。
     *
     * <p>复现的是「小程序 20s 超时但单已建」后用户原地重试：源实现无任何去重，
     * 每次重试都会多一张 CREATED 采购单（收货要人工逐单）。
     */
    @Test
    void createSatellitePurchaseOrder_replaysSameClientRequestNo() {
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(40L);
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(java.util.Optional.of(mine));

        PurchaseOrder existing = new PurchaseOrder();
        existing.setPurchaseOrderId(777L);
        existing.setSupplierId("SUP-1");
        existing.setWarehouseId("WH-MINE");
        existing.setRefNo("MP-1731234567890-ABC123");
        existing.setStatus("CREATED");
        // R4-D2：回放现在核对内容指纹 —— 给已建单补上与请求一致的行
        com.aicabinet.trade.domain.PurchaseOrderLine existingLine = new com.aicabinet.trade.domain.PurchaseOrderLine();
        existingLine.setSkuId("SKU-A");
        existingLine.setOrderedQty(8);
        existingLine.setUnitCostCents(120);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(777L))
                .thenReturn(List.of(existingLine));
        when(purchaseOrderRepository.findLatestByWarehouseIdAndRefNo("WH-MINE", "MP-1731234567890-ABC123"))
                .thenReturn(java.util.Optional.of(existing));

        var dto = service.createSatellitePurchaseOrder(40L, new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                "SUP-1", null, "MP-1731234567890-ABC123", null,
                List.of(lineDto("SKU-A", null, null, 8))));

        assertEquals(777L, dto.purchaseOrderId());
        // 回放不得落新单，也不得重复起审批流
        org.mockito.Mockito.verify(purchaseOrderRepository, org.mockito.Mockito.never())
                .save(org.mockito.ArgumentMatchers.any(PurchaseOrder.class));
        org.mockito.Mockito.verify(approvalWorkflowService, org.mockito.Mockito.never())
                .start(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void createSatellitePurchaseOrder_replayRejectsPackBatchAndExpiryChanges() {
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(java.util.Optional.of(mine));
        PurchaseOrder original = new PurchaseOrder();
        original.setPurchaseOrderId(777L);
        original.setSupplierId("SUP-1");
        original.setWarehouseId("WH-MINE");
        original.setRefNo("MP-REPLAY");
        original.setStatus("CREATED");
        com.aicabinet.trade.domain.PurchaseOrderLine stored = new com.aicabinet.trade.domain.PurchaseOrderLine();
        stored.setSkuId("SKU-A");
        stored.setOrderedQty(8);
        stored.setPackQty(1);
        stored.setBatchNo("B1");
        stored.setExpiryDate(java.time.LocalDate.of(2027, 1, 1));
        stored.setUnitCostCents(120);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(777L)).thenReturn(List.of(stored));
        when(purchaseOrderRepository.findLatestByWarehouseIdAndRefNo("WH-MINE", "MP-REPLAY"))
                .thenReturn(java.util.Optional.of(original));
        var base = new com.aicabinet.common.dto.CreatePurchaseOrderRequest("SUP-1", null, "MP-REPLAY", null,
                List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B1", null,
                        java.time.LocalDate.of(2027, 1, 1), 8, 0, 120, 0, 1)));
        var mutations = List.of(
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest("SUP-1", null, "MP-REPLAY", null,
                        List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B1", null,
                                java.time.LocalDate.of(2027, 1, 1), 8, 0, 120, 0, 24))),
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest("SUP-1", null, "MP-REPLAY", null,
                        List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B2", null,
                                java.time.LocalDate.of(2027, 1, 1), 8, 0, 120, 0, 1))),
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest("SUP-1", null, "MP-REPLAY", null,
                        List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B1", null,
                                java.time.LocalDate.of(2027, 2, 1), 8, 0, 120, 0, 1))));
        assertEquals(777L, service.createSatellitePurchaseOrder(40L, base).purchaseOrderId());
        for (var mutation : mutations) {
            ResponseStatusException error = assertThrows(ResponseStatusException.class,
                    () -> service.createSatellitePurchaseOrder(40L, mutation));
            assertTrue(error.getReason().contains("内容与首次提交不一致"));
        }
    }

    @Test
    void createSatellitePurchaseOrder_rejectsOtherWarehouse() {        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(40L);
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(java.util.Optional.of(mine));

        var ex = assertThrows(ResponseStatusException.class, () -> service.createSatellitePurchaseOrder(40L,
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                        "SUP-1", "WH-OTHER", null, null, List.of(lineDto("SKU-A", null, null, 8)))));
        assertTrue(String.valueOf(ex.getReason()).contains("本人负责"));
    }

    @Test
    void createSatellitePurchaseOrder_rejectsWhenNoManagedWarehouse() {
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(java.util.Optional.empty());
        var ex = assertThrows(ResponseStatusException.class, () -> service.createSatellitePurchaseOrder(40L,
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                        "SUP-1", null, null, null, List.of(lineDto("SKU-A", null, null, 8)))));
        assertTrue(String.valueOf(ex.getReason()).contains("分仓"));
    }

    @Test
    void receiveSatellitePurchaseOrder_rejectsForeignWarehouse() {
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(40L);
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(java.util.Optional.of(mine));
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(9L);
        order.setWarehouseId("WH-OTHER");
        order.setStatus("CREATED");
        when(purchaseOrderRepository.findByIdForUpdate(9L)).thenReturn(java.util.Optional.of(order));

        var ex = assertThrows(ResponseStatusException.class, () -> service.receiveSatellitePurchaseOrder(
                40L, 9L, new com.aicabinet.common.dto.ReceivePurchaseOrderRequest(List.of(), null, null)));
        assertTrue(String.valueOf(ex.getReason()).contains("本人负责"));
        org.mockito.Mockito.verify(permissionService, org.mockito.Mockito.never())
                .requirePermission(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void receivePurchaseOrder_withoutBatch_rejectedWithChineseMessage() {
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(1L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-1");
        order.setStatus("CREATED");
        when(purchaseOrderRepository.findByIdForUpdate(1L)).thenReturn(java.util.Optional.of(order));
        when(warehouseRepository.findById("WH-1"))
                .thenReturn(java.util.Optional.of(managedWarehouse("WH-1")));
        // V412：负责人判据改读 warehouse_manager 集合，受管仓必须显式挂人
        when(warehouseService.hasAnyManager("WH-1")).thenReturn(true);
        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setLineId(11L);
        line.setPurchaseOrderId(1L);
        line.setSkuId("SKU-A");
        line.setOrderedQty(10);
        line.setReceivedQty(0);
        line.setUnitCostCents(120);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(1L))
                .thenReturn(List.of(line));

        var request = new com.aicabinet.common.dto.ReceivePurchaseOrderRequest(
                List.of(lineDto("SKU-A", null, null, 10)), null);

        var ex = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.receivePurchaseOrder(1L, 1L, request));
        assertTrue(String.valueOf(ex.getReason()).contains("批次号必填"),
                "P1-1：下单未填批次时收货必须要求补录");
    }

    @Test
    void receivePurchaseOrder_batchOverride_persistsAndUsesOverrideForLot() {
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(1L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-1");
        order.setStatus("CREATED");
        when(purchaseOrderRepository.findByIdForUpdate(1L)).thenReturn(java.util.Optional.of(order));
        when(warehouseRepository.findById("WH-1"))
                .thenReturn(java.util.Optional.of(managedWarehouse("WH-1")));
        // V412：负责人判据改读 warehouse_manager 集合，受管仓必须显式挂人
        when(warehouseService.hasAnyManager("WH-1")).thenReturn(true);
        when(purchaseOrderRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrder.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setLineId(11L);
        line.setPurchaseOrderId(1L);
        line.setSkuId("SKU-A");
        line.setBatchNo("OLD-EST");
        line.setOrderedQty(10);
        line.setReceivedQty(0);
        line.setUnitCostCents(120);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(1L))
                .thenReturn(List.of(line));
        when(purchaseOrderLineRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrderLine.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var request = new com.aicabinet.common.dto.ReceivePurchaseOrderRequest(
                List.of(lineDto("SKU-A", "REAL-B1", java.time.LocalDate.now().plusDays(90), 10)), null);

        service.receivePurchaseOrder(1L, 1L, request);

        assertEquals("REAL-B1", line.getBatchNo(), "覆盖批次必须回写订单行");
        var lotCaptor = org.mockito.ArgumentCaptor.forClass(
                WarehouseService.PurchaseReceiveCommand.class);
        verify(warehouseService).receivePurchaseStock(lotCaptor.capture());
        assertEquals("REAL-B1", lotCaptor.getValue().lot().batchNo(), "仓批必须使用覆盖后的批次");
    }

    @Test
    void receivePurchaseOrder_bySkuOnlyFallback_whenNoLineIdAndNoBatch() {
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(1L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-1");
        order.setStatus("CREATED");
        when(purchaseOrderRepository.findByIdForUpdate(1L)).thenReturn(java.util.Optional.of(order));
        when(warehouseRepository.findById("WH-1"))
                .thenReturn(java.util.Optional.of(managedWarehouse("WH-1")));
        // V412：负责人判据改读 warehouse_manager 集合，受管仓必须显式挂人
        when(warehouseService.hasAnyManager("WH-1")).thenReturn(true);
        when(purchaseOrderRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrder.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setLineId(11L);
        line.setSkuId("SKU-A");
        line.setBatchNo("B-KEEP");
        line.setExpiryDate(java.time.LocalDate.now().plusDays(90));
        line.setOrderedQty(10);
        line.setReceivedQty(0);
        line.setUnitCostCents(120);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(1L))
                .thenReturn(List.of(line));
        when(purchaseOrderLineRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrderLine.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        // 不带 lineId、不带批次（沿用订单行 B-KEEP）⇒ sku 兜底命中单行
        service.receivePurchaseOrder(1L, 1L,
                new com.aicabinet.common.dto.ReceivePurchaseOrderRequest(
                        List.of(lineDto("SKU-A", null, null, 10)), null));

        assertEquals("B-KEEP", line.getBatchNo());
        verify(warehouseService).receivePurchaseStock(org.mockito.ArgumentMatchers.any(
                WarehouseService.PurchaseReceiveCommand.class));
    }

    private PurchaseOrder pendingOrder() {
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(9L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-1");
        order.setStatus("PENDING_APPROVAL");
        return order;
    }

    /** 审计 P2-5：收货仓必须有负责人——受管仓库夹具。 */
    private com.aicabinet.trade.domain.Warehouse managedWarehouse(String id) {
        com.aicabinet.trade.domain.Warehouse wh = new com.aicabinet.trade.domain.Warehouse();
        wh.setWarehouseId(id);
        wh.setStatus("ACTIVE");
        wh.setManagerUserId(1L);
        return wh;
    }

    @Test
    void reviewPurchaseOrder_withoutFlowDefinition_singleStepToCreated() {
        PurchaseOrder order = pendingOrder();
        when(purchaseOrderRepository.findByIdForUpdate(9L)).thenReturn(java.util.Optional.of(order));
        when(purchaseOrderRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrder.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        // P2-4：库未配置 PURCHASE_ORDER 审批流（isDefinitionEnabled=false）
        when(approvalWorkflowService.isDefinitionEnabled("PURCHASE_ORDER")).thenReturn(false);

        var dto = service.reviewPurchaseOrder(1L, 9L, true, null);

        assertEquals("CREATED", dto.status(), "无审批流配置必须单步直过，不得永久卡待审批");
        verify(approvalWorkflowService).completeApproved(
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq("PURCHASE_ORDER"),
                org.mockito.ArgumentMatchers.eq("9"), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void reviewPurchaseOrder_withFlowButNotAllNodes_staysPending() {
        PurchaseOrder order = pendingOrder();
        when(purchaseOrderRepository.findByIdForUpdate(9L)).thenReturn(java.util.Optional.of(order));
        when(purchaseOrderRepository.save(org.mockito.ArgumentMatchers.any(PurchaseOrder.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(approvalWorkflowService.isDefinitionEnabled("PURCHASE_ORDER")).thenReturn(true);
        when(approvalWorkflowService.isInstanceApproved("PURCHASE_ORDER", "9")).thenReturn(false);

        var dto = service.reviewPurchaseOrder(1L, 9L, true, null);

        assertEquals("PENDING_APPROVAL", dto.status(), "多节点链未走完不得提前 CREATED");
    }
}

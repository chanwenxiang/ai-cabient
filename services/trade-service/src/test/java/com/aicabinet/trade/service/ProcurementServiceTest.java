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
    @Mock private MerchantScopeService merchantScopeService;

    private ProcurementService service;

    @BeforeEach
    void setUp() {
        service = new ProcurementService(permissionService, supplierRepository,
                purchaseOrderRepository, purchaseOrderLineRepository, purchaseReturnRepository,
                purchaseReturnLineRepository, warehouseRepository, skuCatalogRepository,
                warehouseService, purchaseReceiveAllocationMapper, supplierPayableService, distributedLockService,
                approvalWorkflowService, auditService, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        // 中危21 仓数据范围：未装配时收货/取消写入口 fail-closed 503，手工构造须显式注入
        service.setMerchantScopeService(merchantScopeService);
        org.mockito.Mockito.lenient()
                .when(skuCatalogRepository.existsById(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);
        // 第10轮批次3：运营建单同卫星路径走服务端 SKU 快照，默认目录价 120/件装 1。
        // fillSatelliteLineCosts 已改批量 findBySkuIds（按 skuId 建 map），
        // 默认答复须按请求 id 逐个回行，否则 map 查不到即 400「未维护采购价」。
        org.mockito.Mockito.lenient()
                .when(skuCatalogRepository.findBySkuIds(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> {
                    java.util.Collection<String> ids = inv.getArgument(0);
                    // 个别用例会以 when(...findBySkuIds(any())) 重桩本方法：重桩调用本身
                    // 先命中本默认答复且 any() 实参为 null，须与 mapper 默认实现同口径
                    // 回空集合，否则 ids.stream() NPE 把重桩用例打红（2026-12-30 实跑 3 例）。
                    if (ids == null || ids.isEmpty()) {
                        return List.of();
                    }
                    return ids.stream().map(id -> {
                        com.aicabinet.trade.domain.SkuCatalog sku =
                                new com.aicabinet.trade.domain.SkuCatalog();
                        sku.setSkuId(id);
                        sku.setPurchaseCostCents(120);
                        sku.setPackQty(1);
                        return sku;
                    }).toList();
                });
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
        // 第10轮批次3：收货显式实收（receivedQty=qty），0/空不再代全收
        return new PurchaseOrderLineDto(null, skuId, batchNo, null, expiry, qty, qty, 120, 0, 1);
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
    void createSatellitePurchaseOrder_requiresReplenishmentWritePermission() {
        // M7（2026-12-29）：分仓下单补写权限，只读角色不得下单（权限码非 ops:* 而是补货写码）。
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
        when(skuCatalogRepository.findBySkuIds(any())).thenReturn(List.of(sku));

        var dto = service.createSatellitePurchaseOrder(40L, new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                "SUP-1", null, null, null, List.of(lineDto("SKU-A", null, null, 8))));
        assertEquals("WH-MINE", dto.warehouseId());
        org.mockito.Mockito.verify(permissionService)
                .requirePermission(40L, "merchant:replenishment:request");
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

    @Test
    void listSatellitePurchaseOrders_pendingApproval_carriesApprovalView() {
        // 2026-12-27 采购单 sweep：卫星列表此前不回填审批待办视图，
        // 小程序待审核单看不到节点/待处理人（运营分页列表一直有）。
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(40L);
        mine.setStatus("ACTIVE");
        when(warehouseRepository.findFirstActiveByManagerUserId(40L))
                .thenReturn(java.util.Optional.of(mine));

        PurchaseOrder pending = new PurchaseOrder();
        pending.setPurchaseOrderId(88L);
        pending.setSupplierId("SUP-1");
        pending.setWarehouseId("WH-MINE");
        pending.setStatus("PENDING_APPROVAL");
        var page = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<PurchaseOrder>(1, 50);
        page.setRecords(List.of(pending));
        page.setTotal(1);
        when(purchaseOrderRepository.searchPage(null, "WH-MINE", false, false, 0, 50))
                .thenReturn(page);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(88L))
                .thenReturn(List.of());
        when(approvalWorkflowService.pendingViewsForBiz(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(List.of("88")),
                org.mockito.ArgumentMatchers.eq(40L)))
                .thenReturn(java.util.Map.of("88",
                        new ApprovalWorkflowService.ApprovalPendingView(
                                "财务审批", false, List.of("张三"), 40L, true)));

        var orders = service.listSatellitePurchaseOrders(40L);

        assertEquals(1, orders.size());
        assertEquals("财务审批", orders.get(0).approvalCurrentNodeName());
        assertEquals(List.of("张三"), orders.get(0).approvalPendingAssigneeNames());
        assertEquals(Boolean.TRUE, orders.get(0).approvalSelfSubmitted());
    }

    @Test
    void listSatellitePurchaseOrders_mergesAllManagedWarehouses() {
        // 负责人管多仓时，第二仓的待收货单也要在商户端可见（此前只认第一仓，
        // 第二仓单无收货入口）。
        com.aicabinet.trade.domain.Warehouse first = new com.aicabinet.trade.domain.Warehouse();
        first.setWarehouseId("WH-A");
        first.setStatus("ACTIVE");
        com.aicabinet.trade.domain.Warehouse second = new com.aicabinet.trade.domain.Warehouse();
        second.setWarehouseId("WH-B");
        second.setStatus("ACTIVE");
        when(warehouseRepository.findActiveByManagerUserId(40L))
                .thenReturn(List.of(first, second));
        PurchaseOrder inB = new PurchaseOrder();
        inB.setPurchaseOrderId(9L);
        inB.setSupplierId("SUP-1");
        inB.setWarehouseId("WH-B");
        inB.setStatus("CREATED");
        inB.setCreatedAt(java.time.Instant.now());
        var pageA = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<PurchaseOrder>(1, 50);
        pageA.setRecords(List.of());
        var pageB = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<PurchaseOrder>(1, 50);
        pageB.setRecords(List.of(inB));
        when(purchaseOrderRepository.searchPage(null, "WH-A", false, false, 0, 50)).thenReturn(pageA);
        when(purchaseOrderRepository.searchPage(null, "WH-B", false, false, 0, 50)).thenReturn(pageB);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(9L))
                .thenReturn(List.of());
        when(approvalWorkflowService.pendingViewsForBiz(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(List.of()),
                org.mockito.ArgumentMatchers.eq(40L)))
                .thenReturn(java.util.Map.of());

        var orders = service.listSatellitePurchaseOrders(40L);

        assertEquals(1, orders.size());
        assertEquals(9L, orders.get(0).purchaseOrderId());
        assertEquals("WH-B", orders.get(0).warehouseId());
    }

    @Test
    void receiveSatellitePurchaseOrder_pendingApproval_rejectedNotReceivable() {
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setStatus("ACTIVE");
        when(warehouseRepository.findActiveByManagerUserId(40L)).thenReturn(List.of(mine));
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(9L);
        order.setWarehouseId("WH-MINE");
        order.setStatus("PENDING_APPROVAL");
        when(purchaseOrderRepository.findByIdForUpdate(9L)).thenReturn(java.util.Optional.of(order));

        assertThrows(ResponseStatusException.class, () -> service.receiveSatellitePurchaseOrder(
                40L, 9L, new com.aicabinet.common.dto.ReceivePurchaseOrderRequest(List.of(), null, null)));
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
    void createSatellitePurchaseOrder_replayIgnoresClientPackAndCostButRejectsBatchAndExpiryChanges() {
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
        // 落库的是服务端快照：目录价 4800 分/件、件装数 24（客户端首提带的上次价/旧件装数已被覆盖）
        stored.setPackQty(24);
        stored.setBatchNo("B1");
        stored.setExpiryDate(java.time.LocalDate.of(2027, 1, 1));
        stored.setUnitCostCents(4800);
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(777L)).thenReturn(List.of(stored));
        when(purchaseOrderRepository.findLatestByWarehouseIdAndRefNo("WH-MINE", "MP-REPLAY"))
                .thenReturn(java.util.Optional.of(original));
        // 客户端原样重试仍带上次价 4500 与旧件装数 1，与落库目录价 4800/快照 24 不等——
        // 两者皆服务端权威字段，不进指纹，必须回放而非误 409。
        var base = new com.aicabinet.common.dto.CreatePurchaseOrderRequest("SUP-1", null, "MP-REPLAY", null,
                List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B1", null,
                        java.time.LocalDate.of(2027, 1, 1), 8, 0, 4500, 0, 1)));
        var mutations = List.of(
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest("SUP-1", null, "MP-REPLAY", null,
                        List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B2", null,
                                java.time.LocalDate.of(2027, 1, 1), 8, 0, 4500, 0, 1))),
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest("SUP-1", null, "MP-REPLAY", null,
                        List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B1", null,
                                java.time.LocalDate.of(2027, 2, 1), 8, 0, 4500, 0, 1))));
        assertEquals(777L, service.createSatellitePurchaseOrder(40L, base).purchaseOrderId());
        // 仅改客户端 unitCostCents/packQty（皆不采信）同样回放，不冲突
        var clientOnlyChange = new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                "SUP-1", null, "MP-REPLAY", null,
                List.of(new com.aicabinet.common.dto.PurchaseOrderLineDto(null, "SKU-A", "B1", null,
                        java.time.LocalDate.of(2027, 1, 1), 8, 0, 1, 0, 99)));
        assertEquals(777L, service.createSatellitePurchaseOrder(40L, clientOnlyChange).purchaseOrderId());
        for (var mutation : mutations) {
            ResponseStatusException error = assertThrows(ResponseStatusException.class,
                    () -> service.createSatellitePurchaseOrder(40L, mutation));
            assertTrue(error.getReason().contains("内容与首次提交不一致"));
        }
    }

    /**
     * 全链口径（金额整数分）：目录 packQty=24、purchaseCostCents=4800 分/件。
     * 客户端带上次价 4500 与错误件装数 1 下单 1 件 → 服务端快照覆盖为 4800/24，
     * 合计 4800；收货库存 +24 支、批次成本 200 分/支、供应商应付 4800 分。
     */
    @Test
    void satellitePackQty24_catalogSnapshotThroughReceiveAndPayable() {
        stubActiveSupplier();
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        mine.setManagerUserId(40L);
        mine.setStatus("ACTIVE");
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(java.util.Optional.of(mine));
        when(warehouseRepository.findById("WH-MINE")).thenReturn(java.util.Optional.of(mine));
        when(warehouseService.hasAnyManager("WH-MINE")).thenReturn(true);

        com.aicabinet.trade.domain.SkuCatalog sku = new com.aicabinet.trade.domain.SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("整箱饮料");
        sku.setImageUrl("https://example.invalid/sku-a.png");
        sku.setUnit("瓶");
        sku.setStatus("ACTIVE");
        sku.setPackQty(24);
        sku.setPurchaseCostCents(4800);
        when(skuCatalogRepository.findAllByOrderBySkuIdAsc()).thenReturn(List.of(sku));
        when(skuCatalogRepository.findBySkuIds(any())).thenReturn(List.of(sku));

        // 目录口径：可选商品带每件价 4800 与件装数 24（合计按件计，不按支）
        var options = service.listSatelliteSkus(40L);
        assertEquals(1, options.size());
        assertEquals(4800, options.get(0).unitCostCents());
        assertEquals(24, options.get(0).packQty());
        assertEquals("整箱饮料", options.get(0).skuName());
        assertEquals("瓶", options.get(0).unit());

        java.util.List<PurchaseOrderLine> persistedLines = new java.util.ArrayList<>();
        when(purchaseOrderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> {
            PurchaseOrder order = inv.getArgument(0);
            if (order.getPurchaseOrderId() == null) {
                order.setPurchaseOrderId(888L);
            }
            return order;
        });
        when(purchaseOrderLineRepository.save(any(PurchaseOrderLine.class))).thenAnswer(inv -> {
            PurchaseOrderLine line = inv.getArgument(0);
            if (line.getLineId() == null) {
                line.setLineId(11L);
                persistedLines.add(line);
            }
            return line;
        });
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(888L))
                .thenAnswer(inv -> List.copyOf(persistedLines));

        java.time.LocalDate expiry = java.time.LocalDate.now().plusDays(90);
        var created = service.createSatellitePurchaseOrder(40L,
                new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                        "SUP-1", null, "MP-PACK24", null,
                        List.of(new PurchaseOrderLineDto(null, "SKU-A", "B1", null, expiry,
                                1, 0, 4500, 0, 1))));

        // 服务端快照覆盖客户端上次价/错误件装数；合计 = 1 件 × 4800 分/件
        assertEquals(1, persistedLines.size());
        assertEquals(24, persistedLines.get(0).getPackQty());
        assertEquals(4800, persistedLines.get(0).getUnitCostCents());
        assertEquals(4800L, created.lines().stream()
                .mapToLong(l -> (long) l.orderedQty() * l.unitCostCents()).sum());
        assertEquals(24, created.lines().get(0).packQty());
        assertEquals("整箱饮料", created.lines().get(0).skuName());
        assertEquals("https://example.invalid/sku-a.png", created.lines().get(0).imageUrl());
        assertEquals("瓶", created.lines().get(0).unit());

        // 审批通过后收货（状态推进由 review 路径覆盖，此处直接置 CREATED 走收货链）
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(888L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-MINE");
        order.setRefNo("MP-PACK24");
        order.setStatus("CREATED");
        when(purchaseOrderRepository.findByIdForUpdate(888L)).thenReturn(java.util.Optional.of(order));

        var received = service.receiveSatellitePurchaseOrder(40L, 888L,
                new com.aicabinet.common.dto.ReceivePurchaseOrderRequest(
                        List.of(new PurchaseOrderLineDto(11L, "SKU-A", "B1", null, expiry,
                                1, 1, 4500, 0, 1)), null, null));

        assertEquals("RECEIVED", received.status());
        assertEquals(1, received.lines().get(0).receivedQty());
        // 收货库存按支 +24，批次成本 4800/24=200 分/支
        var stockCaptor = org.mockito.ArgumentCaptor.forClass(
                WarehouseService.PurchaseReceiveCommand.class);
        verify(warehouseService).receivePurchaseStock(stockCaptor.capture());
        assertEquals("WH-MINE", stockCaptor.getValue().warehouseId());
        assertEquals(24, stockCaptor.getValue().qty());
        assertEquals(200, stockCaptor.getValue().unitCostCents());
        var allocationCaptor = org.mockito.ArgumentCaptor.forClass(
                com.aicabinet.trade.domain.PurchaseReceiveAllocation.class);
        verify(purchaseReceiveAllocationMapper).save(allocationCaptor.capture());
        assertEquals(24, allocationCaptor.getValue().getReceivedQty());
        // 应付按件计：1 件 × 4800 分/件（不是 24 支 × 4800）
        verify(supplierPayableService).recordReceive(
                org.mockito.ArgumentMatchers.eq(40L), any(PurchaseOrder.class),
                org.mockito.ArgumentMatchers.eq(4800L));
    }

    /** DTO 展示字段批量回填（一次点查）+ SKU 已删除回落 null + 旧构造兼容。 */
    @Test
    void getPurchaseOrder_lineDisplayFieldsBatchFilledAndDeletedSkuFallsBack() {
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(2L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-1");
        order.setStatus("CREATED");
        PurchaseOrderLine alive = new PurchaseOrderLine();
        alive.setLineId(21L);
        alive.setSkuId("SKU-A");
        alive.setOrderedQty(1);
        alive.setUnitCostCents(4800);
        alive.setPackQty(24);
        PurchaseOrderLine gone = new PurchaseOrderLine();
        gone.setLineId(22L);
        gone.setSkuId("SKU-GONE");
        gone.setOrderedQty(2);
        gone.setUnitCostCents(300);
        gone.setPackQty(1);
        when(purchaseOrderRepository.findById(2L)).thenReturn(java.util.Optional.of(order));
        when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(2L))
                .thenReturn(List.of(alive, gone));
        com.aicabinet.trade.domain.SkuCatalog sku = new com.aicabinet.trade.domain.SkuCatalog();
        sku.setSkuId("SKU-A");
        sku.setSkuName("整箱饮料");
        sku.setImageUrl("https://example.invalid/sku-a.png");
        sku.setUnit("瓶");
        // SKU-GONE 已删除：批量点查不返回该行
        when(skuCatalogRepository.findBySkuIds(any())).thenReturn(List.of(sku));

        var dto = service.getPurchaseOrder(1L, 2L);

        assertEquals("整箱饮料", dto.lines().get(0).skuName());
        assertEquals("https://example.invalid/sku-a.png", dto.lines().get(0).imageUrl());
        assertEquals("瓶", dto.lines().get(0).unit());
        assertEquals("SKU-GONE", dto.lines().get(1).skuId());
        assertEquals(null, dto.lines().get(1).skuName());
        assertEquals(null, dto.lines().get(1).imageUrl());
        assertEquals(null, dto.lines().get(1).unit());
        // 两行只批量查一次目录，防 N+1
        verify(skuCatalogRepository, org.mockito.Mockito.times(1)).findBySkuIds(any());
        // 兼容旧构造：展示字段为空
        var legacy = new PurchaseOrderLineDto(null, "SKU-A", null, null, null, 1, 0, 4800, 0, 24);
        assertEquals(null, legacy.skuName());
        assertEquals(null, legacy.imageUrl());
        assertEquals(null, legacy.unit());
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
        org.mockito.Mockito.verify(permissionService)
                .requirePermission(40L, "merchant:replenishment:request");
    }

    @Test
    void receivePurchaseOrder_withoutBatch_rejectedWithChineseMessage() {
        PurchaseOrder order = new PurchaseOrder();
        order.setPurchaseOrderId(1L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-1");
        order.setStatus("CREATED");
        // 收货先读快照过仓范围再抢单锁
        when(purchaseOrderRepository.findById(1L)).thenReturn(java.util.Optional.of(order));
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
        when(purchaseOrderRepository.findById(1L)).thenReturn(java.util.Optional.of(order));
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
        when(purchaseOrderRepository.findById(1L)).thenReturn(java.util.Optional.of(order));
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
                org.mockito.ArgumentMatchers.eq("9"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq(false));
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

    private PurchaseOrder orderWithStatus(String status, int receivedQty, int returnedQty) {
        PurchaseOrder order = pendingOrder();
        order.setStatus(status);
        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setSkuId("SKU-A");
        line.setOrderedQty(10);
        line.setReceivedQty(receivedQty);
        line.setReturnedQty(returnedQty);
        org.mockito.Mockito.lenient()
                .when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(9L))
                .thenReturn(List.of(line));
        when(purchaseOrderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(order));
        return order;
    }

    @Test
    void cancelPurchaseOrder_pendingApproval_cancelsApprovalAndAudits() {
        orderWithStatus("PENDING_APPROVAL", 0, 0);
        // 接缝审查（第10轮）：cancelPending 改 boolean，mock 默认 false=已批准会误拦作废
        when(approvalWorkflowService.cancelPending(1L, "PURCHASE_ORDER", "9", "供应商缺货"))
                .thenReturn(true);
        when(purchaseOrderRepository.cancelIfStatus(9L, "PENDING_APPROVAL")).thenReturn(1);

        var dto = service.cancelPurchaseOrder(1L, 9L, "供应商缺货");

        assertEquals("CANCELLED", dto.status());
        verify(approvalWorkflowService).cancelPending(1L, "PURCHASE_ORDER", "9", "供应商缺货");
        verify(auditService).appendLog(1L, "PURCHASE_ORDER_CANCEL", "PURCHASE_ORDER", "9",
                "from=PENDING_APPROVAL,reason=供应商缺货");
        verify(permissionService).requirePermission(1L, "ops:procurement:edit");
    }

    @Test
    void cancelPurchaseOrder_created_doesNotTouchApprovedInstance() {
        orderWithStatus("CREATED", 0, 0);
        when(purchaseOrderRepository.cancelIfStatus(9L, "CREATED")).thenReturn(1);

        var dto = service.cancelPurchaseOrder(1L, 9L, "下错单");

        assertEquals("CANCELLED", dto.status());
        org.mockito.Mockito.verify(approvalWorkflowService, org.mockito.Mockito.never())
                .cancelPending(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(auditService).appendLog(1L, "PURCHASE_ORDER_CANCEL", "PURCHASE_ORDER", "9",
                "from=CREATED,reason=下错单");
    }

    @Test
    void cancelPurchaseOrder_alreadyCancelled_idempotentNoDuplicateAudit() {
        orderWithStatus("CANCELLED", 0, 0);

        var dto = service.cancelPurchaseOrder(1L, 9L, "重复作废");

        assertEquals("CANCELLED", dto.status());
        org.mockito.Mockito.verify(purchaseOrderRepository, org.mockito.Mockito.never())
                .cancelIfStatus(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(auditService, org.mockito.Mockito.never())
                .appendLog(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
    }

    @Test
    void cancelPurchaseOrder_receivedPartialOrRejected_conflict() {
        for (String status : List.of("PARTIAL_RECEIVED", "RECEIVED", "REJECTED")) {
            orderWithStatus(status, "REJECTED".equals(status) ? 0 : 5, 0);
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> service.cancelPurchaseOrder(1L, 9L, "作废"));
            assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode(), status);
        }
        org.mockito.Mockito.verify(purchaseOrderRepository, org.mockito.Mockito.never())
                .cancelIfStatus(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void cancelPurchaseOrder_createdButLineReceived_conflict() {
        // 状态未推进但行已有收货量（数据不一致/并发收货）：行级守卫兜底，不得作废吞库存
        orderWithStatus("CREATED", 3, 0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancelPurchaseOrder(1L, 9L, "作废"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        org.mockito.Mockito.verify(purchaseOrderRepository, org.mockito.Mockito.never())
                .cancelIfStatus(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void cancelPurchaseOrder_missingReason_badRequest() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancelPurchaseOrder(1L, 9L, "  "));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }

    @Test
    void createSatellitePurchaseOrder_replayCancelledRefNo_conflict() {
        com.aicabinet.trade.domain.Warehouse mine = new com.aicabinet.trade.domain.Warehouse();
        mine.setWarehouseId("WH-MINE");
        when(warehouseRepository.findFirstActiveByManagerUserId(40L)).thenReturn(Optional.of(mine));
        PurchaseOrder cancelled = new PurchaseOrder();
        cancelled.setPurchaseOrderId(888L);
        cancelled.setSupplierId("SUP-1");
        cancelled.setWarehouseId("WH-MINE");
        cancelled.setRefNo("MP-CANCELLED");
        cancelled.setStatus("CANCELLED");
        when(purchaseOrderRepository.findLatestByWarehouseIdAndRefNo("WH-MINE", "MP-CANCELLED"))
                .thenReturn(Optional.of(cancelled));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createSatellitePurchaseOrder(40L,
                        new com.aicabinet.common.dto.CreatePurchaseOrderRequest(
                                "SUP-1", null, "MP-CANCELLED", null,
                                List.of(lineDto("SKU-A", null, null, 8)))));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("作废"));
    }

    private com.aicabinet.trade.domain.Supplier existingSupplier() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                com.aicabinet.trade.domain.Supplier.class);
        var supplier = new com.aicabinet.trade.domain.Supplier();
        supplier.setSupplierId("SUP-1");
        supplier.setSupplierName("旧名");
        supplier.setStatus("INACTIVE");
        supplier.setPaymentTermsDays(60);
        supplier.setCreditLimitCents(500_000L);
        when(supplierRepository.findById("SUP-1")).thenReturn(Optional.of(supplier));
        org.mockito.Mockito.lenient().when(supplierRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        return supplier;
    }

    private static com.aicabinet.common.dto.SupplierDto supplierRequest(
            String status, Integer paymentTermsDays, Long creditLimitCents) {
        return new com.aicabinet.common.dto.SupplierDto(
                "SUP-1", "新名", null, null, status, paymentTermsDays, creditLimitCents,
                null, null, null, null, null, null);
    }

    @Test
    void upsertSupplier_csvStyleOmittedTerms_keepsExisting() {
        var supplier = existingSupplier();

        // CSV 导入形态：不带账期/额度/状态（null），不得重置账期 30、清额度、复活状态
        var dto = service.upsertSupplier(1L, supplierRequest(null, null, null));

        assertEquals(60, supplier.getPaymentTermsDays());
        assertEquals(500_000L, supplier.getCreditLimitCents());
        assertEquals("INACTIVE", supplier.getStatus());
        assertEquals(60, dto.paymentTermsDays());
        assertEquals(500_000L, dto.creditLimitCents());
    }

    @Test
    void upsertSupplier_invalidStatus_badRequest() {
        existingSupplier();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsertSupplier(1L, supplierRequest("ENABLED", null, null)));

        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(supplierRepository, org.mockito.Mockito.never()).save(any());
    }
}

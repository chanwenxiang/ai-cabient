package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AdjustStocktakeRequest;
import com.aicabinet.common.dto.CreateStocktakeRequest;
import com.aicabinet.common.dto.UpdateStocktakeLineRequest;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseInventory;
import com.aicabinet.trade.domain.WarehouseStocktake;
import com.aicabinet.trade.domain.WarehouseStocktakeLine;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseInventoryMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeLineMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WarehouseStocktakeServiceTest {

    @Mock private PermissionService permissionService;
    @Mock private WarehouseStocktakeMapper stocktakeRepository;
    @Mock private WarehouseStocktakeLineMapper lineRepository;
    @Mock private WarehouseMapper warehouseRepository;
    @Mock private WarehouseInventoryMapper inventoryRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseBinMapper binRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseBinStockMapper binStockRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private WarehouseService warehouseService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private com.aicabinet.trade.mapper.InventoryWriteOffMapper writeOffRepository;

    private WarehouseStocktakeService service;

    @BeforeEach
    void setUp() {
        service = new WarehouseStocktakeService(permissionService, stocktakeRepository,
                lineRepository, warehouseRepository, inventoryRepository,
                binRepository, binStockRepository, skuCatalogRepository,
                warehouseService, approvalWorkflowService, distributedLockService, writeOffRepository, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        lenient().when(distributedLockService.tryLock(any(), eq(60L), eq(5L))).thenReturn(true);
        org.mockito.Mockito.lenient().when(warehouseService.pushdownWarehouseIds(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        org.mockito.Mockito.lenient().when(warehouseService.pushdownWarehouseIds(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        // V636：默认差异小额自过（单位成本 ¥10），大额用例在用例内改桩。
        lenient().when(skuCatalogRepository.selectBatchIds(any()))
                .thenAnswer(a -> {
                    java.util.Collection<String> ids = a.getArgument(0);
                    // 容错：mock 默认/空参调用（ids=null）返回空集，不掩盖真实空集语义
                    if (ids == null || ids.isEmpty()) {
                        return List.of();
                    }
                    return ids.stream().map(id -> sku(id, 1000)).toList();
                });
        lenient().when(approvalWorkflowService.startRequiredNewTx(
                eq(WarehouseStocktakeService.BIZ_STOCKTAKE_DIFF), eq("1"), any(), any(), any()))
                .thenReturn(true);
        // 第10轮批次3：差异审批金额走批次实际成本解析（warehouseService 被 mock），
        // 这里按 SKU 采购价×数量对齐默认成本口径，大额用例覆盖 selectBatchIds 后自动联动。
        lenient().when(warehouseService.resolveBatchCostCents(
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(a -> {
                    String skuId = a.getArgument(1);
                    int qty = a.getArgument(3);
                    List<SkuCatalog> skus = skuCatalogRepository.selectBatchIds(List.of(skuId));
                    SkuCatalog s = skus == null || skus.isEmpty() ? null : skus.get(0);
                    Integer unit = s == null ? null : s.unitCostPerPieceCents();
                    return unit == null ? null : (long) unit * qty;
                });
    }

    @Test
    void create_shouldSplitStocktakeLinesByBinAndKeepUnallocatedReadOnly() {
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(warehouse()));
        when(inventoryRepository.findByWarehouseIdOrderByExpiryDateAsc("WH-001"))
                .thenReturn(List.of(inventory("SKU-A", "B1", 10)));
        com.aicabinet.trade.domain.WarehouseBinStock binA = binStock(1L, 4);
        com.aicabinet.trade.domain.WarehouseBinStock binB = binStock(2L, 2);
        when(binStockRepository.findByWarehouseIdAndSkuIdAndBatchNo("WH-001", "SKU-A", "B1"))
                .thenReturn(List.of(binA, binB));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));
        stubInMemoryLines();

        var dto = service.create(1L, new CreateStocktakeRequest("WH-001", "OPEN", null));

        assertEquals(10, dto.bookQty());
        assertEquals(3, dto.lines().size());
        assertEquals(1L, dto.lines().get(0).binId());
        assertEquals(2L, dto.lines().get(1).binId());
        assertNull(dto.lines().get(2).binId());
        assertEquals(4, dto.lines().get(0).bookQty());
        assertEquals(2, dto.lines().get(1).bookQty());
        assertEquals(4, dto.lines().get(2).bookQty());
    }

    private static com.aicabinet.trade.domain.WarehouseBinStock binStock(long binId, int qty) {
        com.aicabinet.trade.domain.WarehouseBinStock row = new com.aicabinet.trade.domain.WarehouseBinStock();
        row.setBinId(binId);
        row.setSkuId("SKU-A");
        row.setBatchNo("B1");
        row.setQuantity(qty);
        return row;
    }

    @Test
    void create_shouldPrefillCountedInOpenMode() {
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(warehouse()));
        when(inventoryRepository.findByWarehouseIdOrderByExpiryDateAsc("WH-001"))
                .thenReturn(List.of(inventory("SKU-A", "B1", 12)));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));
        stubInMemoryLines();

        var dto = service.create(1L, new CreateStocktakeRequest("WH-001", "OPEN", null));

        assertEquals("OPEN", dto.mode());
        assertEquals(12, dto.bookQty());
        assertEquals(12, dto.countedQty());
        assertEquals(1, dto.lines().size());
        assertEquals(Integer.valueOf(12), dto.lines().get(0).countedQty());
        assertEquals("PENDING", dto.lines().get(0).status());
        // 业务单号可读格式 PDyyyyMMdd-NNN（2026-10-28 起；此前是 BizIds 的 22 位纯数字）
        assertTrue(dto.stocktakeNo() != null && dto.stocktakeNo().matches("PD\\d{8}-\\d{3}"),
                "stocktakeNo should be PDyyyyMMdd-NNN, was: " + dto.stocktakeNo());
        verify(permissionService).requirePermission(1L, "ops:warehouse:edit");
    }

    @Test
    void create_shouldKeepCountBlankInBlindMode() {
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(warehouse()));
        when(inventoryRepository.findByWarehouseIdOrderByExpiryDateAsc("WH-001"))
                .thenReturn(List.of(inventory("SKU-A", "B1", 12)));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));
        stubInMemoryLines();

        var dto = service.create(1L, new CreateStocktakeRequest("WH-001", "BLIND", null));

        assertEquals("BLIND", dto.mode());
        // 盲盘未完成前账面不下发（防照抄账面），完成/揭示后才返回
        assertNull(dto.bookQty());
        assertEquals(0, dto.countedQty());
        assertNull(dto.lines().get(0).countedQty());
        assertNull(dto.lines().get(0).bookQty());
    }

    @Test
    void updateLine_shouldMarkDiffAndMoveToInProgress() {
        WarehouseStocktake st = stocktake("DRAFT");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, null, "PENDING");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findById(1L)).thenReturn(Optional.of(line));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.updateLine(1L, 1L, 1L, new UpdateStocktakeLineRequest(7, null, null));

        assertEquals("DIFF", dto.status());
        assertEquals(-3, dto.diffQty());
        assertEquals("IN_PROGRESS", st.getStatus());
        assertEquals(-3, st.getDiffQty());
        assertEquals(1, st.getDiffLineCount());
    }

    @Test
    void updateLine_shouldExplicitlyClearStaleDiffReason() {
        WarehouseStocktake st = stocktake("IN_PROGRESS");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setDiffReason("DAMAGED");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findById(1L)).thenReturn(Optional.of(line));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.updateLine(1L, 1L, 1L, new UpdateStocktakeLineRequest(10, null, null));

        assertNull(line.getDiffReason());
        // 显式全字段更新（含 null 原因），不再靠 updateById + 单独清原因
        verify(lineRepository).updateLineFields(1L, 10, 0, "MATCHED", null, null);
    }

    @Test
    void updateLine_shouldExplicitlyClearCountedQtyAndKeepNotes() {
        WarehouseStocktake st = stocktake("IN_PROGRESS");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setDiffReason("NORMAL_SHRINKAGE");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findById(1L)).thenReturn(Optional.of(line));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.updateLine(1L, 1L, 1L,
                new UpdateStocktakeLineRequest(null, "复核中", "NORMAL_SHRINKAGE"));

        assertNull(dto.countedQty());
        assertEquals(0, dto.diffQty());
        assertEquals("PENDING", dto.status());
        assertNull(line.getDiffReason());
        verify(lineRepository).updateLineFields(1L, null, 0, "PENDING", "复核中", null);
    }

    @Test
    void create_zeroStock_createsEmptyDraftForSurplusLines() {
        // 零库存仓允许建单补盘盈行（账外实物盘入入口）；零量批次不生成盘点行。
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(warehouse()));
        when(inventoryRepository.findByWarehouseIdOrderByExpiryDateAsc("WH-001"))
                .thenReturn(List.of(inventory("SKU-A", "B1", 0)));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));
        // 零量批次不生成行、lineRepository.save 永不触发：只桩实际用到的回查，
        // 不用 stubInMemoryLines（其 save 桩在此用例为 unnecessary stubbing）。
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(any())).thenReturn(List.of());

        var dto = service.create(1L, new CreateStocktakeRequest("WH-001", "OPEN", null));

        assertEquals("DRAFT", dto.status());
        assertEquals(0, dto.bookQty());
        assertEquals(0, dto.countedQty());
        assertTrue(dto.lines().isEmpty());
        verify(lineRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void complete_emptyLines_rejectedWithChineseHint() {
        WarehouseStocktake st = stocktake("DRAFT");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of());

        var ex = assertThrows(ResponseStatusException.class, () -> service.complete(1L, 1L));

        assertTrue(String.valueOf(ex.getReason()).contains("没有盘点明细"));
    }

    @Test
    void complete_shouldRejectWhenLineNotCounted() {
        WarehouseStocktake st = stocktake("IN_PROGRESS");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, null, "PENDING");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));

        assertThrows(ResponseStatusException.class, () -> service.complete(1L, 1L));
    }

    @Test
    void complete_shouldFinalizeDiff() {
        WarehouseStocktake st = stocktake("IN_PROGRESS");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "PENDING");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.complete(1L, 1L);

        assertEquals("COMPLETED", st.getStatus());
        assertEquals("DIFF", line.getStatus());
        assertEquals(-3, dto.diffQty());
        assertEquals(1, dto.diffLineCount());
    }

    @Test
    void adjust_shouldApplyWarehouseAdjustment() {
        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setBinId(5L);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.adjust(1L, 1L, null);

        verify(warehouseService).adjustStocktake(new WarehouseService.StocktakeAdjustCommand(
                "WH-001", new WarehouseService.LotSpec("SKU-A", "B1", null, null),
                7, 5L, 1L, 1L, line.getDiffReason(), line.getBookQty()));
        assertEquals("ADJUSTED", line.getStatus());
        assertEquals("ADJUSTED", st.getStatus());
        assertEquals(0, dto.diffLineCount());
        // 仓库盘亏落 write_off：未申报责任方 UNDETERMINED 待判定（不进待索赔），
        // 索赔额先按成本 3×1000 分落账、分类 SHRINKAGE，认定后即进清单
        org.mockito.ArgumentCaptor<com.aicabinet.trade.domain.InventoryWriteOff> wo =
                org.mockito.ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).insert(wo.capture());
        assertEquals("WH-001", wo.getValue().getWarehouseId());
        assertEquals(3, wo.getValue().getQuantity());
        assertEquals("UNDETERMINED", wo.getValue().getResponsibleParty());
        assertEquals(3000, wo.getValue().getCostCents());
        assertEquals(3000L, wo.getValue().getClaimAmountCents());
        assertEquals("SHRINKAGE", wo.getValue().getReasonCategory());
    }

    @Test
    void adjust_shouldRejectBeforeComplete() {
        WarehouseStocktake st = stocktake("DRAFT");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));

        assertThrows(ResponseStatusException.class,
                () -> service.adjust(1L, 1L, new AdjustStocktakeRequest(List.of(1L))));
    }

    /** 3-2：申报直营线长责任方 ⇒ write_off 责任方 LINE_LEADER、索赔额=成本，进待索赔口径。 */
    @Test
    void adjust_declaredLineLeaderPartyLandsOnWriteOff() {
        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.adjust(1L, 1L, new AdjustStocktakeRequest(null, null, "line_leader"));

        org.mockito.ArgumentCaptor<com.aicabinet.trade.domain.InventoryWriteOff> wo =
                org.mockito.ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).insert(wo.capture());
        assertEquals("LINE_LEADER", wo.getValue().getResponsibleParty());
        assertEquals(3000L, wo.getValue().getClaimAmountCents());
    }

    /** V658：直营仓未申报 ⇒ 自动判定线长承担，write_off 带线长编号可追溯。 */
    @Test
    void adjust_directWarehouseAutoDeterminesLineLeader() {
        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        Warehouse wh = warehouse();
        wh.setOperationMode("DIRECT");
        wh.setLineLeaderUserId(42L);
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(wh));
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.adjust(1L, 1L, null);

        org.mockito.ArgumentCaptor<com.aicabinet.trade.domain.InventoryWriteOff> wo =
                org.mockito.ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).insert(wo.capture());
        assertEquals("LINE_LEADER", wo.getValue().getResponsibleParty());
        assertTrue(wo.getValue().getReason().contains("lineLeaderUserId=42"));
        assertEquals("LINE_LEADER", dto.autoLossResponsibleParty());
        assertEquals(42L, dto.lossLineLeaderUserId());
    }

    /** V658：非自营仓未申报 ⇒ 自动判定商户承担，write_off 带商户编号。 */
    @Test
    void adjust_nonDirectWarehouseAutoDeterminesMerchant() {
        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        Warehouse wh = warehouse();
        wh.setOperationMode("NON_DIRECT");
        wh.setMerchantId("M-001");
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(wh));
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.adjust(1L, 1L, new AdjustStocktakeRequest(null, null, "MERCHANT"));

        org.mockito.ArgumentCaptor<com.aicabinet.trade.domain.InventoryWriteOff> wo =
                org.mockito.ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).insert(wo.capture());
        assertEquals("MERCHANT", wo.getValue().getResponsibleParty());
        assertTrue(wo.getValue().getReason().contains("merchantId=M-001"));
        assertEquals("M-001", dto.lossMerchantId());
    }

    /** V658：申报与自动判定冲突 ⇒ 400，库存不动、不发起审批（防损失转嫁）。 */
    @Test
    void adjust_declaredPartyConflictingWithAutoRejected() {
        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        Warehouse wh = warehouse();
        wh.setOperationMode("DIRECT");
        wh.setLineLeaderUserId(42L);
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(wh));
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adjust(1L, 1L, new AdjustStocktakeRequest(null, null, "MERCHANT")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(warehouseService, org.mockito.Mockito.never())
                .adjustStocktake(org.mockito.ArgumentMatchers.any());
        verify(approvalWorkflowService, org.mockito.Mockito.never())
                .startRequiredNewTx(any(), any(), any(), any(), any());
        verify(writeOffRepository, org.mockito.Mockito.never()).insert(any());
    }

    /** 3-2：盘亏行无原因且过账未补录 ⇒ 400，库存不动、不发起审批。 */
    @Test
    void adjust_lossWithoutReasonRejectedBeforeApproval() {
        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setDiffReason(null);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adjust(1L, 1L, new AdjustStocktakeRequest(null, null, "MERCHANT")));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(warehouseService, org.mockito.Mockito.never())
                .adjustStocktake(org.mockito.ArgumentMatchers.any());
        verify(approvalWorkflowService, org.mockito.Mockito.never())
                .startRequiredNewTx(any(), any(), any(), any(), any());
    }

    /** 3-2：责任方未知值 400 不静默落库；补录原因可救存量无原因行。 */
    @Test
    void adjust_unknownPartyRejectedAndDeclaredReasonBackfills() {
        assertThrows(ResponseStatusException.class,
                () -> WarehouseStocktakeService.normalizeLossResponsibleParty("SUPPLIER"));
        assertEquals("MERCHANT", WarehouseStocktakeService.normalizeLossResponsibleParty(" merchant "));
        assertEquals("UNDETERMINED", WarehouseStocktakeService.normalizeLossResponsibleParty(null));

        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setDiffReason(null);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.adjust(1L, 1L,
                new AdjustStocktakeRequest(null, "SUSPECTED_THEFT", "MERCHANT"));

        assertEquals("SUSPECTED_THEFT", line.getDiffReason());
        assertEquals("ADJUSTED", st.getStatus());
    }

    // ── V636：盘点差异金额审批（替代 P1-29 无条件第二人过账）──

    /** 小额差异（3 件 × ¥10 = ¥30 ≤ ¥500）录入人本人可过账，发起须带金额+申请人。 */
    @Test
    void adjust_smallDiffCompleterSelfPassesWithAmount() {
        WarehouseStocktake st = stocktake("COMPLETED");
        st.setCompletedBy(1L);
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setBinId(5L);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.adjust(1L, 1L, null);

        verify(approvalWorkflowService).startRequiredNewTx(
                eq(WarehouseStocktakeService.BIZ_STOCKTAKE_DIFF), eq("1"), eq(1L),
                org.mockito.ArgumentMatchers.anyString(), eq(3000L));
        assertEquals("ADJUSTED", st.getStatus());
    }

    /** 大额差异（3 件 × ¥200 = ¥600 > ¥500）未批准 ⇒ 409 且库存不动。 */
    @Test
    void adjust_largeDiffPendingApprovalRejectsPosting() {
        WarehouseStocktake st = stocktake("COMPLETED");
        st.setCompletedBy(1L);
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setBinId(5L);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(skuCatalogRepository.selectBatchIds(any()))
                .thenReturn(List.of(sku("SKU-A", 20000)));
        when(approvalWorkflowService.startRequiredNewTx(
                eq(WarehouseStocktakeService.BIZ_STOCKTAKE_DIFF), eq("1"), any(), any(), any()))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adjust(2L, 1L, null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(approvalWorkflowService).startRequiredNewTx(
                eq(WarehouseStocktakeService.BIZ_STOCKTAKE_DIFF), eq("1"), eq(1L),
                org.mockito.ArgumentMatchers.anyString(), eq(60000L));
        verify(warehouseService, org.mockito.Mockito.never())
                .adjustStocktake(org.mockito.ArgumentMatchers.any());
    }

    /** 分批勾选过账：审批金额按整单未过账差异计，防拆单绕大额审批。 */
    @Test
    void adjust_partialSelectionAmountCoversWholeStocktake() {
        WarehouseStocktake st = stocktake("COMPLETED");
        st.setCompletedBy(1L);
        WarehouseStocktakeLine first = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        WarehouseStocktakeLine second = line(st, "SKU-B", "B2", 10, 8, "DIFF");
        second.setLineId(2L);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L))
                .thenReturn(List.of(first, second));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.adjust(1L, 1L, new AdjustStocktakeRequest(List.of(1L)));

        // 整单 (3+2) 件 × ¥10 = 5000 分，而非勾选行 3000 分
        verify(approvalWorkflowService).startRequiredNewTx(
                eq(WarehouseStocktakeService.BIZ_STOCKTAKE_DIFF), eq("1"), eq(1L),
                org.mockito.ArgumentMatchers.anyString(), eq(5000L));
        verify(warehouseService, org.mockito.Mockito.times(1))
                .adjustStocktake(org.mockito.ArgumentMatchers.any());
    }

    /** 经理审批只推进审批实例，不直接落库存。 */
    @Test
    void reviewDiffApproval_dispatchesToWorkflow() {
        WarehouseStocktake st = stocktake("COMPLETED");
        when(stocktakeRepository.findById(1L)).thenReturn(Optional.of(st));

        service.reviewDiffApproval(9L, 1L, true, "同意", false);
        service.reviewDiffApproval(9L, 1L, false, "驳回", false);

        verify(approvalWorkflowService).completeApproved(9L,
                WarehouseStocktakeService.BIZ_STOCKTAKE_DIFF, "1", "同意", false);
        verify(approvalWorkflowService).completeRejected(9L,
                WarehouseStocktakeService.BIZ_STOCKTAKE_DIFF, "1", "驳回", false);
        verify(warehouseService, org.mockito.Mockito.never())
                .adjustStocktake(org.mockito.ArgumentMatchers.any());
        // L-07：审批授权对齐收件箱口径（warehouse:edit 或 approval:list），
        // 不再用只读码 ops:warehouse:list 把关审批动作。
        verify(permissionService, org.mockito.Mockito.times(2))
                .requireAnyPermission(9L, "ops:warehouse:edit", "ops:approval:list");
        verify(permissionService, org.mockito.Mockito.never())
                .requirePermission(9L, "ops:warehouse:list");
    }

    /** 第二人过账 ⇒ 通过，并留下 approved_by / approved_at 痕迹。 */
    @Test
    void adjust_allowsSecondOperatorAndRecordsApprover() {
        WarehouseStocktake st = stocktake("COMPLETED");
        st.setCompletedBy(1L);
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setBinId(5L);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.adjust(2L, 1L, null);

        assertEquals(2L, st.getApprovedBy());
        org.junit.jupiter.api.Assertions.assertNotNull(st.getApprovedAt());
        assertEquals("ADJUSTED", st.getStatus());
    }

    /** 存量单 completed_by 为 null（V549 之前的历史数据）⇒ 允许任何人补过账，不把老单卡死。 */
    @Test
    void adjust_allowsLegacyCompletedWithoutCompleter() {
        WarehouseStocktake st = stocktake("COMPLETED");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, 7, "DIFF");
        line.setBinId(5L);
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.adjust(1L, 1L, null);

        assertEquals("ADJUSTED", st.getStatus());
        assertEquals(1L, st.getApprovedBy());
    }

    @Test
    void cancel_shouldRejectNonDraft() {
        WarehouseStocktake st = stocktake("COMPLETED");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));

        assertThrows(ResponseStatusException.class, () -> service.cancel(1L, 1L));
    }

    @Test
    void cancel_shouldAllowInProgress() {
        WarehouseStocktake st = stocktake("IN_PROGRESS");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));
        lenient().when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of());

        var dto = service.cancel(1L, 1L);

        assertEquals("CANCELLED", dto.status());
    }

    // ── V349 分仓负责人通道：商户小程序盘点复用整仓流程 ──

    @Test
    void create_shouldBypassOpsPermForWarehouseManager() {
        // V412：负责人判据走 warehouse_manager 集合（WarehouseService.isManagedBy），
        // 不再读 warehouse.manager_user_id 单值派生列。
        when(warehouseService.isManagedBy(77L, "WH-001")).thenReturn(true);
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(warehouse()));
        when(inventoryRepository.findByWarehouseIdOrderByExpiryDateAsc("WH-001"))
                .thenReturn(List.of(inventory("SKU-A", "B1", 12)));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));
        stubInMemoryLines();

        var dto = service.create(77L, new CreateStocktakeRequest("WH-001", "OPEN", null));

        assertEquals("OPEN", dto.mode());
        verify(permissionService, org.mockito.Mockito.never())
                .requirePermission(any(), any());
    }

    @Test
    void create_shouldRejectNonManagerWithoutOpsPerm() {
        // 88L 不在 warehouse_manager 集合（mock 默认 false）⇒ 落到 ops 权限闸门
        org.mockito.Mockito.doThrow(new ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "denied"))
                .when(permissionService).requirePermission(88L, "ops:warehouse:edit");

        assertThrows(ResponseStatusException.class,
                () -> service.create(88L, new CreateStocktakeRequest("WH-001", "OPEN", null)));
    }

    @Test
    void updateLine_shouldBypassOpsPermForWarehouseManager() {
        when(warehouseService.isManagedBy(77L, "WH-001")).thenReturn(true);
        WarehouseStocktake st = stocktake("DRAFT");
        WarehouseStocktakeLine line = line(st, "SKU-A", "B1", 10, null, "PENDING");
        when(stocktakeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(st));
        when(lineRepository.findById(1L)).thenReturn(Optional.of(line));
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(1L)).thenReturn(List.of(line));
        when(stocktakeRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.updateLine(77L, 1L, 1L, new UpdateStocktakeLineRequest(7, null, null));

        assertEquals("DIFF", dto.status());
        verify(permissionService, org.mockito.Mockito.never())
                .requirePermission(any(), any());
    }

    private static SkuCatalog sku(String skuId, int purchaseCostCents) {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId(skuId);
        sku.setSkuName(skuId);
        sku.setPriceCents(purchaseCostCents);
        sku.setPurchaseCostCents(purchaseCostCents);
        return sku;
    }

    private static Warehouse warehouse() {
        Warehouse w = new Warehouse();
        w.setWarehouseId("WH-001");
        w.setWarehouseName("主仓");
        return w;
    }

    private static WarehouseInventory inventory(String skuId, String batchNo, int qty) {
        WarehouseInventory inv = new WarehouseInventory();
        inv.setWarehouseId("WH-001");
        inv.setSkuId(skuId);
        inv.setBatchNo(batchNo);
        inv.setProductionDate(LocalDate.now().minusDays(3));
        inv.setExpiryDate(LocalDate.now().plusDays(60));
        inv.setQuantity(qty);
        return inv;
    }

    private static WarehouseStocktake stocktake(String status) {
        WarehouseStocktake st = new WarehouseStocktake();
        st.setStocktakeId(1L);
        st.setStocktakeNo("STK20260809-ABC123");
        st.setWarehouseId("WH-001");
        st.setMode("OPEN");
        st.setStatus(status);
        return st;
    }

    private void stubInMemoryLines() {
        List<WarehouseStocktakeLine> saved = new ArrayList<>();
        when(lineRepository.save(any())).thenAnswer(a -> {
            WarehouseStocktakeLine l = a.getArgument(0);
            saved.add(l);
            return l;
        });
        when(lineRepository.findByStocktakeIdOrderByLineIdAsc(any()))
                .thenAnswer(a -> saved);
    }

    private static WarehouseStocktakeLine line(WarehouseStocktake st, String skuId,
                                               String batchNo, int book, Integer counted,
                                               String status) {
        WarehouseStocktakeLine l = new WarehouseStocktakeLine();
        l.setLineId(1L);
        l.setStocktakeId(st.getStocktakeId());
        l.setBinId(5L);
        l.setSkuId(skuId);
        l.setBatchNo(batchNo);
        l.setBookQty(book);
        l.setCountedQty(counted);
        l.setDiffQty(counted == null ? 0 : counted - book);
        // 3-2：盘亏过账强制原因，夹具默认给合法盘亏/盘盈分类
        l.setDiffReason(l.getDiffQty() < 0 ? "NORMAL_SHRINKAGE"
                : l.getDiffQty() > 0 ? "MISENTRY_GAIN" : null);
        l.setStatus(status);
        return l;
    }

    /**
     * P1-29（2026-12-05）：合并动作「完成并过账」已下线——同一账号自审自批，且失败时整事务回滚
     * 会让用户以为「完成也没生效」。现在只回 410 Gone（M-22：永久下线非权限不足）+ 正确操作路径。
     */
    @Test
    void completeAndAdjust_isOfflineForDualReview() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.completeAndAdjust(1L, 1L));

        assertEquals(HttpStatus.GONE, ex.getStatusCode());
        assertTrue(String.valueOf(ex.getReason()).contains("复盘调整"), String.valueOf(ex.getReason()));
        // 不得产生任何副作用
        verify(warehouseService, org.mockito.Mockito.never())
                .adjustStocktake(org.mockito.ArgumentMatchers.any());
    }
}

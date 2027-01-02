package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.InventoryAdjustment;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.InventoryAdjustmentMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryAdjustmentServiceTest {

    private static final String DEV = "EG-DOOR-1";
    private static final String SKU = "100012";
    private static final String DOC = "IA-DOC-1";

    @Mock private InventoryAdjustmentMapper adjustmentRepository;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private AdminAuditService auditService;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private com.aicabinet.trade.mapper.DeviceSkuInventoryMapper inventoryRepository;
    @Mock private com.aicabinet.trade.mapper.InventoryWriteOffMapper writeOffRepository;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DistributedLockService distributedLockService;

    private InventoryAdjustmentService service;

    @BeforeEach
    void setUp() {
        service = new InventoryAdjustmentService(adjustmentRepository, inventoryLotService,
                approvalWorkflowService, auditService, skuCatalogRepository, merchantScopeService,
                inventoryRepository, writeOffRepository, opsExceptionService, distributedLockService);
        // 批次B 日累计锁改为 (String, long, long)：anyInt() 不匹配 Long 实参
        lenient().when(distributedLockService.tryLock(anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(true);
        lenient().when(writeOffRepository.save(any(
                        com.aicabinet.trade.domain.InventoryWriteOff.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(writeOffRepository.sumCostCentsByOperatorBetween(any(), any(), any()))
                .thenReturn(0L);
        lenient().when(adjustmentRepository.sumPendingLossCostCents(any(), any(), any()))
                .thenReturn(0L);
        lenient().when(approvalWorkflowService.instanceStatus(any(), any()))
                .thenReturn(java.util.Optional.of("PENDING"));
        lenient().when(inventoryLotService.batchQuantity(anyString(), anyString(), anyString()))
                .thenReturn(10_000);
        lenient().when(inventoryLotService.withDeviceLotLock(anyString(), any())).thenAnswer(inv -> {
            Supplier<?> supplier = inv.getArgument(1);
            return supplier.get();
        });
        com.aicabinet.trade.domain.DeviceSkuInventory inventoryRow =
                new com.aicabinet.trade.domain.DeviceSkuInventory();
        inventoryRow.setSkuId(SKU);
        lenient().when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of(inventoryRow));
        lenient().when(adjustmentRepository.insert(any(InventoryAdjustment.class))).thenAnswer(inv -> {
            InventoryAdjustment row = inv.getArgument(0);
            row.setAdjustmentId(11L);
            return 1;
        });
        lenient().when(adjustmentRepository.markReviewed(anyLong(), anyString(), anyLong(),
                        org.mockito.ArgumentMatchers.nullable(String.class),
                        org.mockito.ArgumentMatchers.nullable(String.class), any()))
                .thenReturn(1);
        lenient().when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku(30, 200)));
        // 第10轮批次3：成本改为批次实际成本优先（inventoryLotService 在单测里被 mock），
        // 这里按真实 fallback 口径复算：无批次成本时按 SKU 采购价 × 数量 / 包装数。
        lenient().when(inventoryLotService.resolveDeviceBatchCostCents(anyString(), anyString(),
                        org.mockito.ArgumentMatchers.nullable(String.class),
                        org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(inv -> {
                    String skuId = inv.getArgument(1);
                    int qty = inv.getArgument(3);
                    List<SkuCatalog> skus = skuCatalogRepository.selectBatchIds(List.of(skuId));
                    SkuCatalog s = skus == null || skus.isEmpty() ? null : skus.get(0);
                    Integer unit = s == null ? null : s.unitCostPerPieceCents();
                    if (unit == null) {
                        return null;
                    }
                    return (long) unit * qty;
                });
    }

    private static SkuCatalog sku(int shelfDays, Integer costCents) {
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId(SKU);
        sku.setShelfLifeDays(shelfDays);
        sku.setPurchaseCostCents(costCents);
        sku.setPackQty(1);
        return sku;
    }

    private InventoryAdjustment pendingRow() {
        InventoryAdjustment row = new InventoryAdjustment();
        row.setAdjustmentId(11L);
        row.setDocNo(DOC);
        row.setDeviceId(DEV);
        row.setSkuId(SKU);
        row.setQuantityBefore(4);
        row.setCountedQuantity(7);
        row.setDelta(3);
        row.setSource(InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE);
        row.setStatus(InventoryAdjustmentService.STATUS_PENDING);
        row.setSubmitterId(88L);
        // C9：盘点录入的实际效期（审批后按此入可售，不伪造 today+shelfLife）
        row.setProductionDate(java.time.LocalDate.now().minusDays(10));
        row.setExpiryDate(java.time.LocalDate.now().plusDays(20));
        return row;
    }

    @Test
    void requestGains_createsPendingRowsAndStartsRequiredApproval() {
        // 总成本 10000×3=30000 分 > ¥200 免审上限，走审批
        when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku(30, 10_000)));
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 7, 4))
                .thenReturn(new InventoryLotService.StocktakeDelta(4, 3));

        var result = service.requestGains(DEV, InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE,
                88L, "盘点盘盈", "https://evidence/a.jpg", "REF-1",
                List.of(new InventoryAdjustmentService.GainLine(SKU, 7, 4)));

        assertTrue(result.docNo().startsWith("IA"));
        assertEquals(1, result.lines().size());
        var dto = result.lines().get(0);
        assertEquals(InventoryAdjustmentService.STATUS_PENDING, dto.status());
        assertEquals(4, dto.quantityBefore());
        assertEquals(7, dto.countedQuantity());
        assertEquals(3, dto.delta());
        assertEquals(10_000, dto.costCents());
        verify(approvalWorkflowService).startRequired(eq(InventoryAdjustmentService.BIZ_TYPE),
                eq(result.docNo()), eq(88L), contains("库存盘盈调整单"), eq(30000L));
        verify(auditService).appendLog(eq(88L), eq("INVENTORY_ADJUST_REQUEST"),
                eq(InventoryAdjustmentService.BIZ_TYPE), eq(result.docNo()), contains("+3"));
    }

    @Test
    void requestGains_existingPending_rejectsConflict() {
        InventoryAdjustment old = new InventoryAdjustment();
        old.setDocNo("IA-OLD");
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.of(old));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requestGains(DEV, InventoryAdjustmentService.SOURCE_MERCHANT_STOCKTAKE,
                        88L, null, null, null,
                        List.of(new InventoryAdjustmentService.GainLine(SKU, 7, 4))));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void requestGains_deltaNotPositive_rejectsConflict() {
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 5, 5))
                .thenReturn(new InventoryLotService.StocktakeDelta(5, 0));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requestGains(DEV, InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY,
                        1L, "后台调库", null, null,
                        List.of(new InventoryAdjustmentService.GainLine(SKU, 5, 5))));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void requestGains_approvalFlowUnavailable_failsLoudWithoutAudit() {
        when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku(30, 10_000)));
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 7, 4))
                .thenReturn(new InventoryLotService.StocktakeDelta(4, 3));
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "审批流未配置"))
                .when(approvalWorkflowService).startRequired(anyString(), anyString(), any(), anyString(), any());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requestGains(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE,
                        1L, null, null, null,
                        List.of(new InventoryAdjustmentService.GainLine(SKU, 7, 4))));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(auditService, never()).appendLog(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void requestGains_smallCost_autoApprovedSelfReviewWithTrace() {
        // 总成本 200×3=600 分 ≤¥200 且当日累计未超 ¥500：免审自审留痕即时入账（无实际效期入 BLOCKED）
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 7, 4))
                .thenReturn(new InventoryLotService.StocktakeDelta(4, 3));

        var result = service.requestGains(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE,
                88L, "盘点盘盈", null, null,
                List.of(new InventoryAdjustmentService.GainLine(SKU, 7, 4)));

        assertTrue(result.autoApproved());
        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, result.lines().get(0).status());
        assertEquals(88L, result.lines().get(0).approverId());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString(), any());
        verify(inventoryLotService).addBlockedGainLot(eq(DEV), eq(SKU), anyString(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(),
                eq(3), any(), eq(600));
        verify(adjustmentRepository).markExpiryPendingVerify(11L, true);
        assertTrue(result.lines().get(0).expiryPendingVerify());
        verify(auditService).appendLog(eq(88L), eq("INVENTORY_ADJUST_AUTO_APPROVED"),
                eq(InventoryAdjustmentService.BIZ_TYPE), eq(result.docNo()), contains("免审"));
    }

    @Test
    void requestGains_smallCostButDailyCapExceeded_goesToApproval() {
        // 当日已批盘盈 49500 分 + 本次 600 分 > ¥500 日累计上限：防拆单，走审批
        when(adjustmentRepository.sumApprovedGainCostCents(any(), any(), any()))
                .thenReturn(49_500L);
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 7, 4))
                .thenReturn(new InventoryLotService.StocktakeDelta(4, 3));

        var result = service.requestGains(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE,
                88L, "盘点盘盈", null, null,
                List.of(new InventoryAdjustmentService.GainLine(SKU, 7, 4)));

        assertEquals(false, result.autoApproved());
        assertEquals(InventoryAdjustmentService.STATUS_PENDING, result.lines().get(0).status());
        verify(approvalWorkflowService).startRequired(eq(InventoryAdjustmentService.BIZ_TYPE),
                eq(result.docNo()), eq(88L), anyString(), eq(600L));
    }

    @Test
    void review_approve_appliesGainAsBatchAndMarksApproved() {
        InventoryAdjustment row = pendingRow();
        row.setCostCents(200);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(true);

        var result = service.review(9L, DOC, true, "同意盘盈");

        verify(merchantScopeService).requireDeviceAccess(9L, DEV);
        verify(approvalWorkflowService).completeApproved(9L, InventoryAdjustmentService.BIZ_TYPE, DOC, "同意盘盈", false);
        var captor = ArgumentCaptor.forClass(InventoryLotService.RestockCommand.class);
        verify(inventoryLotService).addRestock(eq(DEV), eq(SKU), captor.capture());
        var cmd = captor.getValue();
        assertEquals(3, cmd.quantity());
        assertEquals("GAIN-" + DOC + "-11", cmd.batchNo());
        assertNotNull(cmd.expiryDate());
        // S-07：盘盈按调整单快照单位成本 × 数量入 RESTOCK 流水（200 分/支 × 3 = 600 分）
        assertEquals(600, cmd.costCents());
        assertEquals(InventoryAdjustmentService.BIZ_TYPE, cmd.ref().refType());
        assertEquals(DOC, cmd.ref().refId());
        assertEquals(9L, cmd.ref().operatorId());
        verify(adjustmentRepository).markReviewed(eq(11L),
                eq(InventoryAdjustmentService.STATUS_APPROVED), eq(9L), eq("同意盘盈"),
                eq("GAIN-" + DOC + "-11"), any());
        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, row.getStatus());
        assertEquals("GAIN-" + DOC + "-11", row.getBatchNo());
        assertEquals(9L, row.getApproverId());
        verify(auditService).appendLog(eq(9L), eq("INVENTORY_ADJUST_APPROVE"),
                eq(InventoryAdjustmentService.BIZ_TYPE), eq(DOC), contains("+3"));
        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, result.get(0).status());
    }

    @Test
    void review_approve_withoutActualExpiry_goesBlockedNotSellable() {
        InventoryAdjustment row = pendingRow();
        row.setProductionDate(null);
        row.setExpiryDate(null);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(true);

        service.review(9L, DOC, true, "同意盘盈");

        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        verify(inventoryLotService).addBlockedGainLot(eq(DEV), eq(SKU),
                eq("GAIN-" + DOC + "-11"), eq(null), eq(null), eq(3), any(), any());
        assertEquals(null, row.getExpiryVerifiedAt());
    }

    @Test
    void review_approve_whenInventoryRowRemovedDuringPending_rejectsWithoutStock() {
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(true);
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(9L, DOC, true, "同意盘盈"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("已从柜机下架"), ex.getReason());
        verify(adjustmentRepository, never()).markReviewed(anyLong(), anyString(), anyLong(), any(), any(), any());
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        assertEquals(InventoryAdjustmentService.STATUS_PENDING, row.getStatus());
    }

    @Test
    void review_approve_opsStocktakeNewSkuWithoutExistingRow_allowed() {
        InventoryAdjustment row = pendingRow();
        row.setSource(InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE);
        row.setQuantityBefore(0);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(true);
        when(inventoryRepository.findByIdDeviceId(DEV)).thenReturn(List.of());

        var result = service.review(9L, DOC, true, "同意盘盈");

        verify(inventoryLotService).addRestock(eq(DEV), eq(SKU), any());
        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, result.get(0).status());
    }

    @Test
    void review_approve_multiNodeNotFullyApproved_keepsPendingWithoutStock() {
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(false);

        var result = service.review(9L, DOC, true, "一级通过");

        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        verify(adjustmentRepository, never()).markReviewed(anyLong(), anyString(), anyLong(), any(), any(), any());
        assertEquals(InventoryAdjustmentService.STATUS_PENDING, row.getStatus());
        assertEquals(InventoryAdjustmentService.STATUS_PENDING, result.get(0).status());
    }

    @Test
    void review_selfReviewConfirmed_passesThroughToCompleteOverloads() {
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(false);

        service.review(88L, DOC, true, "自审通过", true);

        verify(approvalWorkflowService).completeApproved(
                88L, InventoryAdjustmentService.BIZ_TYPE, DOC, "自审通过", true);

        when(adjustmentRepository.markReviewed(eq(11L), eq(InventoryAdjustmentService.STATUS_REJECTED),
                eq(88L), eq("自审驳回"), org.mockito.ArgumentMatchers.isNull(), any()))
                .thenReturn(1);
        when(approvalWorkflowService.instanceStatus(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(java.util.Optional.of("REJECTED"));
        service.review(88L, DOC, false, "自审驳回", true);

        verify(approvalWorkflowService).completeRejected(
                88L, InventoryAdjustmentService.BIZ_TYPE, DOC, "自审驳回", true);
    }

    @Test
    void review_reject_marksRejectedWithoutStockChange() {
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.instanceStatus(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(java.util.Optional.of("REJECTED"));

        var result = service.review(9L, DOC, false, "不予通过");

        verify(approvalWorkflowService).completeRejected(9L, InventoryAdjustmentService.BIZ_TYPE, DOC, "不予通过", false);
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        verify(adjustmentRepository).markReviewed(eq(11L), eq(InventoryAdjustmentService.STATUS_REJECTED),
                eq(9L), eq("不予通过"), org.mockito.ArgumentMatchers.isNull(), any());
        assertEquals(InventoryAdjustmentService.STATUS_REJECTED, row.getStatus());
        assertEquals(9L, row.getApproverId());
        verify(auditService).appendLog(eq(9L), eq("INVENTORY_ADJUST_REJECT"),
                eq(InventoryAdjustmentService.BIZ_TYPE), eq(DOC), contains("驳回"));
        assertEquals(InventoryAdjustmentService.STATUS_REJECTED, result.get(0).status());
    }

    @Test
    void getByDocNo_returnsRowsAndChecksDeviceScope() {
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));

        var result = service.getByDocNo(9L, DOC);

        verify(merchantScopeService).requireDeviceAccess(9L, DEV);
        assertEquals(1, result.size());
        assertEquals(3, result.get(0).delta());
        assertEquals(7, result.get(0).countedQuantity());
    }

    @Test
    void review_alreadyProcessed_rejectsConflict() {
        InventoryAdjustment row = pendingRow();
        row.setStatus(InventoryAdjustmentService.STATUS_APPROVED);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(9L, DOC, true, null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
    }

    @Test
    void review_notAssignee_propagatesForbiddenAndLeavesPending() {
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "您不是当前审批节点的处理人"))
                .when(approvalWorkflowService).completeApproved(anyLong(), anyString(), anyString(), any(),
                        org.mockito.ArgumentMatchers.anyBoolean());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(9L, DOC, true, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        assertEquals(InventoryAdjustmentService.STATUS_PENDING, row.getStatus());
    }

    // ===== 批次A快赢：手工调库负数目标 / refId 防碰撞 =====

    @Test
    void applyManualTargetQuantity_negativeTarget_rejectsBeforeTouchingStock() {
        InventoryAdjustmentService adjustment = org.mockito.Mockito.mock(InventoryAdjustmentService.class);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                InventoryAdjustmentService.applyManualTargetQuantity(DEV, SKU, -3,
                        InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY, 1L, "MANUAL-",
                        adjustment, inventoryLotService, inventoryRepository));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(inventoryLotService, never()).pullOff(anyString(), anyString(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString());
        verify(adjustment, never()).requestGains(anyString(), anyString(), any(),
                any(), any(), any(), any());
    }

    @Test
    void applyManualTargetQuantity_refIdCarriesSkuAndDoesNotCollide() {
        InventoryAdjustmentService adjustment = org.mockito.Mockito.mock(InventoryAdjustmentService.class);
        when(inventoryRepository.findById(any())).thenReturn(Optional.empty());
        when(adjustment.requestGains(anyString(), anyString(), any(), any(), any(), anyString(), any()))
                .thenReturn(new InventoryAdjustmentService.GainRequestResult("IA-X", List.of()));

        for (int i = 0; i < 2; i++) {
            InventoryAdjustmentService.applyManualTargetQuantity(DEV, SKU, 5,
                    InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY, 1L, "MANUAL-",
                    adjustment, inventoryLotService, inventoryRepository);
        }

        var refCaptor = ArgumentCaptor.forClass(String.class);
        verify(adjustment, times(2)).requestGains(eq(DEV),
                eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY), eq(1L),
                anyString(), org.mockito.ArgumentMatchers.isNull(), refCaptor.capture(), any());
        List<String> refIds = refCaptor.getAllValues();
        assertTrue(refIds.get(0).contains("-" + SKU + "-"), refIds.get(0));
        assertNotEquals(refIds.get(0), refIds.get(1), "同毫秒两次调库 refId 不得相同");
    }

    // ===== V600 盘亏分级审批 =====

    private InventoryAdjustment pendingLossRow() {
        InventoryAdjustment row = pendingRow();
        row.setQuantityBefore(10);
        row.setCountedQuantity(7);
        row.setDelta(-3);
        row.setCostCents(200);
        row.setResponsibleParty(InventoryAdjustmentService.PARTY_UNDETERMINED);
        row.setWriteOffReason("OTHER");
        row.setReasonCategory("SHRINKAGE");
        return row;
    }

    @Test
    void requestLoss_missingResponsibleParty_rejectsBeforeTouchingStock() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, 88L,
                        "盘亏", null, null, "  ", "SHRINKAGE", null, null, "OTHER",
                        List.of(new InventoryAdjustmentService.LossLine(SKU, 7, 10, null))));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
        verify(inventoryLotService, never()).stocktakeAdjust(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString(), any());
    }

    @Test
    void requestLoss_exactlySingleThreshold_appliesImmediately() {
        // 单位成本 200 分 × 盘亏 100 件 = 20000 分，等于阈值不触发审批
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 0, 100))
                .thenReturn(new InventoryLotService.StocktakeDelta(100, -100));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, 88L,
                "盘亏", null, null, "MERCHANT", "SHRINKAGE", null, null, "OTHER",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 0, 100, null)));

        assertEquals(false, result.pendingApproval());
        assertEquals(20_000L, result.totalCostCents());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString(), any());
        // H-06：阈值内即时落账也落调整单台账（insert + 条件占位 APPROVED），
        // docNo 可用 getByDocNo 查到；日累计锁带心跳、延后到事务完成释放
        verify(adjustmentRepository).insert(any(InventoryAdjustment.class));
        verify(adjustmentRepository).markReviewed(eq(11L),
                eq(InventoryAdjustmentService.STATUS_APPROVED), eq(88L), contains("即时落账"),
                org.mockito.ArgumentMatchers.isNull(), any());
        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, result.lines().get(0).status());
        assertEquals(88L, result.lines().get(0).approverId());
        verify(distributedLockService).startHeartbeat(contains("inventory:loss:daily:88:"), eq(60L));
        verify(distributedLockService).unlockAfterTransaction(
                contains("inventory:loss:daily:88:"), any());
        verify(inventoryLotService).stocktakeAdjust(DEV, SKU, 0, 88L, result.docNo(), 100);
        var captor = ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).save(captor.capture());
        assertEquals("MERCHANT", captor.getValue().getResponsibleParty());
        assertEquals(20_000, captor.getValue().getCostCents());
        // 已认定责任方未填索赔额：默认按成本进待索赔台账
        assertEquals(20_000L, captor.getValue().getClaimAmountCents());
    }

    @Test
    void requestLoss_aboveSingleThreshold_pendingApprovalWithoutStockChange() {
        // 盘亏 SHRINKAGE 放宽档单笔 ¥500：50001 分超限待审批
        when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku(30, 50_001)));
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 0, 1))
                .thenReturn(new InventoryLotService.StocktakeDelta(1, -1));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, 88L,
                "盘亏", null, null, "UNDETERMINED", "SHRINKAGE", null, null, "OTHER",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 0, 1, null)));

        assertEquals(true, result.pendingApproval());
        assertEquals(50_001L, result.totalCostCents());
        verify(approvalWorkflowService).startRequired(
                eq(InventoryAdjustmentService.LOSS_BIZ_TYPE), eq(result.docNo()), eq(88L),
                contains("盘亏"), eq(50001L));
        verify(inventoryLotService, never()).stocktakeAdjust(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString(), any());
        verify(writeOffRepository, never()).save(any());
    }

    @Test
    void requestLoss_dailyCumulativeSplitOrders_triggerApproval() {
        // 当日已落账 195000 分，本次单笔仅 6000 分（200×30），累计 201000>200000 必须审批，防拆单
        when(writeOffRepository.sumCostCentsByOperatorBetween(any(), any(), any()))
                .thenReturn(195_000L);
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 70, 100))
                .thenReturn(new InventoryLotService.StocktakeDelta(100, -30));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, 88L,
                "盘亏", null, null, "NONE", "SHRINKAGE", null, null, "OTHER",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 70, 100, null)));

        assertEquals(true, result.pendingApproval());
        verify(approvalWorkflowService).startRequired(
                eq(InventoryAdjustmentService.LOSS_BIZ_TYPE), eq(result.docNo()), eq(88L), anyString(),
                eq(6000L));
        verify(writeOffRepository, never()).save(any());
    }

    @Test
    void requestLoss_dailyCumulativeExactlyThreshold_appliesImmediately() {
        // 当日累计前 194000 + 本次 6000 = 200000，等于放宽档日阈值不触发
        when(adjustmentRepository.sumPendingLossCostCents(any(), any(), any()))
                .thenReturn(194_000L);
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 70, 100))
                .thenReturn(new InventoryLotService.StocktakeDelta(100, -30));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, 88L,
                "盘亏", null, null, "NONE", "SHRINKAGE", null, null, "OTHER",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 70, 100, null)));

        assertEquals(false, result.pendingApproval());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString(), any());
        verify(writeOffRepository).save(any());
    }

    @Test
    void requestLoss_undeterminedParty_reportsPendingIdentificationCard() {
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 7, 10))
                .thenReturn(new InventoryLotService.StocktakeDelta(10, -3));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, 88L,
                "盘亏", null, null, "UNDETERMINED", "SHRINKAGE", null, null, "OTHER",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 7, 10, null)));

        assertEquals(false, result.pendingApproval());
        verify(opsExceptionService).report(eq("WRITE_OFF_UNDETERMINED"), eq("MEDIUM"),
                any(), eq(result.docNo() + ":" + SKU), contains("待认定"), contains("costCents=600"));
    }

    @Test
    void requestLoss_theftStrictTier_pendingAbove200Yuan() {
        // THEFT 维持严档单笔 ¥200：20001 分待审批（同金额盘亏放宽档则即时落账）
        when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku(30, 20_001)));
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 0, 1))
                .thenReturn(new InventoryLotService.StocktakeDelta(1, -1));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_DEVICE_WRITE_OFF, 88L,
                "设备报损 THEFT ×1", null, null, "UNDETERMINED", null, null, null, "THEFT",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 0, 1, null)));

        assertEquals(true, result.pendingApproval());
        verify(writeOffRepository, never()).save(any());
    }

    @Test
    void requestLoss_expiredWithBatchEvidence_relaxedTierAppliesImmediately() {
        // EXPIRED 带批次证据放宽档单笔 ¥500：30000 分即时落账
        when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku(30, 30_000)));
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 0, 1))
                .thenReturn(new InventoryLotService.StocktakeDelta(1, -1));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_DEVICE_WRITE_OFF, 88L,
                "设备报损 EXPIRED ×1", null, null, "NONE", null, null, null, "EXPIRED",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 0, 1, "B-EXPIRED-1")));

        assertEquals(false, result.pendingApproval());
        verify(writeOffRepository).save(any());
        // 指定批次只扣该批次，不走 FEFO stocktakeAdjust
        verify(inventoryLotService).stocktakeAdjustBatch(DEV, SKU, "B-EXPIRED-1", 1, 0, 88L,
                result.docNo(), 1);
        verify(inventoryLotService, never()).stocktakeAdjust(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString(), any());
    }

    @Test
    void requestLoss_expiredWithoutBatchEvidence_strictTierPending() {
        // EXPIRED 无批次证据不放宽：30000 分 > 严档 ¥200 待审批
        when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku(30, 30_000)));
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 0, 1))
                .thenReturn(new InventoryLotService.StocktakeDelta(1, -1));

        var result = service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_DEVICE_WRITE_OFF, 88L,
                "设备报损 EXPIRED ×1", null, null, "NONE", null, null, null, "EXPIRED",
                List.of(new InventoryAdjustmentService.LossLine(SKU, 0, 1, null)));

        assertEquals(true, result.pendingApproval());
        verify(writeOffRepository, never()).save(any());
    }

    @Test
    void reviewWarehouseLoss_approve_deductsWarehouseAndWritesLedger() {
        WarehouseService warehouseService = org.mockito.Mockito.mock(WarehouseService.class);
        service.setWarehouseService(warehouseService);
        InventoryAdjustment row = new InventoryAdjustment();
        row.setAdjustmentId(21L);
        row.setDocNo(DOC);
        row.setWarehouseId("WH-1");
        row.setBinId(7L);
        row.setSkuId(SKU);
        row.setQuantityBefore(3);
        row.setCountedQuantity(0);
        row.setDelta(-3);
        row.setSource(InventoryAdjustmentService.SOURCE_WAREHOUSE_WRITE_OFF);
        row.setStatus(InventoryAdjustmentService.STATUS_PENDING);
        row.setCostCents(200);
        row.setBatchNo("B-1");
        row.setResponsibleParty("MERCHANT");
        row.setReasonCategory("EXPIRED");
        row.setWriteOffReason("EXPIRED");
        row.setSubmitterId(88L);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(
                InventoryAdjustmentService.LOSS_BIZ_TYPE, DOC)).thenReturn(true);

        var result = service.review(9L, DOC, true, "同意仓库报损");

        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, result.get(0).status());
        // 仓库单 deviceId 为空：必须查仓库范围，不得无闸审批
        verify(merchantScopeService).requireWarehouseAccess(9L, "WH-1");
        verify(merchantScopeService, never()).requireDeviceAccess(any(), any());
        verify(warehouseService).binStockChange(any(WarehouseService.BinStockChangeCommand.class));
        var captor = ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).save(captor.capture());
        assertEquals("WH-1", captor.getValue().getWarehouseId());
        assertEquals(600, captor.getValue().getCostCents());
        assertEquals(88L, captor.getValue().getOperatorId());
    }

    @Test
    void reviewLoss_approve_appliesWriteOffAfterApproval() {
        InventoryAdjustment row = pendingLossRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(
                InventoryAdjustmentService.LOSS_BIZ_TYPE, DOC)).thenReturn(true);

        var result = service.review(9L, DOC, true, "同意报损");

        verify(approvalWorkflowService).completeApproved(
                9L, InventoryAdjustmentService.LOSS_BIZ_TYPE, DOC, "同意报损", false);
        verify(inventoryLotService).stocktakeAdjust(DEV, SKU, 7, 88L, DOC, 10);
        var captor = ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).save(captor.capture());
        assertEquals(3, captor.getValue().getQuantity());
        assertEquals(600, captor.getValue().getCostCents());
        assertEquals("UNDETERMINED", captor.getValue().getResponsibleParty());
        assertEquals(88L, captor.getValue().getOperatorId());
        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, result.get(0).status());
        verify(opsExceptionService).report(eq("WRITE_OFF_UNDETERMINED"), eq("MEDIUM"),
                any(), eq(DOC + ":" + SKU), anyString(), anyString());
    }

    /**
     * P1-1（2026-12-31）：成本未知（costCents=null / totalCostCents=null，实际报损行
     * costCents 为 null）审批通过不得 NPE，必须扣库存并写台账（costCents=null 不伪造 0）。
     */
    @Test
    void reviewLoss_approve_unknownCost_writesLedgerWithoutNpe() {
        InventoryAdjustment row = pendingLossRow();
        row.setCostCents(null);
        row.setTotalCostCents(null);
        row.setClaimAmountCents(null);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(
                InventoryAdjustmentService.LOSS_BIZ_TYPE, DOC)).thenReturn(true);

        var result = service.review(9L, DOC, true, "同意未知成本报损");

        assertEquals(InventoryAdjustmentService.STATUS_APPROVED, result.get(0).status());
        verify(inventoryLotService).stocktakeAdjust(DEV, SKU, 7, 88L, DOC, 10);
        var captor = ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).save(captor.capture());
        assertEquals(3, captor.getValue().getQuantity());
        assertNull(captor.getValue().getCostCents());
        assertNull(captor.getValue().getClaimAmountCents());
        assertEquals("UNDETERMINED", captor.getValue().getResponsibleParty());
        verify(opsExceptionService).report(eq("WRITE_OFF_UNDETERMINED"), eq("MEDIUM"),
                any(), eq(DOC + ":" + SKU), anyString(), contains("costCents=null"));
    }

    /** P1-1 成本已知回归：totalCostCents 优先，台账金额不变。 */
    @Test
    void reviewLoss_approve_knownTotalCost_keepsLedgerAmount() {
        InventoryAdjustment row = pendingLossRow();
        row.setCostCents(null);
        row.setTotalCostCents(750L);
        row.setResponsibleParty(InventoryAdjustmentService.PARTY_MERCHANT);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(
                InventoryAdjustmentService.LOSS_BIZ_TYPE, DOC)).thenReturn(true);

        service.review(9L, DOC, true, "同意已知总成本报损");

        var captor = ArgumentCaptor.forClass(com.aicabinet.trade.domain.InventoryWriteOff.class);
        verify(writeOffRepository).save(captor.capture());
        assertEquals(750, captor.getValue().getCostCents());
        assertEquals(750L, captor.getValue().getClaimAmountCents());
    }

    /** P1-1 驳回回归：成本未知报损驳回不拆箱、不扣库存、不写台账。 */
    @Test
    void reviewLoss_reject_unknownCost_noStockNoLedger() {
        InventoryAdjustment row = pendingLossRow();
        row.setCostCents(null);
        row.setTotalCostCents(null);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.instanceStatus(InventoryAdjustmentService.LOSS_BIZ_TYPE, DOC))
                .thenReturn(java.util.Optional.of("REJECTED"));

        var result = service.review(9L, DOC, false, "驳回未知成本报损");

        assertEquals(InventoryAdjustmentService.STATUS_REJECTED, result.get(0).status());
        verify(inventoryLotService, never()).stocktakeAdjust(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString(), any());
        verify(writeOffRepository, never()).save(any());
    }

    /** P1-1 幂等：已通过/已驳回再次审批 409，不重复扣库存/写台账。 */
    @Test
    void reviewLoss_approve_repeat_isRejectedWithoutSecondLedger() {
        InventoryAdjustment row = pendingLossRow();
        row.setCostCents(null);
        row.setTotalCostCents(null);
        row.setStatus(InventoryAdjustmentService.STATUS_APPROVED);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(9L, DOC, true, "重复通过"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(inventoryLotService, never()).stocktakeAdjust(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString(), any());
        verify(writeOffRepository, never()).save(any());
    }

    @Test
    void reviewLoss_multiNodeNotFullyApproved_keepsPendingWithoutWriteOff() {
        InventoryAdjustment row = pendingLossRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.isInstanceApproved(
                InventoryAdjustmentService.LOSS_BIZ_TYPE, DOC)).thenReturn(false);

        var result = service.review(9L, DOC, true, "一级通过");

        assertEquals(InventoryAdjustmentService.STATUS_PENDING, result.get(0).status());
        verify(writeOffRepository, never()).save(any());
        verify(inventoryLotService, never()).stocktakeAdjust(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString(), any());
    }

    @Test
    void review_reject_instanceNotRejected_conflictsWithoutMarkingRow() {
        // completeRejected 无 PENDING 实例时静默 no-op（实例已 APPROVED）：
        // 调整单不得先行标 REJECTED 与批准实例分叉
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        when(approvalWorkflowService.instanceStatus(InventoryAdjustmentService.BIZ_TYPE, DOC))
                .thenReturn(java.util.Optional.of("APPROVED"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(9L, DOC, false, "不予通过"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).markReviewed(anyLong(), anyString(), anyLong(),
                any(), any(), any());
        assertEquals(InventoryAdjustmentService.STATUS_PENDING, row.getStatus());
    }

    @Test
    void getByDocNo_warehouseRow_checksWarehouseScope() {
        InventoryAdjustment row = pendingLossRow();
        row.setDeviceId(null);
        row.setWarehouseId("WH-1");
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));

        var result = service.getByDocNo(9L, DOC);

        verify(merchantScopeService).requireWarehouseAccess(9L, "WH-1");
        verify(merchantScopeService, never()).requireDeviceAccess(any(), any());
        assertEquals(1, result.size());
    }

    @Test
    void warehouseLossNeedsApproval_unknownReasonCode_strictTier() {
        // 未知/拼错原因码默认严档（单笔 ¥200）：30000 分须审批；
        // DAMAGED 破损为已知放宽档（单笔 ¥500）同金额不须审批
        assertTrue(service.warehouseLossNeedsApproval(30_000L, 0L, "BOGUS_CODE", null, "B-1"));
        assertEquals(false,
                service.warehouseLossNeedsApproval(30_000L, 0L, "DAMAGED", null, "B-1"));
    }

    @Test
    void requestLoss_specifiedBatchInsufficient_rejectsBeforeInsert() {
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU))
                .thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 0, 10))
                .thenReturn(new InventoryLotService.StocktakeDelta(10, -10));
        when(inventoryLotService.batchQuantity(DEV, SKU, "B-SMALL")).thenReturn(3);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_DEVICE_WRITE_OFF, 88L,
                        "设备报损 EXPIRED ×10", null, null, "NONE", null, null, null, "EXPIRED",
                        List.of(new InventoryAdjustmentService.LossLine(SKU, 0, 10, "B-SMALL"))));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
        verify(writeOffRepository, never()).save(any());
        verify(inventoryLotService, never()).stocktakeAdjustBatch(anyString(), anyString(),
                anyString(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt(), any(), anyString(), any());
    }

    /** L-03：submitterId 为 null 时日累计锁键退化共享 null、累计恒 0——各提交入口一律 400 不落单。 */
    @Test
    void nullSubmitter_rejectedAtEverySubmitEntry() {
        ResponseStatusException gain = assertThrows(ResponseStatusException.class, () ->
                service.requestGains(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE, null,
                        "盘盈", null, null,
                        List.of(new InventoryAdjustmentService.GainLine(SKU, 12, 10))));
        assertEquals(HttpStatus.BAD_REQUEST, gain.getStatusCode());

        ResponseStatusException loss = assertThrows(ResponseStatusException.class, () ->
                service.requestLoss(DEV, InventoryAdjustmentService.SOURCE_DEVICE_WRITE_OFF, null,
                        "盘亏", null, null, "NONE", null, null, null, "OTHER",
                        List.of(new InventoryAdjustmentService.LossLine(SKU, 7, 10, null))));
        assertEquals(HttpStatus.BAD_REQUEST, loss.getStatusCode());

        ResponseStatusException qty = assertThrows(ResponseStatusException.class, () ->
                service.requestLossQuantity(DEV, SKU, 1, null, null, "破损", "NONE",
                        null, null, null, null));
        assertEquals(HttpStatus.BAD_REQUEST, qty.getStatusCode());

        ResponseStatusException dailyLock = assertThrows(ResponseStatusException.class, () ->
                service.withDailyLossLock(null, () -> "unreachable"));
        assertEquals(HttpStatus.BAD_REQUEST, dailyLock.getStatusCode());

        verify(adjustmentRepository, never()).insert(any());
        verify(distributedLockService, never()).tryLock(anyString(), anyLong(), anyLong());
    }

    @Test
    void requestGains_autoApprovedWithSellableExpiry_marksPendingFalse() {
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 7, 4))
                .thenReturn(new InventoryLotService.StocktakeDelta(4, 3));
        java.time.LocalDate tomorrow = java.time.LocalDate.now().plusDays(1);

        var result = service.requestGains(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE,
                88L, "盘点盘盈", null, null,
                List.of(new InventoryAdjustmentService.GainLine(SKU, 7, 4,
                        java.time.LocalDate.now(), tomorrow)));

        assertTrue(result.autoApproved());
        verify(inventoryLotService).addRestock(eq(DEV), eq(SKU), any());
        verify(inventoryLotService, never()).addBlockedGainLot(anyString(), anyString(), anyString(),
                any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
        verify(adjustmentRepository).markExpiryPendingVerify(11L, false);
        assertEquals(false, result.lines().get(0).expiryPendingVerify());
    }

    @Test
    void verifyGainExpiry_sellableApprovedRow_rejectsViaLotStatusConflict() {
        InventoryAdjustment row = pendingRow();
        row.setStatus(InventoryAdjustmentService.STATUS_APPROVED);
        row.setBatchNo("GAIN-" + DOC + "-11");
        row.setExpiryPendingVerify(false);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "批次不是待核 BLOCKED 状态"))
                .when(inventoryLotService).verifyBlockedLotExpiry(eq(DEV), eq(SKU),
                        eq("GAIN-" + DOC + "-11"), any(), any(), eq(9L), eq(DOC));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                service.verifyGainExpiry(9L, DOC, null, java.time.LocalDate.now().plusDays(30)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).updateById(row);
    }

    @Test
    void verifyGainExpiry_pendingBlockedRow_releasesAndClearsFlag() {
        InventoryAdjustment row = pendingRow();
        row.setStatus(InventoryAdjustmentService.STATUS_APPROVED);
        row.setBatchNo("GAIN-" + DOC + "-11");
        row.setExpiryPendingVerify(true);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        java.time.LocalDate expiry = java.time.LocalDate.now().plusDays(30);

        var result = service.verifyGainExpiry(9L, DOC, java.time.LocalDate.now().minusDays(1), expiry);

        verify(merchantScopeService).requireDeviceAccess(9L, DEV);
        verify(inventoryLotService).verifyBlockedLotExpiry(eq(DEV), eq(SKU),
                eq("GAIN-" + DOC + "-11"), any(), eq(expiry), eq(9L), eq(DOC));
        assertEquals(expiry, row.getExpiryDate());
        assertNotNull(row.getExpiryVerifiedAt());
        assertEquals(false, row.getExpiryPendingVerify());
        assertEquals(false, result.get(0).expiryPendingVerify());
        verify(adjustmentRepository).updateById(row);
        verify(auditService).appendLog(eq(9L), eq("INVENTORY_ADJUST_VERIFY_EXPIRY"),
                eq(InventoryAdjustmentService.BIZ_TYPE), eq(DOC), contains("expiry=" + expiry));
    }

    @Test
    void verifyGainExpiry_legacyRowWithoutFlag_releasesAndClearsFlag() {
        // 滚动窗口旧副本写出的行无待核标记（DB 默认 false），放行以批次真实 BLOCKED 状态为准
        InventoryAdjustment row = pendingRow();
        row.setStatus(InventoryAdjustmentService.STATUS_APPROVED);
        row.setBatchNo("GAIN-" + DOC + "-11");
        row.setExpiryPendingVerify(null);
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));
        java.time.LocalDate expiry = java.time.LocalDate.now().plusDays(30);

        service.verifyGainExpiry(9L, DOC, null, expiry);

        verify(inventoryLotService).verifyBlockedLotExpiry(eq(DEV), eq(SKU),
                eq("GAIN-" + DOC + "-11"), org.mockito.ArgumentMatchers.isNull(), eq(expiry),
                eq(9L), eq(DOC));
        assertEquals(false, row.getExpiryPendingVerify());
    }
}

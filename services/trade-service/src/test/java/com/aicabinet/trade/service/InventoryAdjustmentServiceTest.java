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

    private InventoryAdjustmentService service;

    @BeforeEach
    void setUp() {
        service = new InventoryAdjustmentService(adjustmentRepository, inventoryLotService,
                approvalWorkflowService, auditService, skuCatalogRepository, merchantScopeService,
                inventoryRepository);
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
        return row;
    }

    @Test
    void requestGains_createsPendingRowsAndStartsRequiredApproval() {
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
        assertEquals(200, dto.costCents());
        verify(approvalWorkflowService).startRequired(eq(InventoryAdjustmentService.BIZ_TYPE),
                eq(result.docNo()), eq(88L), contains("库存盘盈调整单"));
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
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString());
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
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString());
    }

    @Test
    void requestGains_approvalFlowUnavailable_failsLoudWithoutAudit() {
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU)).thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 7, 4))
                .thenReturn(new InventoryLotService.StocktakeDelta(4, 3));
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "审批流未配置"))
                .when(approvalWorkflowService).startRequired(anyString(), anyString(), any(), anyString());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requestGains(DEV, InventoryAdjustmentService.SOURCE_OPS_STOCKTAKE,
                        1L, null, null, null,
                        List.of(new InventoryAdjustmentService.GainLine(SKU, 7, 4))));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(auditService, never()).appendLog(any(), anyString(), anyString(), anyString(), anyString());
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
        verify(approvalWorkflowService).completeApproved(9L, InventoryAdjustmentService.BIZ_TYPE, DOC, "同意盘盈");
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
    void review_reject_marksRejectedWithoutStockChange() {
        InventoryAdjustment row = pendingRow();
        when(adjustmentRepository.findByDocNoOrderByAdjustmentIdAsc(DOC)).thenReturn(List.of(row));

        var result = service.review(9L, DOC, false, "不予通过");

        verify(approvalWorkflowService).completeRejected(9L, InventoryAdjustmentService.BIZ_TYPE, DOC, "不予通过");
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
                .when(approvalWorkflowService).completeApproved(anyLong(), anyString(), anyString(), any());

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
}

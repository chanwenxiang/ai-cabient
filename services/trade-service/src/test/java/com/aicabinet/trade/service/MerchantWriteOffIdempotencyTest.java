package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.InventoryAdjustment;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.InventoryAdjustmentMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.support.IdempotencyKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V671+V672 商户报损后端幂等键：同键同载荷回放原单不重复扣库存、
 * 同键异载荷（含改批次/说明）409、超长 400、异提交人不冲突。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MerchantWriteOffIdempotencyTest {

    private static final String DEV = "EG-DOOR-1";
    private static final String SKU = "100012";

    @Mock private InventoryAdjustmentMapper adjustmentRepository;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private AdminAuditService auditService;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private InventoryWriteOffMapper writeOffRepository;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private DistributedLockService distributedLockService;

    private InventoryAdjustmentService service;

    @BeforeEach
    void setUp() {
        service = new InventoryAdjustmentService(adjustmentRepository, inventoryLotService,
                approvalWorkflowService, auditService, skuCatalogRepository, merchantScopeService,
                inventoryRepository, writeOffRepository, opsExceptionService,
                distributedLockService);
        lenient().when(merchantScopeService.isDeviceInMerchantScope(anyLong(), eq(DEV)))
                .thenReturn(true);
    }

    private String fingerprint() {
        return IdempotencyKeys.fingerprint(DEV, SKU, "2", "BATCH-1", "DAMAGED",
                "DAMAGED 破损说明");
    }

    private InventoryAdjustment existing(long submitterId, String fingerprint) {
        InventoryAdjustment row = new InventoryAdjustment();
        row.setAdjustmentId(11L);
        row.setDocNo("IL-1");
        row.setDeviceId(DEV);
        row.setSkuId(SKU);
        row.setDelta(-2);
        row.setStatus(InventoryAdjustmentService.STATUS_APPROVED);
        row.setBatchNo("BATCH-1");
        row.setWriteOffReason("DAMAGED");
        row.setReason("设备报损 DAMAGED 破损说明 ×2");
        row.setSubmitterId(submitterId);
        row.setIdempotencyKey("writeoff-key-1");
        row.setPayloadFingerprint(fingerprint);
        row.setTotalCostCents(100L);
        return row;
    }

    @Test
    void sameKeySamePayload_replaysOriginalWithoutDeductingAgain() {
        when(adjustmentRepository.findBySubmitterIdAndIdempotencyKey(7L, "writeoff-key-1"))
                .thenReturn(List.of(existing(7L, fingerprint())));

        var result = service.requestLossQuantityMine(7L, DEV, SKU, 2, "BATCH-1",
                "DAMAGED", "破损说明", "writeoff-key-1");

        assertEquals("IL-1", result.docNo());
        verify(adjustmentRepository, never()).insert(any());
        verify(inventoryLotService, never()).inspectStocktake(anyString(), anyString(),
                anyInt(), any());
    }

    @Test
    void sameKeyDifferentBatch_conflict409() {
        when(adjustmentRepository.findBySubmitterIdAndIdempotencyKey(7L, "writeoff-key-1"))
                .thenReturn(List.of(existing(7L, fingerprint())));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requestLossQuantityMine(7L, DEV, SKU, 2, "BATCH-2",
                        "DAMAGED", "破损说明", "writeoff-key-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
    }

    @Test
    void legacyRowWithoutFingerprint_samePayloadStillReplays() {
        when(adjustmentRepository.findBySubmitterIdAndIdempotencyKey(7L, "writeoff-key-1"))
                .thenReturn(List.of(existing(7L, null)));

        var result = service.requestLossQuantityMine(7L, DEV, SKU, 2, "BATCH-1",
                "DAMAGED", "破损说明", "writeoff-key-1");

        assertEquals("IL-1", result.docNo());
    }

    @Test
    void overlongKey_badRequest400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.requestLossQuantityMine(7L, DEV, SKU, 2, "BATCH-1",
                        "DAMAGED", "破损说明", "x".repeat(65)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
    }

    @Test
    void sameKeyDifferentSubmitter_createsNewLossWithFingerprint() {
        when(adjustmentRepository.findBySubmitterIdAndIdempotencyKey(8L, "writeoff-key-1"))
                .thenReturn(List.of());
        when(inventoryLotService.hasLotForSku(DEV, SKU)).thenReturn(true);
        when(inventoryLotService.sellableQuantity(DEV, SKU)).thenReturn(10);
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId(SKU);
        sku.setPackQty(1);
        when(skuCatalogRepository.selectBatchIds(any())).thenReturn(List.of(sku));
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
        when(inventoryLotService.withDeviceLotLock(eq(DEV), any())).thenAnswer(inv -> {
            Supplier<?> supplier = inv.getArgument(1);
            return supplier.get();
        });
        when(adjustmentRepository.findPendingByDeviceIdAndSkuId(DEV, SKU))
                .thenReturn(Optional.empty());
        when(inventoryLotService.inspectStocktake(DEV, SKU, 8, 10))
                .thenReturn(new InventoryLotService.StocktakeDelta(10, -2));
        when(inventoryLotService.batchQuantity(DEV, SKU, "BATCH-1")).thenReturn(10);
        // 成本未知走严档审批：落单待审批、库存未动，只验凭证落行
        when(inventoryLotService.resolveDeviceBatchCostCents(eq(DEV), eq(SKU),
                nullable(String.class), anyInt())).thenReturn(null);
        when(writeOffRepository.sumCostCentsByOperatorBetween(any(), any(), any()))
                .thenReturn(0L);
        when(adjustmentRepository.sumPendingLossCostCents(any(), any(), any()))
                .thenReturn(0L);
        when(adjustmentRepository.insert(any(InventoryAdjustment.class))).thenAnswer(inv -> {
            InventoryAdjustment row = inv.getArgument(0);
            row.setAdjustmentId(99L);
            assertEquals("writeoff-key-1", row.getIdempotencyKey());
            assertEquals(fingerprint(), row.getPayloadFingerprint());
            return 1;
        });

        var result = service.requestLossQuantityMine(8L, DEV, SKU, 2, "BATCH-1",
                "DAMAGED", "破损说明", "writeoff-key-1");

        assertTrue(result.pendingApproval());
        verify(adjustmentRepository).insert(any(InventoryAdjustment.class));
    }
}

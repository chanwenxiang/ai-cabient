package com.aicabinet.trade.service;

import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 库存扣减加锁与不足校验。 */
@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock DeviceSkuInventoryMapper inventoryRepository;
    @Mock InventoryLotService inventoryLotService;
    @Mock DeviceSlotService deviceSlotService;
    @Mock DeviceValidationService deviceValidationService;
    @Mock DistributedLockService lockService;
    @Mock OpsExceptionService opsExceptionService;

    InventoryService inventoryService;

    @BeforeEach
    void setUp() {
        inventoryService = new InventoryService(
                inventoryRepository, inventoryLotService, deviceSlotService,
                deviceValidationService, lockService, null, opsExceptionService);
        org.springframework.test.util.ReflectionTestUtils.setField(inventoryService, "self", inventoryService);
        lenient().when(lockService.tryLock(eq(InventoryService.deviceLockKey("CAB-001")), anyLong(), anyLong())).thenReturn(true);
        lenient().when(inventoryLotService.hasSellableLots(any(), any())).thenReturn(false);
        lenient().when(inventoryLotService.deviceUsesLotLedger(any())).thenReturn(false);
    }

    @Test
    void deduct_usesDistributedLock() {
        // 集群就绪 P-1：扣减走单语句原子 UPDATE（数量谓词与写入同语句），
        // 不再「findById→实体改字段→save」；本用例钉锁串 + 原子扣减被调用的双重契约
        when(inventoryRepository.deductQuantityAtomic("CAB-001", "SKU-DEMO-001", 2)).thenReturn(1);

        inventoryService.deductForOrder("CAB-001",
                List.of(new RecognizedItem("SKU-DEMO-001", 2, 1f)), "S1");

        verify(lockService).tryLock(InventoryService.deviceLockKey("CAB-001"), 30, 5);
        verify(lockService).unlock(InventoryService.deviceLockKey("CAB-001"));
        verify(inventoryRepository).deductQuantityAtomic("CAB-001", "SKU-DEMO-001", 2);
        verify(inventoryRepository, never()).save(any());
    }

    @Test
    void deduct_skuWithBareAggregate_usesFefoInsteadOf409() {
        // F4：同柜 SKU-A 有批次、SKU-B 只有汇总裸库存时，旧「设备级」判据会把 SKU-B
        // 也塞进 FEFO 且无批次 ⇒ 409；新判据按 SKU 看汇总有货，走 FEFO（内部补建期初批次）。
        when(inventoryLotService.hasLotForSku("CAB-001", "SKU-B")).thenReturn(false);
        when(inventoryLotService.rawAggregateQuantity("CAB-001", "SKU-B")).thenReturn(2);
        when(inventoryLotService.deductFefo("CAB-001", "SKU-B", 2, "ORDER", "S1"))
                .thenReturn(new InventoryLotService.FefoDeductResult("LEGACY-OPENING"));

        Map<String, String> batches = inventoryService.deductForOrder("CAB-001",
                List.of(new RecognizedItem("SKU-B", 2, 1f)), "S1");

        assertEquals("LEGACY-OPENING", batches.get("SKU-B"));
        verify(inventoryLotService).deductFefo("CAB-001", "SKU-B", 2, "ORDER", "S1");
        verify(inventoryRepository, never()).deductQuantityAtomic("CAB-001", "SKU-B", 2);
    }

    @Test
    void deduct_skuWithOwnLots_usesFefoEvenWithoutAggregate() {
        // 反向：本 SKU 有批次行但汇总台账为 0，仍必须走 FEFO（汇总口径不能盖过批次真值）。
        when(inventoryLotService.hasLotForSku("CAB-001", "SKU-L")).thenReturn(true);
        when(inventoryLotService.deductFefo("CAB-001", "SKU-L", 1, "ORDER", null))
                .thenReturn(new InventoryLotService.FefoDeductResult("BATCH-L"));

        Map<String, String> batches = inventoryService.deductForOrder("CAB-001",
                List.of(new RecognizedItem("SKU-L", 1, 1f)));

        assertEquals("BATCH-L", batches.get("SKU-L"));
        verify(inventoryRepository, never()).deductQuantityAtomic("CAB-001", "SKU-L", 1);
    }

    @Test
    void deduct_expirySaleBlockedSku_throwsConflictBeforeFefo() {
        // V599：无批次账本效期品宽限期满自动停售后，扣减入口 fail-closed，
        // 且必须在 FEFO 物化 LEGACY-OPENING 之前拦截。
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setId(new DeviceSkuInventoryId("CAB-001", "SKU-X"));
        inv.setQuantity(4);
        inv.setExpirySaleBlockedAt(java.time.Instant.now());
        when(inventoryRepository.findById(any())).thenReturn(Optional.of(inv));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> inventoryService.deductForOrder("CAB-001",
                        List.of(new RecognizedItem("SKU-X", 1, 1f)), "S1"));
        assertTrue(ex.getReason().contains("sale blocked"));
        verify(inventoryLotService, never()).deductFefo(any(), any(), anyInt(), any(), any());
        verify(inventoryRepository, never()).deductQuantityAtomic(any(), any(), anyInt());
    }

    @Test
    void deduct_busyLock_throwsConflict() {
        when(lockService.tryLock(eq(InventoryService.deviceLockKey("CAB-001")), anyLong(), anyLong())).thenReturn(false);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> inventoryService.deductForOrder("CAB-001",
                        List.of(new RecognizedItem("SKU-DEMO-001", 1, 1f))));
        assertTrue(ex.getReason().contains("库存繁忙"));
        verify(lockService, never()).unlock(any());
    }

    @Test
    void deduct_insufficient_throws() {
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setId(new DeviceSkuInventoryId("CAB-001", "SKU-DEMO-001"));
        inv.setQuantity(1);
        when(inventoryRepository.findById(any())).thenReturn(Optional.of(inv));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> inventoryService.deductForOrder("CAB-001",
                        List.of(new RecognizedItem("SKU-DEMO-001", 3, 1f)), "S1"));
        assertTrue(ex.getReason().contains("库存不足"));
        verify(lockService).unlock(InventoryService.deviceLockKey("CAB-001"));
    }

    @Test
    void adjust_reduceQty_returnsOriginalBatches() {
        // 第10轮批次1：无原订单扣减证据禁止回补造库存（fail-closed），只按原扣减流水限额回补；
        // 本用例无证据 ⇒ 不调 restoreToBatch，异常留痕但不阻断调整。
        when(inventoryLotService.restoreFromDeductedBatches(
                eq("CAB-001"), eq("SKU-DEMO-001"), eq("BATCH-A"), eq(1), isNull()))
                .thenReturn(InventoryLotService.RestoreOutcome.notHandled());

        Map<String, String> batches = inventoryService.adjustForOrder(
                "CAB-001",
                List.of(new RecognizedItem("SKU-DEMO-001", 2, 1f)),
                List.of(new RecognizedItem("SKU-DEMO-001", 1, 1f)),
                Map.of("SKU-DEMO-001", "BATCH-A"));

        assertEquals("BATCH-A", batches.get("SKU-DEMO-001"));
        verify(inventoryLotService).restoreFromDeductedBatches(
                "CAB-001", "SKU-DEMO-001", "BATCH-A", 1, null);
        verify(inventoryLotService, never()).restoreToBatch(any(), any(), any(), anyInt(), any(), any());
        verify(opsExceptionService).reportIndependent(
                eq("INVENTORY_MISMATCH"), eq("MEDIUM"), any(),
                eq("null:SKU-DEMO-001:no-evidence"), anyString(), anyString());
    }

    @Test
    void adjust_unchangedQty_stillReturnsOriginalBatches() {
        Map<String, String> batches = inventoryService.adjustForOrder(
                "CAB-001",
                List.of(new RecognizedItem("SKU-DEMO-001", 1, 1f)),
                List.of(new RecognizedItem("SKU-DEMO-001", 1, 1f)),
                Map.of("SKU-DEMO-001", "BATCH-KEEP"));

        assertEquals(Map.of("SKU-DEMO-001", "BATCH-KEEP"), batches);
        verify(inventoryLotService, never()).restoreToBatch(any(), any(), any(), anyInt(), any(), any());
        verify(inventoryLotService, never()).deductFefo(any(), any(), anyInt(), any(), any());
    }

    /** 退货回库的库存流水必须挂 order_id（否则 CROSS_LINK B 退款缺审计永久 FAIL）。 */
    @Test
    void restoreForOrder_passesOrderIdAsMovementRef() {
        when(inventoryLotService.restoreFromDeductedBatches(
                eq("CAB-001"), eq("SKU-DEMO-001"), eq("BATCH-A"), eq(2), eq("O-777")))
                .thenReturn(new InventoryLotService.RestoreOutcome(true, 2, 0));

        inventoryService.restoreForOrder("CAB-001",
                List.of(new RecognizedItem("SKU-DEMO-001", 2, 1f)),
                Map.of("SKU-DEMO-001", "BATCH-A"), "O-777");

        verify(inventoryLotService).restoreFromDeductedBatches(
                "CAB-001", "SKU-DEMO-001", "BATCH-A", 2, "O-777");
        verify(inventoryLotService, never()).restoreToBatch(any(), any(), any(), anyInt(), any(), any());
    }

    /** 2026-12-23 混合模式：有原订单扣减流水时按原批次限额回补，不再走新批次/汇总兜底。 */
    @Test
    void restoreForOrder_usesOriginalDeductionLimitWhenPresent() {
        when(inventoryLotService.restoreFromDeductedBatches(
                eq("CAB-001"), eq("SKU-DEMO-001"), eq("BATCH-A"), eq(2), eq("O-778")))
                .thenReturn(new InventoryLotService.RestoreOutcome(true, 2, 1));

        inventoryService.restoreForOrder("CAB-001",
                List.of(new RecognizedItem("SKU-DEMO-001", 2, 1f)),
                Map.of("SKU-DEMO-001", "BATCH-A"), "O-778");

        verify(inventoryLotService).restoreFromDeductedBatches(
                "CAB-001", "SKU-DEMO-001", "BATCH-A", 2, "O-778");
        verify(inventoryLotService, never()).restoreToBatch(any(), any(), any(), anyInt(), any(), any());
        // 被原扣减上限钳制（请求 2 只回 1）必须写异常留痕，不能静默少回
        verify(opsExceptionService).reportIndependent(
                eq("INVENTORY_MISMATCH"), eq("MEDIUM"), any(),
                eq("O-778:SKU-DEMO-001"), anyString(), anyString());
    }

    /** I1: 有 lot 账本可售不足时 409，禁止汇总表虚扣。 */
    @Test
    void deduct_lotLedgerInsufficient_doesNotTouchAggregateInventory() {
        // F4：判据从设备级改 SKU 级——本 SKU 有批次行即必须走 FEFO，汇总表不得虚扣。
        when(inventoryLotService.hasLotForSku("CAB-001", "SKU-DEMO-001")).thenReturn(true);
        when(inventoryLotService.deductFefo(eq("CAB-001"), eq("SKU-DEMO-001"), eq(2), anyString(), anyString()))
                .thenThrow(new ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "sellable lot inventory insufficient for sku=SKU-DEMO-001 need=2"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> inventoryService.deductForOrder("CAB-001",
                        List.of(new RecognizedItem("SKU-DEMO-001", 2, 1f)), "S-I1"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("sellable lot inventory insufficient"));
        // V599：扣减前先读汇总行判 expirySaleBlockedAt（只读、不写）
        verify(inventoryRepository).findById(any());
        verify(inventoryRepository, never()).save(any());
        verify(lockService).unlock(InventoryService.deviceLockKey("CAB-001"));
    }
}

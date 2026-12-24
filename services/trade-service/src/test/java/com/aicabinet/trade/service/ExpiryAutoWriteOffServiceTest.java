package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.PullOffTask;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * N-001：过期自动报废任务编排 + 配套告警。
 *
 * <p>钉住：① 候选按设备级幂等键调用 autoWriteOffExpiredLot；② 单批失败不阻塞其余批次；
 * ③ 幂等命中（已报废）记为跳过，不重复报废；④ 键集游标翻页；⑤ OPEN 下架任务超时
 * 按 taskId 去重上报 ops_exception；⑥ 无批次账本 SKU 聚合告警且归零自动结案。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExpiryAutoWriteOffServiceTest {

    @Mock private DeviceSkuLotMapper lotRepository;
    @Mock private PullOffTaskMapper pullOffTaskRepository;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private InventoryOpsService inventoryOpsService;
    @Mock private OpsExceptionService opsExceptionService;

    private ExpiryAutoWriteOffService service;

    @BeforeEach
    void setUp() {
        service = new ExpiryAutoWriteOffService(lotRepository, pullOffTaskRepository,
                inventoryRepository, inventoryOpsService, opsExceptionService, 7);
        when(pullOffTaskRepository.findOpenCreatedBefore(any(), anyInt())).thenReturn(List.of());
        when(inventoryRepository.findUntrackedShelfLifeInventory(anyInt())).thenReturn(List.of());
    }

    private static DeviceSkuLot lot(String lotId) {
        DeviceSkuLot lot = new DeviceSkuLot();
        lot.setLotId(lotId);
        lot.setDeviceId("D1");
        lot.setSkuId("SKU1");
        lot.setBatchNo("B1");
        lot.setQuantity(5);
        lot.setStatus("BLOCKED");
        lot.setExpiryDate(LocalDate.of(2026, 12, 1));
        return lot;
    }

    private static PullOffTask pullOffTask(long taskId) {
        PullOffTask task = new PullOffTask();
        task.setTaskId(taskId);
        task.setDeviceId("D9");
        task.setSkuId("SKU9");
        task.setLotId("L9");
        task.setBatchNo("B9");
        task.setQuantity(3);
        task.setReason("EXPIRED");
        task.setStatus("OPEN");
        task.setCreatedAt(Instant.parse("2026-12-01T00:00:00Z"));
        return task;
    }

    @Test
    void runOnce_candidateLot_callsAutoWriteOffWithIdempotencyKey() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), isNull(), isNull(), eq(200)))
                .thenReturn(List.of(lot("L1")));
        when(inventoryOpsService.autoWriteOffExpiredLot(eq("L1"), any(LocalDate.class),
                eq("EXPIRY_WRITEOFF:L1"))).thenReturn(true);

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(1, result.writtenOff());
        assertEquals(0, result.failed());
        verify(inventoryOpsService).autoWriteOffExpiredLot(eq("L1"), any(LocalDate.class),
                eq("EXPIRY_WRITEOFF:L1"));
        verify(opsExceptionService).resolveSystem(eq("EXPIRY_UNTRACKED_SKU"), eq("GLOBAL"), any());
    }

    @Test
    void runOnce_oneLotFails_continuesOthersAndCountsFailed() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), isNull(), isNull(), eq(200)))
                .thenReturn(List.of(lot("L1"), lot("L2")));
        when(inventoryOpsService.autoWriteOffExpiredLot(eq("L1"), any(LocalDate.class), any()))
                .thenThrow(new RuntimeException("boom"));
        when(inventoryOpsService.autoWriteOffExpiredLot(eq("L2"), any(LocalDate.class), any()))
                .thenReturn(true);

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(1, result.failed());
        assertEquals(1, result.writtenOff());
        verify(inventoryOpsService).autoWriteOffExpiredLot(eq("L2"), any(LocalDate.class), any());
    }

    @Test
    void runOnce_idempotentHit_countsSkippedNotWrittenOff() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), isNull(), isNull(), eq(200)))
                .thenReturn(List.of(lot("L1")));
        when(inventoryOpsService.autoWriteOffExpiredLot(eq("L1"), any(LocalDate.class), any()))
                .thenReturn(false);

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(0, result.writtenOff());
        assertEquals(1, result.skipped());
        assertEquals(0, result.failed());
    }

    @Test
    void runOnce_paginatesWithStableCursor() {
        DeviceSkuLot last = lot("L-200");
        List<DeviceSkuLot> page = new java.util.ArrayList<>();
        for (int i = 1; i <= 199; i++) {
            page.add(lot("L-" + i));
        }
        page.add(last);
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), isNull(), isNull(), eq(200)))
                .thenReturn(page);
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(),
                eq(last.getExpiryDate()), eq("L-200"), eq(200)))
                .thenReturn(List.of(lot("L-201")));
        when(inventoryOpsService.autoWriteOffExpiredLot(any(), any(), any())).thenReturn(true);

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(201, result.writtenOff());
        verify(lotRepository).findExpiredBlockedForAutoWriteOff(any(), any(),
                eq(last.getExpiryDate()), eq("L-200"), eq(200));
    }

    @Test
    void runOnce_overduePullOffTask_reportsOpsExceptionWithTaskDedupScope() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of());
        when(pullOffTaskRepository.findOpenCreatedBefore(any(), eq(500)))
                .thenReturn(List.of(pullOffTask(9)));

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(1, result.overdueTasks());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        // 任务创建于 2026-12-01，运行时已远超 96h ⇒ CRITICAL（48h HIGH / 96h CRITICAL 分级）
        verify(opsExceptionService).report(eq("PULL_OFF_TASK_OVERDUE"), eq("CRITICAL"), 
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("task:9"), eq("下架任务超期未处理"), detail.capture());
        assertTrue(detail.getValue().contains("taskId=9"));
        assertTrue(detail.getValue().contains("D9"));
    }

    @Test
    void runOnce_untrackedShelfLifeSku_reportsGlobalCardAndCounts() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of());
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("device_id", "D1");
        row.put("sku_id", "SKU-X");
        row.put("quantity", 4);
        row.put("shelf_life_days", 30);
        when(inventoryRepository.findUntrackedShelfLifeInventory(500)).thenReturn(List.of(row));

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(1, result.untrackedSkus());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(opsExceptionService).report(eq("EXPIRY_UNTRACKED_SKU"), eq("LOW"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("GLOBAL"), eq("有货 SKU 无批次账本（效期不可控）"), detail.capture());
        assertTrue(detail.getValue().contains("D1"));
        assertTrue(detail.getValue().contains("SKU-X"));
        verify(opsExceptionService, never()).resolveSystem(eq("EXPIRY_UNTRACKED_SKU"), eq("GLOBAL"), any());
        // 首次发现落标起算宽限，宽限内不自动停售
        verify(inventoryRepository).markExpiryUntrackedFirstSeen(eq("D1"), eq("SKU-X"), any());
        verify(inventoryRepository, never()).blockExpiryUntrackedSale(any(), any(), any());
        assertEquals(0, result.untrackedStopped());
    }

    @Test
    void runOnce_pullOffTask49hOld_reportsHighNotCritical() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of());
        PullOffTask task = pullOffTask(10);
        task.setCreatedAt(Instant.now().minus(java.time.Duration.ofHours(49)));
        when(pullOffTaskRepository.findOpenCreatedBefore(any(), eq(500)))
                .thenReturn(List.of(task));

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(1, result.overdueTasks());
        verify(opsExceptionService).report(eq("PULL_OFF_TASK_OVERDUE"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("task:10"), eq("下架任务超期未处理"), any());
    }

    @Test
    void runOnce_untrackedGraceExpired_autoStopsSaleAndRaisesHigh() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of());
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("device_id", "D1");
        row.put("sku_id", "SKU-X");
        row.put("quantity", 4);
        row.put("shelf_life_days", 30);
        row.put("expiry_untracked_first_seen_at",
                Instant.now().minus(java.time.Duration.ofDays(8)));
        when(inventoryRepository.findUntrackedShelfLifeInventory(500)).thenReturn(List.of(row));
        when(inventoryRepository.blockExpiryUntrackedSale(eq("D1"), eq("SKU-X"), any()))
                .thenReturn(1);

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(1, result.untrackedSkus());
        assertEquals(1, result.untrackedStopped());
        verify(inventoryRepository).blockExpiryUntrackedSale(eq("D1"), eq("SKU-X"), any());
        verify(inventoryRepository, never()).markExpiryUntrackedFirstSeen(any(), any(), any());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(opsExceptionService).report(eq("EXPIRY_UNTRACKED_SKU"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("GLOBAL"), eq("有货 SKU 无批次账本（效期不可控）"), detail.capture());
        assertTrue(detail.getValue().contains("已自动停售"));
    }

    @Test
    void runOnce_untrackedWithinGrace_noStopSaleLowCard() {
        when(lotRepository.findExpiredBlockedForAutoWriteOff(any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of());
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("device_id", "D1");
        row.put("sku_id", "SKU-X");
        row.put("quantity", 4);
        row.put("shelf_life_days", 30);
        row.put("expiry_untracked_first_seen_at",
                Instant.now().minus(java.time.Duration.ofDays(3)));
        when(inventoryRepository.findUntrackedShelfLifeInventory(500)).thenReturn(List.of(row));

        ExpiryAutoWriteOffService.Result result = service.runOnce();

        assertEquals(0, result.untrackedStopped());
        verify(inventoryRepository, never()).blockExpiryUntrackedSale(any(), any(), any());
        verify(opsExceptionService).report(eq("EXPIRY_UNTRACKED_SKU"), eq("LOW"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("GLOBAL"), eq("有货 SKU 无批次账本（效期不可控）"), any());
    }
}

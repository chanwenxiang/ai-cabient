package com.aicabinet.trade.service;

import com.aicabinet.common.dto.UpsertDeviceSkuInventoryRequest;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * G5 §7.24 发现修复的回归钉：admin PUT sku-inventory 的 quantity **不得直改列**——
 * 2026-12-23 混合模式：正向差额走盘盈调整单 + 审批（审批前库存不变），
 * 负向差额走 FEFO 报损并回写汇总。
 */
@ExtendWith(MockitoExtension.class)
class AdminInventoryQtyThroughLotTest {

    private static final String DEV = "EGTEST000001";
    private static final String SKU = "100099";

    @Mock private DeviceInfoMapper deviceRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private AdminAuditService auditService;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private SkuSceneLimitService skuSceneLimitService;
    @Mock private InventoryAdjustmentService inventoryAdjustmentService;

    private AdminDashboardService service;
    private DeviceSkuInventory inv;

    @BeforeEach
    void setUp() {
        service = new AdminDashboardService(
                deviceRepository, null, null, null, null, null, null, null, skuCatalogRepository, auditService, null, null, null, null, null, null, merchantScopeService, inventoryRepository, null, null, inventoryLotService, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, skuSceneLimitService, inventoryAdjustmentService);
        lenient().when(deviceRepository.selectById(DEV)).thenReturn(new DeviceInfo());
        lenient().when(skuCatalogRepository.selectById(SKU)).thenReturn(new com.aicabinet.trade.domain.SkuCatalog());
        inv = new DeviceSkuInventory();
        inv.setId(new com.aicabinet.trade.domain.DeviceSkuInventoryId(DEV, SKU));
        inv.setQuantity(3);
        inv.setCapacity(8);
        inv.setLowThreshold(2);
        lenient().when(inventoryRepository.findById(any()))
                .thenAnswer(x -> java.util.Optional.of(inv));
        lenient().when(inventoryRepository.update(isNull(), any())).thenReturn(1);
        lenient().when(inventoryAdjustmentService.requestGains(
                        anyString(), anyString(), anyLong(), anyString(), any(), anyString(), any()))
                .thenReturn(new InventoryAdjustmentService.GainRequestResult("IA-ADMIN-1", List.of()));
        lenient().doAnswer(x -> {
            int qty = x.getArgument(3);
            inv.setQuantity(inv.getQuantity() - qty);
            return null;
        }).when(inventoryLotService).pullOff(anyString(), anyString(), isNull(), anyInt(), any(), anyString());
        // V600：负向手工调库统一走 requestLoss（责任方 UNDETERMINED），阈值内即时落账调用 pullOff
        lenient().when(inventoryAdjustmentService.requestLoss(any(), any(), any(), any(), any(), any(),
                        any(), any(), any(), any(), any(), any()))
                .thenAnswer(x -> {
                    @SuppressWarnings("unchecked")
                    java.util.List<InventoryAdjustmentService.LossLine> lines = x.getArgument(11);
                    InventoryAdjustmentService.LossLine line = lines.get(0);
                    int delta = (line.expectedQuantity() == null ? 0 : line.expectedQuantity())
                            - line.countedQuantity();
                    if (delta > 0) {
                        inventoryLotService.pullOff((String) x.getArgument(0), line.skuId(),
                                null, delta, (Long) x.getArgument(2), "V600-LOSS");
                    }
                    return new InventoryAdjustmentService.LossRequestResult(null, List.of(), false, 0L, List.of());
                });
    }

    private static UpsertDeviceSkuInventoryRequest req(int quantity, String reason, String party) {
        return new UpsertDeviceSkuInventoryRequest(SKU, quantity, 8, 2, reason, party);
    }

    @Test
    void quantityChangeWithoutReason_rejects400() {
        var ex = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsertDeviceSkuInventory(1L, DEV, req(10, "  ", null)));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("原因"));
        verify(inventoryAdjustmentService, never()).requestGains(
                anyString(), anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void quantityDecreaseWithoutResponsibleParty_rejects400() {
        var ex = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsertDeviceSkuInventory(1L, DEV, req(1, "录入错误", null)));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("责任方"));
        verify(inventoryAdjustmentService, never()).requestLoss(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void quantityIncrease_goesThroughGainAdjustmentApproval() {
        var dto = service.upsertDeviceSkuInventory(1L, DEV,
                req(10, "录入错误", null));

        // 2026-12-23：正向差额只落盘盈调整单待审批，绝不直加可售库存
        verify(inventoryAdjustmentService).requestGains(
                eq(DEV), eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY), eq(1L),
                anyString(), isNull(), anyString(),
                argThat(lines -> lines != null && lines.size() == 1
                        && SKU.equals(lines.get(0).skuId())
                        && lines.get(0).countedQuantity() == 10
                        && Integer.valueOf(3).equals(lines.get(0).expectedQuantity())));
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        verify(inventoryLotService, never()).pullOff(anyString(), anyString(), any(), anyInt(), any(), anyString());
        assertEquals(3, inv.getQuantity(), "审批通过前库存不得增加");
        assertEquals(Boolean.TRUE, dto.pendingApproval());
        assertEquals("IA-ADMIN-1", dto.pendingApprovalDocNo());
    }

    @Test
    void quantityDecrease_goesThroughFefoPullOff() {
        service.upsertDeviceSkuInventory(1L, DEV, req(1, "破损纠错", "MERCHANT"));

        verify(inventoryAdjustmentService).requestLoss(eq(DEV),
                eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY), eq(1L),
                argThat(reason -> reason != null && reason.contains("原因：破损纠错")),
                isNull(), anyString(), eq("MERCHANT"),
                any(), isNull(), isNull(), eq("OTHER"),
                eq(List.of(new InventoryAdjustmentService.LossLine(SKU, 1, 3, null))));
        verify(inventoryLotService).pullOff(eq(DEV), eq(SKU), isNull(), eq(2), eq(1L), anyString());
        verify(inventoryAdjustmentService, never()).requestGains(anyString(), anyString(), any(), any(), any(), any(), any());
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        assertEquals(1, inv.getQuantity());
    }

    @Test
    void quantityUnchanged_noLedgerCall() {
        service.upsertDeviceSkuInventory(1L, DEV,
                new UpsertDeviceSkuInventoryRequest(SKU, 3, 8, 2));

        verify(inventoryAdjustmentService, never()).requestGains(anyString(), anyString(), any(), any(), any(), any(), any());
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        verify(inventoryLotService, never()).pullOff(anyString(), anyString(), any(), anyInt(), any(), anyString());
    }

    @Test
    void capacityOnly_noLedgerCall() {
        service.upsertDeviceSkuInventory(1L, DEV,
                new UpsertDeviceSkuInventoryRequest(SKU, null, 8, 5));

        verify(inventoryAdjustmentService, never()).requestGains(anyString(), anyString(), any(), any(), any(), any(), any());
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
        assertEquals(3, inv.getQuantity());
    }

    @Test
    void gainAdjustmentCarriesOperatorAndReason() {
        service.upsertDeviceSkuInventory(7L, DEV, req(5, "录入错误", null));

        verify(inventoryAdjustmentService).requestGains(
                eq(DEV), eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY), eq(7L),
                argThat(reason -> reason != null && reason.contains("盘盈 +2")
                        && reason.contains("原因：录入错误")),
                isNull(), anyString(),
                argThat(lines -> lines != null && lines.size() == 1
                        && lines.get(0).countedQuantity() == 5
                        && Integer.valueOf(3).equals(lines.get(0).expectedQuantity())));
    }

    // ── 分叉行：该柜已有批次账本，但本 SKU 一条没建（2026-10-26 雪碧实测） ──────────

    @Test
    void divergedSkuWithoutLots_increaseStillRequiresGainApproval() {
        when(inventoryLotService.hasLotForSku(DEV, SKU)).thenReturn(false);

        service.upsertDeviceSkuInventory(1L, DEV, req(5, "录入错误", null));

        verify(inventoryAdjustmentService).requestGains(
                eq(DEV), eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY), eq(1L),
                anyString(), isNull(), anyString(),
                argThat(lines -> lines != null && lines.size() == 1
                        && lines.get(0).countedQuantity() == 5
                        && Integer.valueOf(3).equals(lines.get(0).expectedQuantity())));
        verify(inventoryLotService, never()).addRestock(anyString(), anyString(), any());
    }

    @Test
    void divergedSkuWithoutLots_requestZeroDecreasesViaFefo() {
        service.upsertDeviceSkuInventory(1L, DEV, req(0, "清零纠错", "SUPPLIER"));

        verify(inventoryAdjustmentService).requestLoss(eq(DEV),
                eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY), eq(1L), anyString(),
                isNull(), anyString(), eq("SUPPLIER"),
                any(), isNull(), isNull(), eq("OTHER"),
                eq(List.of(new InventoryAdjustmentService.LossLine(SKU, 0, 3, null))));
        verify(inventoryLotService).pullOff(eq(DEV), eq(SKU), isNull(), eq(3), eq(1L), anyString());
        verify(inventoryAdjustmentService, never()).requestGains(anyString(), anyString(), any(), any(), any(), any(), any());
        assertEquals(0, inv.getQuantity());
    }

    @Test
    void ledgeredSku_stillDeltasAgainstBook() {
        when(inventoryLotService.hasLotForSku(DEV, SKU)).thenReturn(true);
        when(inventoryLotService.sellableQuantity(DEV, SKU)).thenReturn(3);

        service.upsertDeviceSkuInventory(1L, DEV, req(5, "录入错误", null));

        verify(inventoryAdjustmentService).requestGains(
                eq(DEV), eq(InventoryAdjustmentService.SOURCE_ADMIN_INVENTORY), eq(1L),
                anyString(), isNull(), anyString(),
                argThat(lines -> lines != null && lines.size() == 1
                        && lines.get(0).countedQuantity() == 5
                        && Integer.valueOf(3).equals(lines.get(0).expectedQuantity())));
        assertTrue(inv.getQuantity() == 3);
    }

    @Test
    void metadataUpdate_versionConflict_returns409() {
        when(inventoryRepository.update(isNull(), any())).thenReturn(0);

        org.springframework.web.server.ResponseStatusException ex = assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsertDeviceSkuInventory(1L, DEV,
                        new UpsertDeviceSkuInventoryRequest(SKU, 3, 9, 2)));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
    }
}

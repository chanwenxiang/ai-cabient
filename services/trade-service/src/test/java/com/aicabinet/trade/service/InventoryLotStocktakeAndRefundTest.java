package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.domain.DeviceSkuInventoryId;
import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.InventoryMovement;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.InventoryMovementMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 2026-12-23 混合模式回归：
 * ① 盘点盘盈不允许绕过审批直接加可售库存（原语层 fail-closed）；
 * ② 退款回库只能回补原订单扣减过的批次与数量（超限钳制，不向新批次凭空加货）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InventoryLotStocktakeAndRefundTest {

    private static final String DEV = "CAB-MIXED";
    private static final String SKU = "SKU-A";

    @Mock private DeviceSkuLotMapper lotRepository;
    @Mock private InventoryMovementMapper movementRepository;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private PullOffTaskMapper pullOffTaskRepository;
    @Mock private DeviceSlotMapper slotRepository;
    @Mock private DistributedLockService distributedLockService;

    private InventoryLotService service;
    private final Map<String, DeviceSkuLot> lots = new LinkedHashMap<>();
    private DeviceSkuInventory aggregate;

    @BeforeEach
    void setUp() {
        service = new InventoryLotService(lotRepository, movementRepository, inventoryRepository,
                skuCatalogRepository, pullOffTaskRepository, slotRepository, distributedLockService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);

        DeviceSkuLot other = new DeviceSkuLot();
        other.setLotId("L-OTHER");
        other.setDeviceId(DEV);
        other.setSkuId("SKU-B");
        other.setBatchNo("B-OTHER");
        other.setQuantity(7);
        when(lotRepository.findByDeviceId(DEV)).thenReturn(List.of(other));
        when(lotRepository.findByDeviceIdAndSkuIdOrderByExpiryDateAsc(DEV, SKU))
                .thenAnswer(inv -> new ArrayList<>(lots.values()));
        when(lotRepository.findByDeviceIdAndSkuIdAndBatchNo(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(lots.get(inv.getArgument(2))));
        when(lotRepository.save(any(DeviceSkuLot.class))).thenAnswer(inv -> {
            DeviceSkuLot lot = inv.getArgument(0);
            lots.put(lot.getBatchNo(), lot);
            return 1;
        });
        when(lotRepository.sumSellableQuantity(DEV, SKU))
                .thenAnswer(inv -> lots.values().stream().mapToInt(DeviceSkuLot::getQuantity).sum());
        when(lotRepository.increaseQuantityAtomic(anyString(), anyInt())).thenAnswer(inv -> {
            String lotId = inv.getArgument(0);
            int add = inv.getArgument(1);
            lots.values().stream().filter(l -> lotId.equals(l.getLotId())).findFirst()
                    .ifPresent(l -> l.setQuantity(l.getQuantity() + add));
            return 1;
        });

        aggregate = new DeviceSkuInventory();
        aggregate.setId(new DeviceSkuInventoryId(DEV, SKU));
        aggregate.setQuantity(5);
        aggregate.setVersion(0);
        when(inventoryRepository.findById(aggregate.getId())).thenReturn(Optional.of(aggregate));
        when(inventoryRepository.save(any(DeviceSkuInventory.class))).thenAnswer(inv -> inv.getArgument(0));

        SkuCatalog sku = new SkuCatalog();
        sku.setShelfLifeDays(30);
        when(skuCatalogRepository.findById(SKU)).thenReturn(Optional.of(sku));
    }

    private static DeviceSkuLot lot(String lotId, String batch, int qty) {
        DeviceSkuLot l = new DeviceSkuLot();
        l.setLotId(lotId);
        l.setDeviceId(DEV);
        l.setSkuId(SKU);
        l.setBatchNo(batch);
        l.setStatus(qty > 0 ? "ON_SALE" : "DEPLETED");
        l.setQuantity(qty);
        l.setExpiryDate(LocalDate.now().plusDays(30));
        return l;
    }

    private static InventoryMovement movement(String batch, String type, int delta) {
        InventoryMovement m = new InventoryMovement();
        m.setDeviceId(DEV);
        m.setSkuId(SKU);
        m.setBatchNo(batch);
        m.setMovementType(type);
        m.setDeltaQty(delta);
        m.setRefType("ORDER");
        m.setRefId("O-1");
        return m;
    }

    @Test
    void stocktakeAdjust_positiveDelta_rejectsAtPrimitiveLevelWithoutMovement() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.stocktakeAdjust(DEV, SKU, 7, 1L, "REF-POS", 5));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("盘盈") && ex.getReason().contains("审批"));
        verify(movementRepository, never()).save(any());
    }

    @Test
    void stocktakeAdjust_positiveExpectedMismatch_stillRejectsWithConflict() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.stocktakeAdjust(DEV, SKU, 7, 1L, "REF-POS", 4));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("台账已变化"));
    }

    @Test
    void restoreFromDeductedBatches_spreadsAcrossOriginalBatchesAndClampsToOriginalQty() {
        lots.put("B-A", lot("L-A", "B-A", 0));
        lots.put("B-B", lot("L-B", "B-B", 0));
        when(movementRepository.findByRefTypeAndRefIdAndDeviceIdAndSkuIdOrderByMovementIdAsc(
                "ORDER", "O-1", DEV, SKU))
                .thenReturn(List.of(
                        movement("B-A", "SALE", -2),
                        movement("B-B", "SALE", -1),
                        movement("B-A", "REFUND", 1)));

        InventoryLotService.RestoreOutcome restored =
                service.restoreFromDeductedBatches(DEV, SKU, "B-A", 5, "O-1");

        assertTrue(restored.handled());
        assertEquals(2, restored.restored(), "原扣减 3、已回 1，最多只能再回 2（A 余 1 + B 余 1）");
        assertEquals(5, restored.requested());
        assertEquals(3, restored.shortfall(), "被钳制的缺口必须可被调用方感知并留异常");
        assertEquals(1, lots.get("B-A").getQuantity());
        assertEquals(1, lots.get("B-B").getQuantity());
        ArgumentCaptor<InventoryMovement> cap = ArgumentCaptor.forClass(InventoryMovement.class);
        verify(movementRepository, times(2)).save(cap.capture());
        assertTrue(cap.getAllValues().stream().allMatch(m -> "REFUND".equals(m.getMovementType())
                && m.getDeltaQty() > 0 && "ORDER".equals(m.getRefType()) && "O-1".equals(m.getRefId())));
        assertEquals(2, aggregate.getQuantity());
    }

    @Test
    void restoreFromDeductedBatches_allDeductedAlreadyRestored_restoresNothing() {
        when(movementRepository.findByRefTypeAndRefIdAndDeviceIdAndSkuIdOrderByMovementIdAsc(
                "ORDER", "O-1", DEV, SKU))
                .thenReturn(List.of(
                        movement("B-A", "SALE", -2),
                        movement("B-A", "REFUND", 2)));

        InventoryLotService.RestoreOutcome restored =
                service.restoreFromDeductedBatches(DEV, SKU, "B-A", 2, "O-1");

        assertTrue(restored.handled());
        assertEquals(0, restored.restored());
        assertEquals(2, restored.shortfall());
        verify(movementRepository, never()).save(any());
    }

    @Test
    void restoreFromDeductedBatches_noMovements_returnsEmptyForLegacyFallback() {
        when(movementRepository.findByRefTypeAndRefIdAndDeviceIdAndSkuIdOrderByMovementIdAsc(
                "ORDER", "O-1", DEV, SKU)).thenReturn(List.of());

        InventoryLotService.RestoreOutcome restored =
                service.restoreFromDeductedBatches(DEV, SKU, "B-A", 2, "O-1");

        assertTrue(!restored.handled());
        verify(movementRepository, never()).save(any());
    }

    @Test
    void restoreFromDeductedBatches_onlyRefundKept_returnsEmptyForLegacyFallback() {
        when(movementRepository.findByRefTypeAndRefIdAndDeviceIdAndSkuIdOrderByMovementIdAsc(
                "ORDER", "O-1", DEV, SKU))
                .thenReturn(List.of(movement("B-A", "REFUND_KEPT", 0)));

        InventoryLotService.RestoreOutcome restored =
                service.restoreFromDeductedBatches(DEV, SKU, "B-A", 2, "O-1");

        assertTrue(!restored.handled(), "仅 REFUND_KEPT 不代表批次扣减口径，应回落旧兜底");
        verify(movementRepository, never()).save(any());
    }
}

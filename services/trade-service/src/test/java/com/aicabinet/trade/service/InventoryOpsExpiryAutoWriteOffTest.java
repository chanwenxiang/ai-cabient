package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.InventoryMovementMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseInboundLineMapper;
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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * N-001：过期批次自动报废原语。
 *
 * <p>钉住：① 成功路径走与人工 writeOff 同一套原语（设备锁 → lotService.writeOffLots →
 * inventory_write_off(reason=EXPIRED, category=EXPIRED, cost=unitCost*qty, operatorId=null)）；
 * ② 幂等键命中（重复 job）不双报废；③ 条件不再满足/锁忙不动库存；
 * ④ 并发扣减失败（409）时不留 write_off 行。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InventoryOpsExpiryAutoWriteOffTest {

    @Mock private InventoryLotService lotService;
    @Mock private DeviceValidationService deviceValidationService;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private InventoryWriteOffMapper writeOffRepository;
    @Mock private MerchantOpsPolicyService opsPolicyService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private WarehouseService warehouseService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private WarehouseInboundLineMapper inboundLineRepository;
    @Mock private DeviceSkuLotMapper lotRepository;
    @Mock private InventoryMovementMapper movementRepository;
    @Mock private InventoryAdjustmentService inventoryAdjustmentService;

    private InventoryOpsService service;

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
    private static final String KEY = "EXPIRY_WRITEOFF:L1";

    @BeforeEach
    void setUp() {
        service = new InventoryOpsService(lotService, deviceValidationService, skuCatalogRepository,
                inventoryRepository, writeOffRepository, opsPolicyService, distributedLockService,
                warehouseService, merchantScopeService, inboundLineRepository, lotRepository,
                movementRepository, inventoryAdjustmentService);
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
    }

    private static DeviceSkuLot lot(String lotId, String status, int qty, LocalDate expiry) {
        DeviceSkuLot lot = new DeviceSkuLot();
        lot.setLotId(lotId);
        lot.setDeviceId("D1");
        lot.setSkuId("SKU1");
        lot.setBatchNo("B1");
        lot.setStatus(status);
        lot.setQuantity(qty);
        lot.setExpiryDate(expiry);
        return lot;
    }

    @Test
    void autoWriteOffExpiredLot_success_reusesWriteOffPrimitiveAndWritesExpiredRecord() {
        DeviceSkuLot expired = lot("L1", "BLOCKED", 5, TODAY.minusDays(1));
        when(lotRepository.findById("L1")).thenReturn(Optional.of(expired));
        when(movementRepository.existsByRefTypeAndRefId("WRITE_OFF", KEY)).thenReturn(false);
        SkuCatalog sku = new SkuCatalog();
        sku.setPurchaseCostCents(100);
        when(skuCatalogRepository.findById("SKU1")).thenReturn(Optional.of(sku));
        when(lotService.resolveDeviceBatchCostCents("D1", "SKU1", "B1", 5)).thenReturn(500L);
        when(writeOffRepository.save(any(InventoryWriteOff.class))).thenAnswer(inv -> inv.getArgument(0));

        boolean done = service.autoWriteOffExpiredLot("L1", TODAY, KEY);

        assertTrue(done);
        verify(lotService).writeOffLots("D1", "SKU1", "B1", 5, null, KEY);
        ArgumentCaptor<InventoryWriteOff> captor = ArgumentCaptor.forClass(InventoryWriteOff.class);
        verify(writeOffRepository).save(captor.capture());
        InventoryWriteOff entry = captor.getValue();
        assertEquals("D1", entry.getDeviceId());
        assertEquals("SKU1", entry.getSkuId());
        assertEquals("B1", entry.getBatchNo());
        assertEquals(5, entry.getQuantity());
        assertEquals("EXPIRED", entry.getReason());
        assertEquals("EXPIRED", entry.getReasonCategory());
        assertEquals(500, entry.getCostCents());
        assertNull(entry.getOperatorId(), "系统自动报废无操作人，operatorId 应为 null");
        verify(distributedLockService).unlock(InventoryService.deviceLockKey("D1"));
        // 系统任务不走运营范围闸
        verifyNoInteractions(merchantScopeService);
    }

    @Test
    void autoWriteOffExpiredLot_idempotencyKeyHit_secondRunDoesNotDoubleWriteOff() {
        DeviceSkuLot expired = lot("L1", "BLOCKED", 5, TODAY.minusDays(1));
        when(lotRepository.findById("L1")).thenReturn(Optional.of(expired));
        when(movementRepository.existsByRefTypeAndRefId("WRITE_OFF", KEY)).thenReturn(true);

        boolean done = service.autoWriteOffExpiredLot("L1", TODAY, KEY);

        assertFalse(done);
        verify(lotService, never()).writeOffLots(anyString(), anyString(), anyString(), eq(5), any(), anyString());
        verify(writeOffRepository, never()).save(any());
    }

    @Test
    void autoWriteOffExpiredLot_notBlockedOrNotExpiredOrZeroQty_returnsFalse() {
        when(lotRepository.findById("L1")).thenReturn(Optional.of(lot("L1", "ON_SALE", 5, TODAY.minusDays(1))));
        assertFalse(service.autoWriteOffExpiredLot("L1", TODAY, KEY));

        when(lotRepository.findById("L2")).thenReturn(Optional.of(lot("L2", "BLOCKED", 5, TODAY)));
        assertFalse(service.autoWriteOffExpiredLot("L2", TODAY, KEY));

        when(lotRepository.findById("L3")).thenReturn(Optional.of(lot("L3", "BLOCKED", 0, TODAY.minusDays(1))));
        assertFalse(service.autoWriteOffExpiredLot("L3", TODAY, KEY));

        verify(lotService, never()).writeOffLots(anyString(), anyString(), anyString(), eq(5), any(), anyString());
        verify(writeOffRepository, never()).save(any());
    }

    @Test
    void autoWriteOffExpiredLot_lockBusy_skipsWithoutTouchingStock() {
        DeviceSkuLot expired = lot("L1", "BLOCKED", 5, TODAY.minusDays(1));
        when(lotRepository.findById("L1")).thenReturn(Optional.of(expired));
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(false);

        boolean done = service.autoWriteOffExpiredLot("L1", TODAY, KEY);

        assertFalse(done);
        verify(lotService, never()).writeOffLots(anyString(), anyString(), anyString(), eq(5), any(), anyString());
        verify(writeOffRepository, never()).save(any());
        verify(distributedLockService, never()).unlock(anyString());
    }

    @Test
    void autoWriteOffExpiredLot_concurrentDeductConflict_propagatesAndWritesNoRecord() {
        DeviceSkuLot expired = lot("L1", "BLOCKED", 5, TODAY.minusDays(1));
        when(lotRepository.findById("L1")).thenReturn(Optional.of(expired));
        when(movementRepository.existsByRefTypeAndRefId("WRITE_OFF", KEY)).thenReturn(false);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "批次库存不足"))
                .when(lotService).writeOffLots("D1", "SKU1", "B1", 5, null, KEY);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.autoWriteOffExpiredLot("L1", TODAY, KEY));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(writeOffRepository, never()).save(any());
        verify(distributedLockService).unlock(InventoryService.deviceLockKey("D1"));
    }
}

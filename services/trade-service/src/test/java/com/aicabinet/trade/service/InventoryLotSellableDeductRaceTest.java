package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceSkuLot;
import com.aicabinet.trade.domain.InventoryMovement;
import com.aicabinet.trade.mapper.DeviceSlotMapper;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.mapper.InventoryMovementMapper;
import com.aicabinet.trade.mapper.PullOffTaskMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 销售扣减竞态（2026-12-24 集成接线）：读到可售后批次被过期扫描置 BLOCKED，
 * 带 status 谓词的原子扣必须 0 行且重试复检放弃，不得误售过期批次；
 * 单纯数量竞争（仍可售）则按最新量重试成功。下架/报损走无谓词原方法，不受影响。
 */
@ExtendWith(MockitoExtension.class)
class InventoryLotSellableDeductRaceTest {

    @Mock private DeviceSkuLotMapper lotRepository;
    @Mock private InventoryMovementMapper movementRepository;
    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private PullOffTaskMapper pullOffTaskRepository;
    @Mock private DeviceSlotMapper slotRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private InventoryLotService self;

    private InventoryLotService service;

    @BeforeEach
    void setUp() {
        service = new InventoryLotService(lotRepository, movementRepository, inventoryRepository,
                skuCatalogRepository, pullOffTaskRepository, slotRepository,
                distributedLockService, self);
        when(distributedLockService.tryLock(any(), eq(60L), eq(5L))).thenReturn(true);
    }

    private DeviceSkuLot lot(String status, int quantity) {
        DeviceSkuLot lot = new DeviceSkuLot();
        lot.setLotId("L1");
        lot.setDeviceId("DEV-RACE");
        lot.setSkuId("SKU-RACE");
        lot.setBatchNo("B-RACE");
        lot.setQuantity(quantity);
        lot.setStatus(status);
        lot.setExpiryDate(LocalDate.now().plusDays(30));
        return lot;
    }

    @Test
    @DisplayName("扣减时批次已被置 BLOCKED ⇒ 0 行+复检放弃，整单 409 且无流水")
    void blockedBetweenReadAndDeduct_conflictNoMovement() {
        when(lotRepository.findByDeviceIdAndSkuIdOrderByExpiryDateAsc("DEV-RACE", "SKU-RACE"))
                .thenReturn(List.of(lot("ON_SALE", 5)));
        when(lotRepository.deductSellableQuantityAtomic("L1", 2)).thenReturn(0);
        when(lotRepository.findById("L1")).thenReturn(Optional.of(lot("BLOCKED", 5)));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.deductFefo("DEV-RACE", "SKU-RACE", 2, "ORDER", "O-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(lotRepository, times(1)).deductSellableQuantityAtomic(anyString(), anyInt());
        verify(lotRepository, never()).deductQuantityAtomic(anyString(), anyInt());
        verify(movementRepository, never()).save(any(InventoryMovement.class));
    }

    @Test
    @DisplayName("数量竞争但仍可售 ⇒ 按最新量重试成功")
    void quantityRaceStillSellable_retrySucceeds() {
        when(lotRepository.findByDeviceIdAndSkuIdOrderByExpiryDateAsc("DEV-RACE", "SKU-RACE"))
                .thenReturn(List.of(lot("ON_SALE", 5)));
        when(lotRepository.deductSellableQuantityAtomic("L1", 2)).thenReturn(0, 1);
        when(lotRepository.findById("L1")).thenReturn(Optional.of(lot("NEAR_EXPIRY", 3)));

        InventoryLotService.FefoDeductResult result =
                service.deductFefo("DEV-RACE", "SKU-RACE", 2, "ORDER", "O-2");

        assertEquals("B-RACE", result.primaryBatch());
        verify(lotRepository, times(2)).deductSellableQuantityAtomic("L1", 2);
        verify(movementRepository).save(any(InventoryMovement.class));
    }
}

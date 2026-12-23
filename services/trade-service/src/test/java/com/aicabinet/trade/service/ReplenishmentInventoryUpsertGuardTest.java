package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceInventoryDto;
import com.aicabinet.trade.domain.DeviceSkuInventory;
import com.aicabinet.trade.mapper.DeviceSkuInventoryMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 2026-12-24 原语层收口：无批次账本的柜机也不能通过 upsertInventory 直接把可售数量调高，
 * 正向增加必须走盘盈调整单审批；只允许数量不变时改容量/阈值元数据。
 */
@ExtendWith(MockitoExtension.class)
class ReplenishmentInventoryUpsertGuardTest {

    private static final String DEVICE_ID = "DEV-UPSERT";
    private static final String SKU_ID = "SKU-UPSERT";

    @Mock private DeviceSkuInventoryMapper inventoryRepository;
    @Mock private InventoryLotService inventoryLotService;

    private ReplenishmentService service;

    @BeforeEach
    void setUp() {
        service = new ReplenishmentService(
                inventoryRepository, null, null, null, null, inventoryLotService, null, null,
                new ObjectMapper(), null, null, null, null, null, null, null, null, null, null, null);
    }

    private DeviceSkuInventory inventory(int quantity) {
        DeviceSkuInventory inv = new DeviceSkuInventory();
        inv.setDeviceId(DEVICE_ID);
        inv.setSkuId(SKU_ID);
        inv.setQuantity(quantity);
        inv.setCapacity(8);
        inv.setLowThreshold(2);
        return inv;
    }

    @Test
    void nonLotCabinet_directIncrease_rejectedAndNotSaved() {
        DeviceSkuInventory inv = inventory(3);
        when(inventoryRepository.findById(any())).thenReturn(Optional.of(inv));
        when(inventoryLotService.deviceUsesLotLedger(DEVICE_ID)).thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.upsertInventory(1L,
                        new DeviceInventoryDto(DEVICE_ID, SKU_ID, 5, 8, 2, null, inv.getVersion(),
                                null, null, null, null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(inventoryRepository, never()).save(any());
    }

    @Test
    void nonLotCabinet_sameQuantity_metadataUpdateAllowed() {
        DeviceSkuInventory inv = inventory(3);
        when(inventoryRepository.findById(any())).thenReturn(Optional.of(inv));
        when(inventoryLotService.deviceUsesLotLedger(DEVICE_ID)).thenReturn(false);
        when(inventoryLotService.lotLedgerSkuIds(DEVICE_ID)).thenReturn(Set.of());
        when(inventoryRepository.save(any(DeviceSkuInventory.class))).thenAnswer(x -> x.getArgument(0));

        DeviceInventoryDto result = service.upsertInventory(1L,
                new DeviceInventoryDto(DEVICE_ID, SKU_ID, 3, 12, 4, null, inv.getVersion(),
                        null, null, null, null));

        assertEquals(3, result.quantity());
        assertEquals(12, result.capacity());
        assertEquals(4, result.lowThreshold());
        verify(inventoryRepository).save(inv);
    }
}

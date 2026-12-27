package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.DeviceSkuLotMapper;
import com.aicabinet.trade.support.ScheduleZones;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 效期统计必须按上海业务日，不得随容器默认时区漂移一天。 */
class InventoryLotServiceBusinessDateTest {

    @Test
    void expiryCounts_useBusinessZoneDate() {
        DeviceSkuLotMapper lotRepository = mock(DeviceSkuLotMapper.class);
        InventoryLotService service = new InventoryLotService(
                lotRepository, null, null, null, null, null, null, null);
        LocalDate before = LocalDate.now(ScheduleZones.ZONE);
        when(lotRepository.countExpiredWithStock(any(LocalDate.class))).thenReturn(3L);
        when(lotRepository.countNearExpiry(any(LocalDate.class), any(LocalDate.class))).thenReturn(5L);

        assertEquals(3L, service.countExpiredLotsWithStock());
        assertEquals(5L, service.countNearExpiryLots());
        LocalDate after = LocalDate.now(ScheduleZones.ZONE);

        ArgumentCaptor<LocalDate> expiredDate = ArgumentCaptor.forClass(LocalDate.class);
        verify(lotRepository).countExpiredWithStock(expiredDate.capture());
        ArgumentCaptor<LocalDate> nearFrom = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> nearTo = ArgumentCaptor.forClass(LocalDate.class);
        verify(lotRepository).countNearExpiry(nearFrom.capture(), nearTo.capture());

        // 同一天内 before == after，不能用 Set.of（重复元素直接抛 IllegalArgumentException）
        assertTrue(expiredDate.getValue().equals(before) || expiredDate.getValue().equals(after));
        assertTrue(nearFrom.getValue().equals(before) || nearFrom.getValue().equals(after));
        assertEquals(nearFrom.getValue().plusDays(7), nearTo.getValue());
    }
}

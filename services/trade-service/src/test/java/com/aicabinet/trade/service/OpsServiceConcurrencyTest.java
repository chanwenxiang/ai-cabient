package com.aicabinet.trade.service;

import com.aicabinet.trade.client.DeviceServiceClient;
import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpsServiceConcurrencyTest {

    @Mock private SessionService sessionService;
    @Mock private DeviceValidationService deviceValidationService;
    @Mock private DeviceServiceClient deviceClient;
    @Mock private ShoppingSessionMapper sessionRepository;
    @Mock private ReplenishmentTaskMapper taskRepository;
    @Mock private com.aicabinet.trade.mapper.SkuCatalogMapper skuCatalogRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApiRateLimitService apiRateLimitService;

    private OpsService service;

    @BeforeEach
    void setUp() {
        service = new OpsService(sessionService, deviceValidationService, deviceClient,
                sessionRepository, taskRepository, skuCatalogRepository, distributedLockService, null,
                apiRateLimitService,
                new DisplaySnapshotHelper(
                        org.mockito.Mockito.mock(com.aicabinet.trade.mapper.DeviceInfoMapper.class),
                        org.mockito.Mockito.mock(com.aicabinet.trade.mapper.MerchantMapper.class)));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void openDoorForRestockAsUser_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                ReplenishmentService.replenishmentTaskLockKey(9L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.openDoorForRestockAsUser(1L, "DEV-1", 9L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void openDoorForRestockAsUser_whenDeviceOpenLockBusy_rejectsAndReleasesTaskLock() {
        // 补货与消费者/盘点/运维共用设备开门锁：消费者正开门时补货明确 409，不落库不下发
        when(distributedLockService.tryLock(
                ReplenishmentService.replenishmentTaskLockKey(11L), 60L, 5L))
                .thenReturn(true);
        when(distributedLockService.tryLock(
                SessionService.sessionOpenLockKey("DEV-3"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.openDoorForRestockAsUser(1L, "DEV-3", 11L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("设备开门处理中，请稍后重试", ex.getReason());
        verify(distributedLockService).unlock(ReplenishmentService.replenishmentTaskLockKey(11L));
        verify(deviceClient, org.mockito.Mockito.never())
                .requestOpenDoorStock(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void openDoorForRestockAsUser_whenTaskMissing_unlocksBothLocksInReverseOrder() {
        when(distributedLockService.tryLock(
                ReplenishmentService.replenishmentTaskLockKey(10L), 60L, 5L))
                .thenReturn(true);
        when(distributedLockService.tryLock(
                SessionService.sessionOpenLockKey("DEV-2"), 60L, 5L))
                .thenReturn(true);
        ReplenishmentTask task = new ReplenishmentTask();
        task.setTaskId(10L);
        task.setStatus("PENDING");
        when(deviceValidationService.ensureRestockDoorAllowed("DEV-2", 10L, 1L)).thenReturn(task);
        when(taskRepository.findByIdForUpdate(10L)).thenReturn(java.util.Optional.empty());

        assertThrows(ResponseStatusException.class,
                () -> service.openDoorForRestockAsUser(1L, "DEV-2", 10L));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(distributedLockService);
        order.verify(distributedLockService)
                .tryLock(ReplenishmentService.replenishmentTaskLockKey(10L), 60L, 5L);
        order.verify(distributedLockService)
                .tryLock(SessionService.sessionOpenLockKey("DEV-2"), 60L, 5L);
        order.verify(distributedLockService).unlock(SessionService.sessionOpenLockKey("DEV-2"));
        order.verify(distributedLockService).unlock(ReplenishmentService.replenishmentTaskLockKey(10L));
    }
}

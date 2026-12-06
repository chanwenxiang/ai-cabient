package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseMovement;
import com.aicabinet.trade.mapper.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WarehouseStockConcurrencyTest {

    @Mock private WarehouseMapper warehouseRepository;
    @Mock private WarehouseInventoryMapper inventoryRepository;
    @Mock private WarehouseInboundMapper inboundRepository;
    @Mock private WarehouseInboundLineMapper inboundLineRepository;
    @Mock private WarehouseOutboundMapper outboundRepository;
    @Mock private WarehouseOutboundLineMapper outboundLineRepository;
    @Mock private WarehouseMovementMapper movementRepository;
    @Mock private DeviceSkuInventoryMapper deviceInventoryRepository;
    @Mock private ReplenishmentTaskMapper taskRepository;
    @Mock private ReplenishmentRouteMapper routeRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private DeviceSlotService deviceSlotService;
    @Mock private SalesVelocityService salesVelocityService;
    @Mock private InTransitService inTransitService;
    @Mock private InventoryLotService inventoryLotService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private DisplaySnapshotHelper displaySnapshotHelper;
    @Mock private WarehouseManagerMapper warehouseManagerRepository;
    @Mock private WarehouseBinMapper binRepository;
    @Mock private WarehouseBinStockMapper binStockRepository;

    private WarehouseService service;

    @BeforeEach
    void setUp() {
        service = new WarehouseService(warehouseRepository, inventoryRepository,
                inboundRepository, inboundLineRepository, outboundRepository, outboundLineRepository,
                movementRepository, deviceInventoryRepository, taskRepository, routeRepository, skuCatalogRepository,
                deviceSlotService, salesVelocityService, inTransitService, inventoryLotService, distributedLockService,
                displaySnapshotHelper,
                null /*deviceInfo*/, null /*supplierId*/, null /*userInfo*/, null /*permission*/,
                null /*scope*/, null /*audit*/, warehouseManagerRepository, binRepository,
                binStockRepository, null /*self*/);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        // P1-31：写路径仓闸门改为「你是该仓负责人」，本类测的是锁冲突语义，权限默认放行。
        org.mockito.Mockito.lenient()
                .when(warehouseManagerRepository.isManager(
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);
    }

    @Test
    void adjustStocktake_whenStockLockBusy_rejectsWithConflict() {
        Warehouse wh = new Warehouse();
        wh.setWarehouseId("WH-1");
        when(warehouseRepository.findById("WH-1")).thenReturn(Optional.of(wh));
        when(binRepository.findById(1L)).thenReturn(Optional.of(bin("WH-1")));
        when(distributedLockService.tryLock(
                WarehouseService.stockLockKey("WH-1", "SKU-1", "B-1"), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adjustStocktake(new WarehouseService.StocktakeAdjustCommand(
                        "WH-1", new WarehouseService.LotSpec("SKU-1", "B-1",
                                LocalDate.now(), LocalDate.now().plusDays(30)),
                        8, 1L, 1L, 99L, null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    private WarehouseBin bin(String warehouseId) {
        WarehouseBin bin = new WarehouseBin();
        bin.setBinId(warehouseId.endsWith("1") ? 1L : 2L);
        bin.setWarehouseId(warehouseId);
        bin.setStatus("ACTIVE");
        return bin;
    }

    @Test
    void adjustStocktake_whenStockInsufficient_unlocksStockLock() {
        Warehouse wh = new Warehouse();
        wh.setWarehouseId("WH-2");
        when(warehouseRepository.findById("WH-2")).thenReturn(Optional.of(wh));
        when(binRepository.findById(2L)).thenReturn(Optional.of(bin("WH-2")));
        when(distributedLockService.tryLock(
                WarehouseService.stockLockKey("WH-2", "SKU-2", "B-2"), 60L, 5L))
                .thenReturn(true);
        when(inventoryRepository.findByWarehouseIdAndSkuIdAndBatchNoForUpdate("WH-2", "SKU-2", "B-2"))
                .thenReturn(Optional.empty());
        // 审计 P1-3 后盘点按「当前账面」对齐实盘，构造上不可能把库存调负（实盘 ≥ 0）；
        // 内层异常改由流水写入失败触发，回归点不变：锁必须在异常路径上释放。
        when(movementRepository.save(org.mockito.ArgumentMatchers.any(WarehouseMovement.class)))
                .thenThrow(new RuntimeException("movement write failed"));

        assertThrows(RuntimeException.class,
                () -> service.adjustStocktake(new WarehouseService.StocktakeAdjustCommand(
                        "WH-2", new WarehouseService.LotSpec("SKU-2", "B-2",
                                LocalDate.now(), LocalDate.now().plusDays(30)),
                        5, 2L, 1L, 99L, null)));

        verify(distributedLockService).unlock(WarehouseService.stockLockKey("WH-2", "SKU-2", "B-2"));
    }
}

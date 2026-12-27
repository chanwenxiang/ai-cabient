package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseTransferLineMapper;
import com.aicabinet.trade.mapper.WarehouseTransferOrderMapper;
import com.aicabinet.common.dto.CreateWarehouseTransferRequest;
import com.aicabinet.trade.domain.WarehouseTransferLine;
import com.aicabinet.trade.domain.WarehouseTransferOrder;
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
class WarehouseTransferConcurrencyTest {

    @Mock private WarehouseTransferOrderMapper orderMapper;
    @Mock private WarehouseTransferLineMapper lineMapper;
    @Mock private WarehouseMapper warehouseMapper;
    @Mock private WarehouseService warehouseService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private com.aicabinet.trade.mapper.WarehouseMovementMapper movementMapper;
    @Mock private com.aicabinet.trade.mapper.InventoryWriteOffMapper writeOffMapper;
    @Mock private com.aicabinet.trade.mapper.SkuCatalogMapper skuCatalogMapper;
    @Mock private com.aicabinet.trade.mapper.WarehouseTransferInTransitMapper inTransitMapper;
    @Mock private OpsExceptionService opsExceptionService;

    private WarehouseTransferService service;

    @BeforeEach
    void setUp() {
        service = new WarehouseTransferService(orderMapper, lineMapper, warehouseMapper,
                warehouseService, permissionService, auditService, distributedLockService,
                movementMapper, writeOffMapper, skuCatalogMapper, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
    }

    @Test
    void ship_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                WarehouseTransferService.transferLockKey(7L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.ship(1L, 7L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void ship_whenTransferNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                WarehouseTransferService.transferLockKey(7L), 60L, 5L))
                .thenReturn(true);
        when(orderMapper.findByIdForUpdate(7L)).thenReturn(java.util.Optional.empty());

        assertThrows(ResponseStatusException.class, () -> service.ship(1L, 7L));

        verify(distributedLockService).unlock(WarehouseTransferService.transferLockKey(7L));
    }

    @Test
    void create_shouldRequireAndPersistSourceBin() {
        when(warehouseMapper.findById("WH-A")).thenReturn(java.util.Optional.of(
                new com.aicabinet.trade.domain.Warehouse()));
        when(warehouseMapper.findById("WH-B")).thenReturn(java.util.Optional.of(
                new com.aicabinet.trade.domain.Warehouse()));
        java.time.LocalDate expiry = java.time.LocalDate.now().plusDays(30);
        when(warehouseService.requireWarehouseLotDates("WH-A", "SKU-1", "B1"))
                .thenReturn(new WarehouseService.LotSpec("SKU-1", "B1", null, expiry));
        CreateWarehouseTransferRequest request = new CreateWarehouseTransferRequest(
                "WH-A", "WH-B", null,
                java.util.List.of(new CreateWarehouseTransferRequest.Line(
                        "SKU-1", "B1", expiry, 5L, 2)));

        service.create(1L, request);

        verify(warehouseService).requireBin("WH-A", 5L);
        org.mockito.ArgumentCaptor<WarehouseTransferLine> captor =
                org.mockito.ArgumentCaptor.forClass(WarehouseTransferLine.class);
        verify(lineMapper).insert(captor.capture());
        assertEquals(5L, captor.getValue().getFromBinId());
    }

    @Test
    void ship_shouldDeductTheExplicitSourceBin() {
        when(distributedLockService.tryLock(
                WarehouseTransferService.transferLockKey(7L), 60L, 5L)).thenReturn(true);
        WarehouseTransferOrder order = new WarehouseTransferOrder();
        order.setTransferId(7L);
        order.setFromWarehouseId("WH-A");
        order.setStatus("DRAFT");
        when(orderMapper.findByIdForUpdate(7L)).thenReturn(java.util.Optional.of(order));
        WarehouseTransferLine line = new WarehouseTransferLine();
        line.setSkuId("SKU-1");
        line.setBatchNo("B1");
        line.setQuantity(2);
        line.setFromBinId(5L);
        java.time.LocalDate expiry = java.time.LocalDate.now().plusDays(30);
        line.setExpiryDate(expiry);
        when(warehouseService.requireWarehouseLotDates("WH-A", "SKU-1", "B1"))
                .thenReturn(new WarehouseService.LotSpec("SKU-1", "B1", null, expiry));
        when(lineMapper.findByTransferId(7L)).thenReturn(java.util.List.of(line));

        service.ship(1L, 7L);

        org.mockito.ArgumentCaptor<WarehouseService.BinStockChangeCommand> captor =
                org.mockito.ArgumentCaptor.forClass(WarehouseService.BinStockChangeCommand.class);
        verify(warehouseService).binStockChange(captor.capture());
        assertEquals(5L, captor.getValue().binId());
        assertEquals(-2, captor.getValue().deltaQty());
    }

    @Test
    void cancel_shouldAuditOperatorAndTransferNo() {
        when(distributedLockService.tryLock(
                WarehouseTransferService.transferLockKey(7L), 60L, 5L)).thenReturn(true);
        com.aicabinet.trade.domain.WarehouseTransferOrder order =
                new com.aicabinet.trade.domain.WarehouseTransferOrder();
        order.setTransferId(7L);
        order.setTransferNo("TR-7");
        order.setStatus("DRAFT");
        when(orderMapper.findByIdForUpdate(7L)).thenReturn(java.util.Optional.of(order));

        service.cancel(1L, 7L);

        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("WH_TRANSFER_CANCEL"),
                org.mockito.ArgumentMatchers.eq("TRANSFER"),
                org.mockito.ArgumentMatchers.eq("TR-7"),
                org.mockito.ArgumentMatchers.isNull());
    }

    /** 回归：超时扫描只定向 CAS 标记；已被收货结清（CAS=0）的行不计命中、不落卡、不全字段覆盖。 */
    @Test
    void scanOverdueInTransit_receivedConcurrently_casLosesAndNeverUpdateById() {
        WarehouseTransferService svc = new WarehouseTransferService(orderMapper, lineMapper,
                warehouseMapper, warehouseService, permissionService, auditService,
                distributedLockService, movementMapper, writeOffMapper, skuCatalogMapper,
                inTransitMapper, opsExceptionService, null);
        var stillOverdue = new com.aicabinet.trade.domain.WarehouseTransferInTransit();
        stillOverdue.setTransitId(11L);
        stillOverdue.setTransferId(7L);
        stillOverdue.setShippedQty(5);
        var justReceived = new com.aicabinet.trade.domain.WarehouseTransferInTransit();
        justReceived.setTransitId(12L);
        justReceived.setTransferId(7L);
        justReceived.setShippedQty(3);
        when(inTransitMapper.findOverdue(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(200)))
                .thenReturn(java.util.List.of(stillOverdue, justReceived));
        when(inTransitMapper.markOverdueAlertedIfStillInTransit(
                org.mockito.ArgumentMatchers.eq(11L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(1);
        when(inTransitMapper.markOverdueAlertedIfStillInTransit(
                org.mockito.ArgumentMatchers.eq(12L), org.mockito.ArgumentMatchers.any()))
                .thenReturn(0);

        int hit = svc.scanOverdueInTransit();

        assertEquals(1, hit, "CAS 抢输的行不得计命中");
        verify(inTransitMapper, org.mockito.Mockito.never()).updateById(
                org.mockito.ArgumentMatchers.any());
        verify(opsExceptionService).report(
                org.mockito.ArgumentMatchers.eq("TRANSFER_IN_TRANSIT_OVERDUE"),
                org.mockito.ArgumentMatchers.eq("HIGH"),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("transfer:7"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.contains("明细行=1"));
    }
}

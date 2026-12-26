package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.WarehouseMovement;
import com.aicabinet.trade.domain.WarehouseTransferLine;
import com.aicabinet.trade.domain.WarehouseTransferOrder;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseMovementMapper;
import com.aicabinet.trade.mapper.WarehouseTransferLineMapper;
import com.aicabinet.trade.mapper.WarehouseTransferOrderMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审计 2026-12 §11 P2 #2：调拨在途损耗此前只落单据行（loss_qty/loss_reason），
 * 无流水、无货值、不进报损台账 → 责任方索赔没有任何账面依据。
 *
 * <p>钉三件事（与 {@code WarehouseTransferService#recordTransferLoss} 一一对应）：
 * <ol>
 *   <li>流水两条、净和为 0——损耗量在发运时已随 TRANSFER_OUT 从调出仓扣掉，
 *       调入仓余额本就不含这批货；两条净和 0 与余额变动 0 一致，
 *       「期初+Σ流水=余额」巡检（checkWarehouseLedgerConsistency）不会翻红；</li>
 *   <li>报损台账落 inventory_write_off（warehouseId=调入仓、binId=null、
 *       costCents=进价×损耗量、reason 受控归一）；</li>
 *   <li>无损耗的行**一条流水、一条台账都不写**（不重复记账）。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WarehouseTransferLossLedgerTest {

    private static final long OPERATOR = 9L;
    private static final long TRANSFER_ID = 55L;

    @Mock private WarehouseTransferOrderMapper orderMapper;
    @Mock private WarehouseTransferLineMapper lineMapper;
    @Mock private com.aicabinet.trade.mapper.WarehouseMapper warehouseMapper;
    @Mock private WarehouseService warehouseService;
    @Mock private PermissionService permissionService;
    @Mock private AdminAuditService auditService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private WarehouseMovementMapper movementMapper;
    @Mock private InventoryWriteOffMapper writeOffMapper;
    @Mock private SkuCatalogMapper skuCatalogMapper;

    private WarehouseTransferService service;

    @BeforeEach
    void setUp() {
        service = new WarehouseTransferService(orderMapper, lineMapper, warehouseMapper,
                warehouseService, permissionService, auditService, distributedLockService,
                movementMapper, writeOffMapper, skuCatalogMapper, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(distributedLockService.tryLock(any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        when(orderMapper.findByIdForUpdate(TRANSFER_ID)).thenReturn(Optional.of(order()));
    }

    @Test
    @DisplayName("有损耗的行：写两条净和为 0 的流水 + 一条报损台账（含进价货值）")
    void receiveWithLoss_writesNetZeroMovementsAndWriteOff() {
        WarehouseTransferLine line = line(1L, "SKU-A", "B1", 100);
        when(lineMapper.findByTransferId(TRANSFER_ID)).thenReturn(List.of(line));
        SkuCatalog sku = new SkuCatalog();
        sku.setPurchaseCostCents(300);
        when(skuCatalogMapper.findById("SKU-A")).thenReturn(Optional.of(sku));
        when(warehouseService.resolveBatchCostCents("WH-FROM", "SKU-A", "B1", 10)).thenReturn(3000L);

        service.receive(OPERATOR, TRANSFER_ID, new WarehouseTransferService.ReceiveCommand(
                List.of(new WarehouseTransferService.ReceiveLine(1L, 90, 10, "DAMAGED", "运输破损", null))));

        ArgumentCaptor<WarehouseMovement> movements = ArgumentCaptor.forClass(WarehouseMovement.class);
        verify(movementMapper, org.mockito.Mockito.times(2)).insert(movements.capture());
        List<WarehouseMovement> rows = movements.getAllValues();
        int net = rows.stream().mapToInt(WarehouseMovement::getDeltaQty).sum();
        assertEquals(0, net, "损耗流水净和必须为 0，否则「期初+Σ流水=余额」巡检翻红");
        var loss = rows.stream().filter(m -> "TRANSFER_LOSS".equals(m.getMovementType())).findFirst().orElseThrow();
        assertEquals(-10, loss.getDeltaQty());
        assertEquals("WH-TO", loss.getWarehouseId());
        assertNull(loss.getBinId(), "在途损耗未落到任何货位，binId 必须为空");
        assertEquals("TRANSFER", loss.getRefType());
        assertEquals(String.valueOf(TRANSFER_ID), loss.getRefId());
        assertEquals("SKU-A", loss.getSkuId());
        assertEquals("B1", loss.getBatchNo());
        assertEquals(OPERATOR, loss.getOperatorId());
        var arrival = rows.stream().filter(m -> "TRANSFER_LOSS_ARRIVAL".equals(m.getMovementType()))
                .findFirst().orElseThrow();
        assertEquals(10, arrival.getDeltaQty());

        ArgumentCaptor<InventoryWriteOff> writeOffs = ArgumentCaptor.forClass(InventoryWriteOff.class);
        verify(writeOffMapper).insert(writeOffs.capture());
        InventoryWriteOff entry = writeOffs.getValue();
        assertEquals("WH-TO", entry.getWarehouseId());
        assertNull(entry.getBinId());
        assertNull(entry.getDeviceId(), "ck_write_off_location：device/warehouse 恰好一边非空");
        assertEquals("SKU-A", entry.getSkuId());
        assertEquals("B1", entry.getBatchNo());
        assertEquals(10, entry.getQuantity());
        assertEquals("DAMAGED", entry.getReason());
        assertEquals(3000, entry.getCostCents(), "货值与报损链路同口径：进价 × 损耗量");
        assertEquals(OPERATOR, entry.getOperatorId());
    }

    @Test
    @DisplayName("全部到齐：不写损耗流水、不落报损台账（零损耗零痕迹，不重复记账）")
    void receiveWithoutLoss_writesNoLedger() {
        WarehouseTransferLine line = line(1L, "SKU-A", "B1", 100);
        when(lineMapper.findByTransferId(TRANSFER_ID)).thenReturn(List.of(line));

        service.receive(OPERATOR, TRANSFER_ID, new WarehouseTransferService.ReceiveCommand(
                List.of(new WarehouseTransferService.ReceiveLine(1L, 100, 0, null, null, 7L))));

        verify(movementMapper, org.mockito.Mockito.times(0)).insert(any(WarehouseMovement.class));
        verify(writeOffMapper, org.mockito.Mockito.times(0)).insert(any(InventoryWriteOff.class));
    }

    @Test
    @DisplayName("损耗原因归一：白名单透传（忽略大小写），自由文本一律 OTHER，不猜")
    void writeOffReasonFor_normalizesLossReason() {
        assertEquals("DAMAGED", WarehouseTransferService.writeOffReasonFor("DAMAGED"));
        assertEquals("THEFT", WarehouseTransferService.writeOffReasonFor("theft"));
        assertEquals("OTHER", WarehouseTransferService.writeOffReasonFor("摔碎了"));
        assertEquals("OTHER", WarehouseTransferService.writeOffReasonFor(null));
        assertEquals("OTHER", WarehouseTransferService.writeOffReasonFor("  "));
    }

    @Test
    @DisplayName("登记里未知 lineId 的损耗不可能漏：MA-106 fail-closed 仍生效（损耗台账无旁路）")
    void receiveWithUnknownLineId_failsClosed() {
        WarehouseTransferLine line = line(1L, "SKU-A", "B1", 100);
        when(lineMapper.findByTransferId(TRANSFER_ID)).thenReturn(List.of(line));

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.receive(OPERATOR, TRANSFER_ID, new WarehouseTransferService.ReceiveCommand(
                        List.of(new WarehouseTransferService.ReceiveLine(999L, 50, 50, "DAMAGED", null, null)))));
        verify(writeOffMapper, org.mockito.Mockito.times(0)).insert(any(InventoryWriteOff.class));
        assertTrue(true);
    }

    private WarehouseTransferOrder order() {
        WarehouseTransferOrder order = new WarehouseTransferOrder();
        order.setTransferId(TRANSFER_ID);
        order.setTransferNo("202612060001");
        order.setFromWarehouseId("WH-FROM");
        order.setToWarehouseId("WH-TO");
        order.setStatus("SHIPPED");
        return order;
    }

    private WarehouseTransferLine line(Long lineId, String skuId, String batchNo, int qty) {
        WarehouseTransferLine line = new WarehouseTransferLine();
        line.setLineId(lineId);
        line.setTransferId(TRANSFER_ID);
        line.setSkuId(skuId);
        line.setBatchNo(batchNo);
        line.setExpiryDate(LocalDate.now().plusDays(30));
        line.setQuantity(qty);
        return line;
    }
}

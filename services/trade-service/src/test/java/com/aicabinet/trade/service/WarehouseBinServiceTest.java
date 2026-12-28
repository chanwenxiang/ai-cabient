package com.aicabinet.trade.service;

import com.aicabinet.common.dto.BinInboundRequest;
import com.aicabinet.common.dto.BinMoveRequest;
import com.aicabinet.common.dto.UpsertWarehouseBinRequest;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseBinStock;
import com.aicabinet.trade.domain.WarehouseOutboundLine;
import com.aicabinet.trade.mapper.WarehouseOutboundLineMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseBinMapper;
import com.aicabinet.trade.mapper.WarehouseBinStockMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WarehouseBinServiceTest {

    @Mock private PermissionService permissionService;
    @Mock private WarehouseBinMapper binRepository;
    @Mock private WarehouseBinStockMapper binStockRepository;
    @Mock private WarehouseMapper warehouseRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private WarehouseService warehouseService;
    @Mock private WarehouseOutboundLineMapper outboundLineMapper;
    @Mock private DistributedLockService distributedLockService;
    @Mock private com.aicabinet.trade.mapper.WarehouseMovementMapper movementRepository;

    private WarehouseBinService service;

    @BeforeEach
    void setUp() {
        service = new WarehouseBinService(permissionService, binRepository,
                binStockRepository, warehouseRepository, skuCatalogRepository, warehouseService,
                outboundLineMapper, distributedLockService, movementRepository);
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        org.mockito.Mockito.lenient().when(warehouseService.pushdownWarehouseIds(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        org.mockito.Mockito.lenient().when(warehouseService.pushdownWarehouseIds(org.mockito.ArgumentMatchers.any())).thenReturn(null);
    }

    @Test
    void upsertBin_shouldCreateNewBin() {
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(warehouse()));
        when(binRepository.findByWarehouseIdAndBinCode("WH-001", "A-01"))
                .thenReturn(Optional.empty());
        when(binRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        var dto = service.upsertBin(1L,
                new UpsertWarehouseBinRequest("WH-001", "A-01", "货架A第1层", "ACTIVE"));

        assertEquals("A-01", dto.binCode());
        assertEquals("货架A第1层", dto.binName());
        assertEquals("WH-001", dto.warehouseId());
        verify(permissionService).requirePermission(1L, "ops:warehouse:edit");
    }

    @Test
    void upsertBin_shouldUpdateExisting() {
        WarehouseBin existing = bin(1L, "WH-001", "A-01", "旧名");
        when(warehouseRepository.findById("WH-001")).thenReturn(Optional.of(warehouse()));
        when(binRepository.findByWarehouseIdAndBinCode("WH-001", "A-01"))
                .thenReturn(Optional.of(existing));
        when(binRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.upsertBin(1L, new UpsertWarehouseBinRequest("WH-001", "A-01", "新名", "INACTIVE"));

        assertEquals("新名", existing.getBinName());
        assertEquals("INACTIVE", existing.getStatus());
    }

    @Test
    void listBinStock_shouldMergeRowsAndSortByExpiry() {
        WarehouseBin binA = bin(1L, "WH-001", "A-01", null);
        WarehouseBin binB = bin(2L, "WH-001", "A-02", null);
        WarehouseBinStock late = binStock(binA, "SKU-A", "B1", LocalDate.now().plusDays(30), 5);
        WarehouseBinStock early = binStock(binB, "SKU-A", "B1", LocalDate.now().plusDays(3), 2);
        when(binRepository.findAll()).thenReturn(List.of(binA, binB));
        when(binStockRepository.findByBinIdOrderByExpiryDateAsc(1L)).thenReturn(List.of(late));
        when(binStockRepository.findByBinIdOrderByExpiryDateAsc(2L)).thenReturn(List.of(early));

        var result = service.listBinStock(1L, "WH-001", null);

        assertEquals(2, result.size());
        assertTrue(result.get(0).binCode().equals("A-02"));
        assertEquals(2, result.get(0).quantity());
        verify(permissionService).requirePermission(1L, "ops:warehouse:list");
    }

    @Test
    void inboundToBin_shouldSyncAggregateAndAddBinStock() {
        WarehouseBin bin = bin(1L, "WH-001", "A-01", null);
        when(binRepository.findByWarehouseIdAndBinCode("WH-001", "A-01"))
                .thenReturn(Optional.of(bin));
        when(skuCatalogRepository.existsById("SKU-A")).thenReturn(true);
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(1L, "SKU-A", "B1"))
                .thenReturn(Optional.empty());
        List<WarehouseBinStock> saved = new ArrayList<>();
        when(binStockRepository.save(any())).thenAnswer(a -> {
            saved.add(a.getArgument(0));
            return a.getArgument(0);
        });

        service.inboundToBin(1L, new BinInboundRequest(
                "WH-001", "A-01", "SKU-A", "B1",
                LocalDate.now().minusDays(2), LocalDate.now().plusDays(60), 6, "REQ-BIN-1"));

        verify(warehouseService).binStockChange(new WarehouseService.BinStockChangeCommand(
                "WH-001", new WarehouseService.LotSpec("SKU-A", "B1",
                        LocalDate.now().minusDays(2), LocalDate.now().plusDays(60)),
                6, 1L, 1L, "BIN_INBOUND", "1"));
        assertTrue(saved.isEmpty(), "货位库存改由 WarehouseService 同事务维护，不能再重复加分");
    }

    @Test
    void inboundToBin_shouldRejectInactiveBin() {
        WarehouseBin inactive = bin(1L, "WH-001", "A-01", null);
        inactive.setStatus("INACTIVE");
        when(binRepository.findByWarehouseIdAndBinCode("WH-001", "A-01"))
                .thenReturn(Optional.of(inactive));
        when(skuCatalogRepository.existsById("SKU-A")).thenReturn(true);

        assertThrows(ResponseStatusException.class, () -> service.inboundToBin(1L,
                new BinInboundRequest("WH-001", "A-01", "SKU-A", "B1", null,
                        LocalDate.now().plusDays(30), 1, "REQ-BIN-2")));
    }

    @Test
    void moveBetweenBins_shouldDeductSourceAndAddTarget() {
        WarehouseBin from = bin(1L, "WH-001", "A-01", null);
        WarehouseBin to = bin(2L, "WH-001", "A-02", null);
        WarehouseBinStock row = binStock(from, "SKU-A", "B1", LocalDate.now().plusDays(30), 10);
        when(binRepository.findById(1L)).thenReturn(Optional.of(from));
        when(binRepository.findById(2L)).thenReturn(Optional.of(to));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(1L, "SKU-A", "B1"))
                .thenReturn(Optional.of(row));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(2L, "SKU-A", "B1"))
                .thenReturn(Optional.empty());
        when(binStockRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.moveBetweenBins(1L, new BinMoveRequest(1L, 2L, "SKU-A", "B1", 4));

        assertEquals(6, row.getQuantity());
        ArgumentCaptor<WarehouseBinStock> captor = ArgumentCaptor.forClass(WarehouseBinStock.class);
        verify(binStockRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        WarehouseBinStock target = captor.getAllValues().stream()
                .filter(r -> r.getBinId() == 2L)
                .findFirst()
                .orElseThrow();
        assertEquals(4, target.getQuantity());
    }

    /**
     * 审计 2026-12 §11 P2 #1：移库必须留库存流水，货位历史才能复原。
     * 钉的是流水形态本身：OUT/IN 两条、binId 各归其位、delta 互为相反数
     * （净和为 0 ⇒ 「期初+Σ流水=余额」巡检不会翻红）、refType/refId 互指对方货位。
     */
    @Test
    void moveBetweenBins_recordsNetZeroMovementLedger() {
        WarehouseBin from = bin(1L, "WH-001", "A-01", null);
        WarehouseBin to = bin(2L, "WH-001", "A-02", null);
        WarehouseBinStock row = binStock(from, "SKU-A", "B1", LocalDate.now().plusDays(30), 10);
        when(binRepository.findById(1L)).thenReturn(Optional.of(from));
        when(binRepository.findById(2L)).thenReturn(Optional.of(to));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(1L, "SKU-A", "B1"))
                .thenReturn(Optional.of(row));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(2L, "SKU-A", "B1"))
                .thenReturn(Optional.empty());
        when(binStockRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.moveBetweenBins(7L, new BinMoveRequest(1L, 2L, "SKU-A", "B1", 4));

        ArgumentCaptor<com.aicabinet.trade.domain.WarehouseMovement> captor =
                ArgumentCaptor.forClass(com.aicabinet.trade.domain.WarehouseMovement.class);
        verify(movementRepository, org.mockito.Mockito.times(2)).insert(captor.capture());
        var movements = captor.getAllValues();
        assertEquals(2, movements.size());
        int net = movements.stream().mapToInt(com.aicabinet.trade.domain.WarehouseMovement::getDeltaQty).sum();
        assertEquals(0, net, "移库不动总账：两条流水净和必须为 0，否则巡检翻红");
        var out = movements.stream()
                .filter(m -> "BIN_MOVE_OUT".equals(m.getMovementType())).findFirst().orElseThrow();
        var in = movements.stream()
                .filter(m -> "BIN_MOVE_IN".equals(m.getMovementType())).findFirst().orElseThrow();
        assertEquals(-4, out.getDeltaQty());
        assertEquals(1L, out.getBinId());
        assertEquals("2", out.getRefId());
        assertEquals("BIN_MOVE", out.getRefType());
        assertEquals(4, in.getDeltaQty());
        assertEquals(2L, in.getBinId());
        assertEquals("1", in.getRefId());
        assertEquals("WH-001", out.getWarehouseId());
        assertEquals("SKU-A", out.getSkuId());
        assertEquals("B1", out.getBatchNo());
        assertEquals(7L, out.getOperatorId());
    }

    @Test
    void moveBetweenBins_shouldRejectMovingAllocatedStock() {
        WarehouseBin from = bin(1L, "WH-001", "A-01", null);
        WarehouseBin to = bin(2L, "WH-001", "A-02", null);
        WarehouseBinStock row = binStock(from, "SKU-A", "B1", LocalDate.now().plusDays(30), 10);
        when(binRepository.findById(1L)).thenReturn(Optional.of(from));
        when(binRepository.findById(2L)).thenReturn(Optional.of(to));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(1L, "SKU-A", "B1"))
                .thenReturn(Optional.of(row));
        when(outboundLineMapper.sumAllocatedQtyByBin(1L, "SKU-A", "B1")).thenReturn(8);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.moveBetweenBins(1L, new BinMoveRequest(1L, 2L, "SKU-A", "B1", 4)));

        assertTrue(ex.getMessage().contains("可用库存不足"));
        assertEquals(10, row.getQuantity());
    }

    @Test
    void moveBetweenBins_shouldRejectInsufficientStock() {
        WarehouseBin from = bin(1L, "WH-001", "A-01", null);
        WarehouseBin to = bin(2L, "WH-001", "A-02", null);
        WarehouseBinStock row = binStock(from, "SKU-A", "B1", LocalDate.now().plusDays(30), 2);
        when(binRepository.findById(1L)).thenReturn(Optional.of(from));
        when(binRepository.findById(2L)).thenReturn(Optional.of(to));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(1L, "SKU-A", "B1"))
                .thenReturn(Optional.of(row));

        assertThrows(ResponseStatusException.class,
                () -> service.moveBetweenBins(1L, new BinMoveRequest(1L, 2L, "SKU-A", "B1", 5)));
    }

    /**
     * D28-A4（审计 2026-12 §11 P2 #1 修订）：移库只在货位账内部挪——不动仓库批次账
     * （不调 binStockChange）；流水自本审计起补写，但净和为 0（见
     * {@link #moveBetweenBins_recordsNetZeroMovementLedger()}）。
     */
    @Test
    void moveBetweenBins_leavesWarehouseAggregateUntouched() {
        WarehouseBin from = bin(1L, "WH-001", "A-01", null);
        WarehouseBin to = bin(2L, "WH-001", "A-02", null);
        WarehouseBinStock row = binStock(from, "SKU-A", "B1", LocalDate.now().plusDays(30), 10);
        when(binRepository.findById(1L)).thenReturn(Optional.of(from));
        when(binRepository.findById(2L)).thenReturn(Optional.of(to));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(1L, "SKU-A", "B1"))
                .thenReturn(Optional.of(row));
        when(binStockRepository.findByBinIdAndSkuIdAndBatchNoForUpdate(2L, "SKU-A", "B1"))
                .thenReturn(Optional.empty());
        when(binStockRepository.save(any())).thenAnswer(a -> a.getArgument(0));

        service.moveBetweenBins(1L, new BinMoveRequest(1L, 2L, "SKU-A", "B1", 4));

        verify(warehouseService, org.mockito.Mockito.never())
                .binStockChange(any(WarehouseService.BinStockChangeCommand.class));
    }

    /**
     * MA-413：仓库出库规划持有货位账依赖，发运/取消按出库行 binId 扣减/恢复。
     * 未分配货位的总仓库存仍不写货位账，因此合计不要求恒等。
     */
    @Test
    void warehouseServiceTracksBinAllocations() throws Exception {
        var field = WarehouseService.class.getDeclaredField("binStockRepository");
        assertEquals("WarehouseBinStockMapper", field.getType().getSimpleName());
        assertEquals(Long.class, WarehouseOutboundLine.class.getDeclaredField("binId").getType());
    }

    private static Warehouse warehouse() {
        Warehouse w = new Warehouse();
        w.setWarehouseId("WH-001");
        w.setWarehouseName("主仓");
        return w;
    }

    private static WarehouseBin bin(Long id, String wh, String code, String name) {
        WarehouseBin b = new WarehouseBin();
        b.setBinId(id);
        b.setWarehouseId(wh);
        b.setBinCode(code);
        b.setBinName(name);
        b.setStatus("ACTIVE");
        return b;
    }

    private static WarehouseBinStock binStock(WarehouseBin bin, String skuId, String batchNo,
                                              LocalDate expiry, int qty) {
        WarehouseBinStock s = new WarehouseBinStock();
        s.setId(1L);
        s.setBinId(bin.getBinId());
        s.setSkuId(skuId);
        s.setBatchNo(batchNo);
        s.setExpiryDate(expiry);
        s.setQuantity(qty);
        return s;
    }
}

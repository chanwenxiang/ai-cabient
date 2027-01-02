package com.aicabinet.trade.service;

import com.aicabinet.common.dto.StocktakeLineDto;
import com.aicabinet.common.dto.WarehouseBinDto;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.WarehouseBin;
import com.aicabinet.trade.domain.WarehouseStocktake;
import com.aicabinet.trade.domain.WarehouseStocktakeLine;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseBinMapper;
import com.aicabinet.trade.mapper.WarehouseBinStockMapper;
import com.aicabinet.trade.mapper.WarehouseInventoryMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeLineMapper;
import com.aicabinet.trade.mapper.WarehouseStocktakeMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 盘点闭环补充小批：空仓建单后盘盈加行（后台/商户共用服务）+ 商户可选货位范围。 */
@ExtendWith(MockitoExtension.class)
class WarehouseStocktakeSurplusLineTest {

    private static final long ST_ID = 9L;
    private static final String WH = "WH-001";
    private static final String SKU = "SKU-1";

    @Mock private PermissionService permissionService;
    @Mock private WarehouseStocktakeMapper stocktakeRepository;
    @Mock private WarehouseStocktakeLineMapper lineRepository;
    @Mock private WarehouseMapper warehouseRepository;
    @Mock private WarehouseInventoryMapper inventoryRepository;
    @Mock private WarehouseBinMapper binRepository;
    @Mock private WarehouseBinStockMapper binStockRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private WarehouseService warehouseService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private InventoryWriteOffMapper writeOffRepository;

    private WarehouseStocktakeService service;
    private WarehouseStocktake st;
    private final List<WarehouseStocktakeLine> lines = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new WarehouseStocktakeService(permissionService, stocktakeRepository,
                lineRepository, warehouseRepository, inventoryRepository, binRepository,
                binStockRepository, skuCatalogRepository, warehouseService, approvalWorkflowService,
                distributedLockService, writeOffRepository, null);
        ReflectionTestUtils.setField(service, "self", service);
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        lenient().when(warehouseService.pushdownWarehouseIds(any())).thenReturn(null);
        lenient().when(warehouseService.isManagedBy(7L, WH)).thenReturn(true);
        st = new WarehouseStocktake();
        st.setStocktakeId(ST_ID);
        st.setWarehouseId(WH);
        st.setMode("OPEN");
        st.setStatus("DRAFT");
        lenient().when(stocktakeRepository.findByIdForUpdate(ST_ID)).thenReturn(Optional.of(st));
        lenient().when(stocktakeRepository.findById(ST_ID)).thenReturn(Optional.of(st));
        lenient().when(stocktakeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId(SKU);
        sku.setSkuName("测试商品");
        lenient().when(skuCatalogRepository.findById(SKU)).thenReturn(Optional.of(sku));
        WarehouseBin bin = new WarehouseBin();
        bin.setBinId(5L);
        bin.setWarehouseId(WH);
        bin.setBinCode("A-01");
        bin.setBinName("一号位");
        bin.setStatus("ACTIVE");
        lenient().when(binRepository.findById(5L)).thenReturn(Optional.of(bin));
        lenient().when(binRepository.findByWarehouseIdOrderByBinCodeAsc(WH)).thenReturn(List.of(bin));
        lenient().when(lineRepository.findByStocktakeIdOrderByLineIdAsc(ST_ID)).thenAnswer(inv -> new ArrayList<>(lines));
        lenient().when(lineRepository.save(any())).thenAnswer(inv -> {
            WarehouseStocktakeLine line = inv.getArgument(0);
            line.setLineId(21L);
            lines.add(line);
            return line;
        });
        lenient().when(binStockRepository.findByWarehouseIdAndSkuIdAndBatchNo(WH, SKU, "B1"))
                .thenReturn(List.of());
    }

    private WarehouseStocktakeService.SurplusLineRequest request(String reason, String batch, int qty,
                                                                 LocalDate production, LocalDate expiry) {
        return new WarehouseStocktakeService.SurplusLineRequest(
                SKU, batch, 5L, qty, production, expiry, reason, "现场发现");
    }

    @Test
    void addSurplusLine_onEmptyWarehouse_createsGainLineAndMovesToInProgress() {
        LocalDate expiry = LocalDate.now().plusDays(30);
        StocktakeLineDto dto = service.addSurplusLine(7L, ST_ID, request("MISENTRY_GAIN", "B1", 5,
                LocalDate.now().minusDays(1), expiry));

        verify(warehouseService).isManagedBy(7L, WH);
        assertEquals(SKU, dto.skuId());
        assertEquals(0, dto.bookQty());
        assertEquals(5, dto.countedQty());
        assertEquals(5, dto.diffQty());
        assertEquals("DIFF", dto.status());
        assertEquals("A-01", dto.binCode());
        assertEquals(expiry, dto.expiryDate());
        assertEquals("IN_PROGRESS", st.getStatus());
        assertEquals(0, st.getBookQty());
        assertEquals(5, st.getCountedQty());
        assertEquals(1, lines.size());
    }

    @Test
    void addSurplusLine_blindMode_allowsNullReason() {
        st.setMode("BLIND");
        StocktakeLineDto dto = service.addSurplusLine(7L, ST_ID, request(null, "B1", 2,
                null, LocalDate.now().plusDays(10)));

        assertEquals("COUNTED", dto.status());
        assertNull(dto.diffReason());
        assertNull(dto.bookQty());
        assertEquals(2, lines.get(0).getCountedQty());
    }

    @Test
    void addSurplusLine_openModeWrongDirectionReason_rejects400() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.addSurplusLine(7L, ST_ID, request("NORMAL_SHRINKAGE", "B1", 2, null,
                        LocalDate.now().plusDays(10))));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("盘盈类差异原因"));
        verify(lineRepository, never()).save(any());
    }

    @Test
    void addSurplusLine_missingExpiryOrBin_rejects400() {
        ResponseStatusException expiry = assertThrows(ResponseStatusException.class,
                () -> service.addSurplusLine(7L, ST_ID, request("MISENTRY_GAIN", "B1", 2, null, null)));
        assertEquals(HttpStatus.BAD_REQUEST, expiry.getStatusCode());

        var noBin = new WarehouseStocktakeService.SurplusLineRequest(
                SKU, "B1", null, 2, null, LocalDate.now().plusDays(1), "MISENTRY_GAIN", null);
        ResponseStatusException bin = assertThrows(ResponseStatusException.class,
                () -> service.addSurplusLine(7L, ST_ID, noBin));
        assertEquals(HttpStatus.BAD_REQUEST, bin.getStatusCode());
        verify(lineRepository, never()).save(any());
    }

    @Test
    void addSurplusLine_duplicateSkuBatchBin_rejects409() {
        WarehouseStocktakeLine existing = new WarehouseStocktakeLine();
        existing.setSkuId(SKU);
        existing.setBatchNo("B1");
        existing.setBinId(5L);
        lines.add(existing);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.addSurplusLine(7L, ST_ID, request("MISENTRY_GAIN", "B1", 5,
                        null, LocalDate.now().plusDays(10))));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("已有盘点行"));
    }

    @Test
    void addSurplusLine_nonManagedUserWithoutOpsPermission_rejects() {
        when(warehouseService.isManagedBy(7L, WH)).thenReturn(false);
        when(warehouseService.pushdownWarehouseIds(7L)).thenReturn(List.of("WH-OTHER"));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.addSurplusLine(7L, ST_ID, request("MISENTRY_GAIN", "B1", 5,
                        null, LocalDate.now().plusDays(10))));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(permissionService).requirePermission(7L, "ops:warehouse:edit");
    }

    @Test
    void listActiveBins_returnsOnlyActiveBinsOfManagedWarehouse() {
        WarehouseBin inactive = new WarehouseBin();
        inactive.setBinId(6L);
        inactive.setWarehouseId(WH);
        inactive.setBinCode("A-02");
        inactive.setStatus("DISABLED");
        when(binRepository.findByWarehouseIdOrderByBinCodeAsc(WH))
                .thenReturn(List.of(binOf(5L, "ACTIVE"), inactive));

        List<WarehouseBinDto> result = service.listActiveBins(7L, ST_ID);

        assertEquals(1, result.size());
        assertEquals("A-01", result.get(0).binCode());
        assertEquals(WH, result.get(0).warehouseId());
    }

    @Test
    void listActiveBins_otherUserWarehouse_rejectsBeforeListing() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "not manager"))
                .when(warehouseService).requireWarehouseManagedBy(WH, 7L);

        assertThrows(ResponseStatusException.class, () -> service.listActiveBins(7L, ST_ID));

        verify(binRepository, never()).findByWarehouseIdOrderByBinCodeAsc(anyString());
    }

    private static WarehouseBin binOf(long id, String status) {
        WarehouseBin bin = new WarehouseBin();
        bin.setBinId(id);
        bin.setWarehouseId(WH);
        bin.setBinCode(id == 5L ? "A-01" : "A-02");
        bin.setStatus(status);
        return bin;
    }
}

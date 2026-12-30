package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CreatePurchaseReturnRequest;
import com.aicabinet.trade.domain.PurchaseOrder;
import com.aicabinet.trade.domain.PurchaseOrderLine;
import com.aicabinet.trade.domain.PurchaseReceiveAllocation;
import com.aicabinet.trade.domain.PurchaseReturn;
import com.aicabinet.trade.domain.PurchaseReturnLine;
import com.aicabinet.trade.mapper.PurchaseOrderLineMapper;
import com.aicabinet.trade.mapper.PurchaseOrderMapper;
import com.aicabinet.trade.mapper.PurchaseReceiveAllocationMapper;
import com.aicabinet.trade.mapper.PurchaseReturnLineMapper;
import com.aicabinet.trade.mapper.PurchaseReturnMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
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

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 待拍板项2 采购退货：退回供应商同事务扣仓留痕 + 应付冲减，且 V668 幂等键
 * 防超时重试二次扣仓/二次冲减（同键同载荷回放、异载荷/已作废 409）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProcurementPurchaseReturnIdempotencyTest {

    @Mock private PermissionService permissionService;
    @Mock private SupplierMapper supplierRepository;
    @Mock private PurchaseOrderMapper purchaseOrderRepository;
    @Mock private PurchaseOrderLineMapper purchaseOrderLineRepository;
    @Mock private PurchaseReturnMapper purchaseReturnRepository;
    @Mock private PurchaseReturnLineMapper purchaseReturnLineRepository;
    @Mock private WarehouseMapper warehouseRepository;
    @Mock private SkuCatalogMapper skuCatalogRepository;
    @Mock private WarehouseService warehouseService;
    @Mock private PurchaseReceiveAllocationMapper purchaseReceiveAllocationMapper;
    @Mock private SupplierPayableService supplierPayableService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private AdminAuditService auditService;
    @Mock private MerchantScopeService merchantScopeService;

    private ProcurementService service;
    private PurchaseOrder order;
    private PurchaseOrderLine poLine;
    private PurchaseReceiveAllocation allocation;

    @BeforeEach
    void setUp() {
        service = new ProcurementService(permissionService, supplierRepository,
                purchaseOrderRepository, purchaseOrderLineRepository, purchaseReturnRepository,
                purchaseReturnLineRepository, warehouseRepository, skuCatalogRepository,
                warehouseService, purchaseReceiveAllocationMapper, supplierPayableService,
                distributedLockService, approvalWorkflowService, auditService, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        // 中危21 仓数据范围：未装配时退货写入口 fail-closed 503，手工构造须显式注入
        service.setMerchantScopeService(merchantScopeService);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);

        order = new PurchaseOrder();
        order.setPurchaseOrderId(7L);
        order.setSupplierId("SUP-1");
        order.setWarehouseId("WH-1");
        order.setStatus("RECEIVED");

        poLine = new PurchaseOrderLine();
        poLine.setLineId(11L);
        poLine.setPurchaseOrderId(7L);
        poLine.setSkuId("SKU-A");
        poLine.setBatchNo("PO-BATCH");
        poLine.setOrderedQty(10);
        poLine.setReceivedQty(10);
        poLine.setReturnedQty(0);
        poLine.setUnitCostCents(1200);
        poLine.setPackQty(6);

        allocation = new PurchaseReceiveAllocation();
        allocation.setAllocationId(21L);
        allocation.setPurchaseOrderId(7L);
        allocation.setPurchaseLineId(11L);
        allocation.setSkuId("SKU-A");
        allocation.setWarehouseId("WH-1");
        allocation.setBatchNo("ALLOC-BATCH");
        allocation.setReceivedQty(60);
        allocation.setReturnedQty(0);

        lenient().when(purchaseOrderRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(order));
        lenient().when(purchaseOrderLineRepository.findByPurchaseOrderIdOrderByLineIdAsc(7L))
                .thenReturn(List.of(poLine));
        lenient().when(purchaseReceiveAllocationMapper.findByPurchaseLineIdForUpdate(11L))
                .thenReturn(List.of(allocation));
        lenient().when(purchaseReturnRepository.findByIdempotencyKey(anyString()))
                .thenReturn(Optional.empty());
        lenient().when(purchaseReturnRepository.insertIfAbsent(any())).thenAnswer(invocation -> {
            PurchaseReturn ret = invocation.getArgument(0);
            ret.setReturnId(99L);
            return 1;
        });
        lenient().when(purchaseReturnLineRepository.findByReturnIdOrderByLineIdAsc(anyLong()))
                .thenReturn(List.of());
        lenient().when(warehouseRepository.findById(anyString())).thenReturn(Optional.empty());
        lenient().when(supplierRepository.findById(anyString())).thenReturn(Optional.empty());
    }

    private CreatePurchaseReturnRequest request(String key, int quantity) {
        return new CreatePurchaseReturnRequest(7L, "残次退回", "DAMAGED", "SUPPLIER", true, key,
                List.of(new CreatePurchaseReturnRequest.PurchaseReturnLineRequest(11L, 21L, 31L, quantity)));
    }

    @Test
    void createPurchaseReturn_deductsStockByPiecesAndReducesPayableByCents() {
        var dto = service.createPurchaseReturn(1L, request("PR-key-1", 2));

        assertEquals(99L, dto.returnId());
        // 2 件 × packQty 6 = 12 支扣仓，批次取实际分配批次留痕
        verify(warehouseService).returnPurchaseStock(
                eq("WH-1"), eq("SKU-A"), eq("ALLOC-BATCH"), eq(12), eq(31L), eq(1L),
                eq("PURCHASE_RETURN"), eq("99"));
        // 应付冲减 2 件 × 1200 分（整数分，与收货累加同口径）
        verify(supplierPayableService).recordReturn(eq(1L), eq(order), eq(2400L));
        assertEquals(2, poLine.getReturnedQty());
        assertEquals(12, allocation.getReturnedQty());
        ArgumentCaptor<PurchaseReturnLine> lineCaptor =
                ArgumentCaptor.forClass(PurchaseReturnLine.class);
        verify(purchaseReturnLineRepository).save(lineCaptor.capture());
        assertEquals("ALLOC-BATCH", lineCaptor.getValue().getBatchNo());
        verify(auditService).appendLog(eq(1L), eq("PURCHASE_RETURN_CREATE"),
                eq("PURCHASE_RETURN"), eq("99"), anyString());
    }

    @Test
    void createPurchaseReturn_sameKeySamePayload_replaysWithoutSecondDeduction() {
        service.createPurchaseReturn(1L, request("PR-key-2", 2));
        ArgumentCaptor<PurchaseReturn> retCaptor = ArgumentCaptor.forClass(PurchaseReturn.class);
        verify(purchaseReturnRepository).insertIfAbsent(retCaptor.capture());
        PurchaseReturn created = retCaptor.getValue();
        when(purchaseReturnRepository.findByIdempotencyKey("PR-key-2"))
                .thenReturn(Optional.of(created));

        var replayed = service.createPurchaseReturn(1L, request("PR-key-2", 2));

        assertEquals(99L, replayed.returnId());
        verify(warehouseService, times(1)).returnPurchaseStock(
                anyString(), anyString(), anyString(), anyInt(), any(), any(), anyString(), anyString());
        verify(supplierPayableService, times(1)).recordReturn(anyLong(), any(), anyLong());
        assertEquals(2, poLine.getReturnedQty());
    }

    @Test
    void createPurchaseReturn_sameKeyDifferentPayload_rejected() {
        service.createPurchaseReturn(1L, request("PR-key-3", 2));
        ArgumentCaptor<PurchaseReturn> retCaptor = ArgumentCaptor.forClass(PurchaseReturn.class);
        verify(purchaseReturnRepository).insertIfAbsent(retCaptor.capture());
        when(purchaseReturnRepository.findByIdempotencyKey("PR-key-3"))
                .thenReturn(Optional.of(retCaptor.getValue()));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createPurchaseReturn(1L, request("PR-key-3", 3)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(warehouseService, times(1)).returnPurchaseStock(
                anyString(), anyString(), anyString(), anyInt(), any(), any(), anyString(), anyString());
        verify(supplierPayableService, times(1)).recordReturn(anyLong(), any(), anyLong());
    }

    @Test
    void createPurchaseReturn_sameKeyVoidedOriginal_rejectedNotFakeSuccess() {
        service.createPurchaseReturn(1L, request("PR-key-4", 2));
        ArgumentCaptor<PurchaseReturn> retCaptor = ArgumentCaptor.forClass(PurchaseReturn.class);
        verify(purchaseReturnRepository).insertIfAbsent(retCaptor.capture());
        PurchaseReturn created = retCaptor.getValue();
        created.setStatus("VOIDED");
        when(purchaseReturnRepository.findByIdempotencyKey("PR-key-4"))
                .thenReturn(Optional.of(created));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createPurchaseReturn(1L, request("PR-key-4", 2)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(supplierPayableService, times(1)).recordReturn(anyLong(), any(), anyLong());
    }

    @Test
    void createPurchaseReturn_overlongKey_rejectedWithoutTruncation() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.createPurchaseReturn(1L, request("x".repeat(65), 1)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(purchaseReturnRepository, never()).insertIfAbsent(any());
        verify(warehouseService, never()).returnPurchaseStock(
                anyString(), anyString(), anyString(), anyInt(), any(), any(), anyString(), anyString());
    }
}

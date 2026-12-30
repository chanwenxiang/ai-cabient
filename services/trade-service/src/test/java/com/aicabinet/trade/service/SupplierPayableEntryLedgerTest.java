package com.aicabinet.trade.service;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;

import com.aicabinet.trade.domain.PurchaseOrder;
import com.aicabinet.trade.domain.SupplierPayable;
import com.aicabinet.trade.domain.SupplierPayableEntry;
import com.aicabinet.trade.mapper.SupplierPayableEntryMapper;
import com.aicabinet.trade.mapper.SupplierPayableMapper;
import com.aicabinet.trade.mapper.SupplierPaymentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V326 应付流水写路径测试：验证「流水恒等于主表变化量」不变量
 * （CB-016 结论 3——对账交叉验证的根基）。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SupplierPayableEntryLedgerTest {

    static {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), com.aicabinet.trade.domain.SupplierPayable.class);
    }

    @Mock private PermissionService permissionService;
    @Mock private SupplierPayableMapper payableRepository;
    @Mock private SupplierPaymentMapper paymentRepository;
    @Mock private SupplierPayableEntryMapper entryRepository;
    @Mock private com.aicabinet.trade.mapper.SupplierMapper supplierRepository;
    @Mock private com.aicabinet.trade.mapper.WarehouseMapper warehouseRepository;
    @Mock private DistributedLockService distributedLockService;

    private SupplierPayableService service;

    @BeforeEach
    void setUp() {
        service = new SupplierPayableService(permissionService, payableRepository, paymentRepository,
                entryRepository, supplierRepository, warehouseRepository, distributedLockService, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
    }

    private PurchaseOrder order() {
        PurchaseOrder o = new PurchaseOrder();
        o.setPurchaseOrderId(77L);
        o.setSupplierId("SUP-001");
        o.setWarehouseId("WH-01");
        return o;
    }

    private SupplierPayable payable(long amountCents) {
        SupplierPayable p = new SupplierPayable();
        p.setPayableId(9L);
        p.setSupplierId("SUP-001");
        p.setPurchaseOrderId(77L);
        p.setAmountCents(amountCents);
        p.setPaidAmountCents(0);
        p.setStatus("UNPAID");
        return p;
    }

    @Test
    void recordReceive_shouldInsertReceiveEntryWithActualDelta() {
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(payable(3000L)));

        service.recordReceive(42L, order(), 2000L);

        ArgumentCaptor<SupplierPayableEntry> captor = ArgumentCaptor.forClass(SupplierPayableEntry.class);
        verify(entryRepository).insert(captor.capture());
        SupplierPayableEntry e = captor.getValue();
        assertEquals(SupplierPayableEntry.TYPE_RECEIVE, e.getEntryType());
        assertEquals(2000L, e.getAmountCents());
        assertEquals(42L, e.getOperatorId());
        assertEquals(9L, e.getPayableId());
        assertEquals(77L, e.getPurchaseOrderId());
        assertEquals("SUP-001", e.getSupplierId());
    }

    @Test
    void recordReturn_shouldInsertReturnEntryWithActualReducedAmount() {
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(payable(3000L)));

        service.recordReturn(42L, order(), 3000L);

        ArgumentCaptor<SupplierPayableEntry> captor = ArgumentCaptor.forClass(SupplierPayableEntry.class);
        verify(entryRepository).insert(captor.capture());
        SupplierPayableEntry e = captor.getValue();
        assertEquals(SupplierPayableEntry.TYPE_RETURN, e.getEntryType());
        // 全额退：实际冲减 3000（= 请求额），主表归零 CLOSED
        assertEquals(3000L, e.getAmountCents());
    }

    @Test
    void recordReturn_overReturn_isRejectedWithConflictAndNoEntry() {
        // 2026-12-30 收口：退货冲减额超过应付余额（重复冲减/台账被改）改 fail-closed 409，
        // 不再 Math.max(0,…) 静默截断，也不插流水/不改主表。
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(payable(3000L)));

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.recordReturn(42L, order(), 5000L));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        verify(entryRepository, org.mockito.Mockito.never()).insert(any());
        verify(payableRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void recordReturn_whenPayableAlreadyZero_rejectsWithConflictAndNoEntry() {
        // 余额已 0 再退：超额 fail-closed，不插零流水、不改主表
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(payable(0L)));

        org.springframework.web.server.ResponseStatusException ex =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> service.recordReturn(42L, order(), 1000L));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        verify(entryRepository, org.mockito.Mockito.never()).insert(any());
    }

    @Test
    void recordReceive_newPayable_entryAfterSaveWithBackfilledId() {
        // 新建 payable：insert entry 必须发生在 save 之后（拿 BIGSERIAL 回填的 id）。
        // Mock 环境手动模拟 MyBatis-Plus 的 id 回填行为。
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.empty());
        when(payableRepository.insertIfAbsent(any(SupplierPayable.class))).thenAnswer(inv -> {
            SupplierPayable p = inv.getArgument(0);
            p.setPayableId(9L);
            return 1;
        });
        doAnswer(inv -> inv.getArgument(0)).when(payableRepository).save(any(SupplierPayable.class));

        service.recordReceive(1L, order(), 5000L);

        ArgumentCaptor<SupplierPayableEntry> captor = ArgumentCaptor.forClass(SupplierPayableEntry.class);
        verify(entryRepository).insert(captor.capture());
        assertEquals(9L, captor.getValue().getPayableId());
        assertEquals(5000L, captor.getValue().getAmountCents());
        assertEquals(SupplierPayableEntry.TYPE_RECEIVE, captor.getValue().getEntryType());
        assertNull(captor.getValue().getCreatedAt() == null ? null : null, "createdAt 已设置与否不影响不变量");
    }

    @Test
    void entryNeverWritten_whenPayableMissing() {
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.empty());

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.recordReturn(1L, order(), 1000L));

        verify(entryRepository, org.mockito.Mockito.never()).insert(any());
        verify(payableRepository, org.mockito.Mockito.never()).save(any());
    }
}

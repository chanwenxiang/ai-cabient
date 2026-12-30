package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PaySupplierRequest;
import com.aicabinet.trade.domain.PurchaseOrder;
import com.aicabinet.trade.domain.Supplier;
import com.aicabinet.trade.domain.SupplierPayable;
import com.aicabinet.trade.domain.SupplierPayment;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.aicabinet.trade.mapper.SupplierPayableEntryMapper;
import com.aicabinet.trade.mapper.SupplierPayableMapper;
import com.aicabinet.trade.mapper.SupplierPaymentMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
class SupplierPayableServiceTest {

    static {
        // 收付款幂等回写用 LambdaUpdateWrapper 改 SupplierPayable 状态：纯 Mockito 环境需先注册实体缓存
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                SupplierPayable.class);
    }

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant PAID_AT = Instant.parse("2026-11-28T02:00:00Z");
    private static final SettlementPayeeService.OfflinePayeeSnapshot PAYEE =
            new SettlementPayeeService.OfflinePayeeSnapshot(41L, 42L, "测试供应商", "测试供应商", "****1234", "BANK");

    @Mock private PermissionService permissionService;
    @Mock private SupplierPayableMapper payableRepository;
    @Mock private SupplierPaymentMapper paymentRepository;
    @Mock private SupplierPayableEntryMapper entryRepository;
    @Mock private SupplierMapper supplierRepository;
    @Mock private WarehouseMapper warehouseRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private SettlementPayeeService settlementPayeeService;

    private SupplierPayableService service;

    @BeforeEach
    void setUp() {
        service = new SupplierPayableService(permissionService, payableRepository,
                paymentRepository, entryRepository, supplierRepository, warehouseRepository,
                distributedLockService, settlementPayeeService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        when(paymentRepository.insertIfAbsent(any())).thenReturn(1);
        when(payableRepository.insertIfAbsent(any())).thenReturn(1);
        when(settlementPayeeService.resolveForOffline(41L, 42L, "SUP-001", null, null))
                .thenReturn(PAYEE);
    }

    @Test
    void recordReceive_shouldCreatePayableWithTermsBasedDueDate() {
        when(supplierRepository.findById("SUP-001")).thenReturn(Optional.of(supplier(30)));
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.empty());

        service.recordReceive(1L, order(), 5000L);

        ArgumentCaptor<SupplierPayable> captor = ArgumentCaptor.forClass(SupplierPayable.class);
        verify(payableRepository).save(captor.capture());
        SupplierPayable p = captor.getValue();
        assertEquals("SUP-001", p.getSupplierId());
        assertEquals(5000L, p.getAmountCents());
        assertEquals("UNPAID", p.getStatus());
        assertEquals(LocalDate.now(ZONE).plusDays(30), p.getDueDate());
    }

    /** 回归：首收并发另一事务先建单（ON CONFLICT 返回 0）⇒ 回查后累加，不建双单不回滚。 */
    @Test
    void recordReceive_concurrentFirstCreate_requeriesAndAccumulates() {
        SupplierPayable raced = payable(3000L, 0L, "UNPAID");
        when(supplierRepository.findById("SUP-001")).thenReturn(Optional.of(supplier(30)));
        when(payableRepository.findByPurchaseOrderIdForUpdate(any()))
                .thenReturn(Optional.empty(), Optional.of(raced));
        when(payableRepository.insertIfAbsent(any())).thenReturn(0);

        service.recordReceive(1L, order(), 2000L);

        assertEquals(5000L, raced.getAmountCents(), "冲突回查后必须累加到既有应付单");
        verify(payableRepository).save(raced);
    }

    /** 回归：事务未完成前不得释放采购单锁（旧 finally 立即 unlock ⇒ 首收双单窗口）。 */
    @Test
    void recordReceive_lockReleasedOnlyAfterTransactionCompletion() {
        SupplierPayable existing = payable(3000L, 0L, "UNPAID");
        when(payableRepository.findByPurchaseOrderIdForUpdate(any()))
                .thenReturn(Optional.of(existing));
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.recordReceive(1L, order(), 2000L);
            verify(distributedLockService, org.mockito.Mockito.never())
                    .unlock(SupplierPayableService.purchaseOrderPayableLockKey(100L));
            var syncs = org.springframework.transaction.support.TransactionSynchronizationManager
                    .getSynchronizations();
            assertEquals(1, syncs.size(), "必须登记 afterCompletion 释放");
            syncs.forEach(s -> s.afterCompletion(
                    org.springframework.transaction.support.TransactionSynchronization.STATUS_COMMITTED));
            verify(distributedLockService)
                    .unlock(SupplierPayableService.purchaseOrderPayableLockKey(100L));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void recordReceive_shouldAccumulateOnPartialReceives() {
        SupplierPayable existing = payable(3000L, 0L, "UNPAID");
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(existing));

        service.recordReceive(1L, order(), 2000L);

        assertEquals(5000L, existing.getAmountCents());
        assertEquals("UNPAID", existing.getStatus());
    }

    @Test
    void recordReturn_shouldReduceAndCloseWhenZero() {
        SupplierPayable existing = payable(3000L, 0L, "UNPAID");
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(existing));

        service.recordReturn(1L, order(), 3000L);

        assertEquals(0L, existing.getAmountCents());
        assertEquals("CLOSED", existing.getStatus());
    }

    /** 冲减额超应付余额=重复冲减/台账不一致，fail-closed 不静默截断到 0。 */
    @Test
    void recordReturn_exceedingPayableBalance_rejectsWithoutChangingLedger() {
        SupplierPayable existing = payable(3000L, 0L, "UNPAID");
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(existing));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.recordReturn(1L, order(), 3001L));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertTrue(error.getReason().contains("超过供应商应付余额"));
        assertEquals(3000L, existing.getAmountCents());
        assertEquals("UNPAID", existing.getStatus());
        verify(payableRepository, org.mockito.Mockito.never()).save(any());
        verify(entryRepository, org.mockito.Mockito.never()).insert(any());
    }

    @Test
    void recordReturn_whenPayableHasAnyPayment_rejectsWithoutChangingLedger() { 
        SupplierPayable existing = payable(10000L, 2000L, "PARTIAL");
        when(payableRepository.findByPurchaseOrderIdForUpdate(any())).thenReturn(Optional.of(existing));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.recordReturn(1L, order(), 2000L));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertTrue(error.getReason().contains("供应商退款"));
        assertEquals(10000L, existing.getAmountCents());
        assertEquals(2000L, existing.getPaidAmountCents());
        assertEquals("PARTIAL", existing.getStatus());
        verify(payableRepository, org.mockito.Mockito.never()).save(any());
        verify(entryRepository, org.mockito.Mockito.never()).insert(any());
    }

    @Test
    void pay_shouldMarkPaidWhenFullSettlement() {
        SupplierPayable existing = payable(10000L, 0L, "UNPAID");
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));

        service.pay(1L, 1L, payRequest(10000L, "对公转账", "PAY-FULL"));

        assertEquals(10000L, existing.getPaidAmountCents());
        assertEquals("PAID", existing.getStatus());
        ArgumentCaptor<SupplierPayment> captor = ArgumentCaptor.forClass(SupplierPayment.class);
        verify(paymentRepository).insertIfAbsent(captor.capture());
        assertEquals(10000L, captor.getValue().getAmountCents());
        assertEquals(1L, captor.getValue().getPayableId());
        assertEquals(41L, captor.getValue().getPayeeId());
        assertEquals(42L, captor.getValue().getPayeeAccountId());
        assertEquals("****1234", captor.getValue().getAccountNoMaskSnapshot());
        assertEquals("VOUCHER-1", captor.getValue().getVoucherNo());
        assertEquals(PAID_AT, captor.getValue().getPaidAt());
    }

    @Test
    void pay_shouldMarkPartialWhenUnderpaying() {
        SupplierPayable existing = payable(10000L, 0L, "UNPAID");
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));

        service.pay(1L, 1L, payRequest(4000L, null, "PAY-PARTIAL"));

        assertEquals("PARTIAL", existing.getStatus());
        assertEquals(4000L, existing.getPaidAmountCents());
    }

    @Test
    void pay_shouldRejectAmountAboveBalance() {
        SupplierPayable existing = payable(10000L, 5000L, "PARTIAL");
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));

        assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, payRequest(6000L, null, "PAY-OVER")));
    }

    @Test
    void pay_shouldReturnExistingWhenIdempotencyKeyRepeats() {
        SupplierPayable existing = payable(10000L, 5000L, "PARTIAL");
        SupplierPayment prior = priorPayment(1L, 5000L);
        when(paymentRepository.findByIdempotencyKey("PAY-1")).thenReturn(Optional.of(prior));
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));
        when(payableRepository.findById(1L)).thenReturn(Optional.of(existing));

        var dto = service.pay(1L, 1L, payRequest(5000L, "retry", "PAY-1"));

        assertEquals(5000L, dto.balanceCents());
        verify(paymentRepository, org.mockito.Mockito.never()).insertIfAbsent(any());
    }

    @Test
    void pay_shouldRejectBlankIdempotencyKey() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, payRequest(1000L, null, "  ")));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void pay_shouldRejectOverlongIdempotencyKeyWithoutTruncation() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, payRequest(1000L, null, "K".repeat(65))));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void pay_shouldRejectSameKeyWithDifferentAmount() {
        SupplierPayable existing = payable(10000L, 5000L, "PARTIAL");
        SupplierPayment prior = priorPayment(1L, 5000L);
        when(paymentRepository.findByIdempotencyKey("PAY-1")).thenReturn(Optional.of(prior));
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));
        when(payableRepository.findById(1L)).thenReturn(Optional.of(existing));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, payRequest(4000L, null, "PAY-1")));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void pay_shouldRejectSameKeyWithDifferentPayable() {
        SupplierPayment prior = priorPayment(2L, 5000L);
        when(paymentRepository.findByIdempotencyKey("PAY-1")).thenReturn(Optional.of(prior));
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payable(10000L, 5000L, "PARTIAL")));
        when(payableRepository.findById(2L)).thenReturn(Optional.of(payable(10000L, 5000L, "PARTIAL")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, payRequest(5000L, null, "PAY-1")));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void pay_shouldRejectSameKeyWithDifferentPayee() {
        SupplierPayable existing = payable(10000L, 5000L, "PARTIAL");
        when(paymentRepository.findByIdempotencyKey("PAY-1")).thenReturn(Optional.of(priorPayment(1L, 5000L)));
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, new PaySupplierRequest(5000L, null, "PAY-1",
                        43L, 42L, "VOUCHER-1", PAID_AT)));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void pay_shouldRejectSameKeyWithDifferentVoucher() {
        SupplierPayable existing = payable(10000L, 5000L, "PARTIAL");
        when(paymentRepository.findByIdempotencyKey("PAY-1")).thenReturn(Optional.of(priorPayment(1L, 5000L)));
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, new PaySupplierRequest(5000L, null, "PAY-1",
                        41L, 42L, "VOUCHER-2", PAID_AT)));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void pay_shouldRejectSameKeyWithDifferentPaidAt() {
        SupplierPayable existing = payable(10000L, 5000L, "PARTIAL");
        when(paymentRepository.findByIdempotencyKey("PAY-1")).thenReturn(Optional.of(priorPayment(1L, 5000L)));
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.pay(1L, 1L, new PaySupplierRequest(5000L, null, "PAY-1",
                        41L, 42L, "VOUCHER-1", PAID_AT.plusSeconds(60))));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void pay_whenConcurrentInsertWins_replaysWithoutSecondAccrual() {
        SupplierPayable existing = payable(10000L, 0L, "UNPAID");
        SupplierPayment prior = priorPayment(1L, 4000L);
        when(payableRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(existing));
        when(paymentRepository.findByIdempotencyKey("PAY-RACE"))
                .thenReturn(Optional.empty(), Optional.of(prior));
        when(paymentRepository.insertIfAbsent(any())).thenReturn(0);
        when(payableRepository.findById(1L)).thenReturn(Optional.of(existing));

        service.pay(1L, 1L, payRequest(4000L, null, "PAY-RACE"));

        assertEquals(0L, existing.getPaidAmountCents());
        verify(payableRepository, org.mockito.Mockito.never()).save(any());
        verify(paymentRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void listPayables_shouldFlagOverdue() {
        SupplierPayable overdue = payable(2000L, 0L, "UNPAID");
        overdue.setDueDate(LocalDate.now(ZONE).minusDays(3));
        Page<SupplierPayable> page = new Page<>(1, 100);
        page.setRecords(List.of(overdue));
        page.setTotal(1);
        when(payableRepository.searchPage(null, null, 0, 100)).thenReturn(page);
        when(supplierRepository.findById("SUP-001")).thenReturn(Optional.of(supplier(30)));

        var result = service.listPayables(1L, null, null, false);

        assertEquals(1, result.size());
        assertTrue(result.get(0).overdue());
        assertEquals(3, result.get(0).overdueDays());
        assertEquals(2000L, result.get(0).balanceCents());
    }

    @Test
    void summary_shouldAggregateTotalAndOverdueBalances() {
        SupplierPayable overdue = payable(2000L, 0L, "UNPAID");
        overdue.setDueDate(LocalDate.now(ZONE).minusDays(2));
        SupplierPayable normal = payable(3000L, 0L, "UNPAID");
        normal.setDueDate(LocalDate.now(ZONE).plusDays(10));
        when(payableRepository.findAll()).thenReturn(List.of(overdue, normal));
        when(supplierRepository.findById("SUP-001")).thenReturn(Optional.of(supplier(30)));

        var result = service.summary(1L, null);

        assertEquals(1, result.size());
        assertEquals("测试供应商", result.get(0).supplierName());
        assertEquals(2, result.get(0).payableCount());
        assertEquals(5000L, result.get(0).totalBalanceCents());
        assertEquals(2000L, result.get(0).overdueBalanceCents());
    }

    private static SupplierPayment priorPayment(Long payableId, long amountCents) {
        SupplierPayment prior = new SupplierPayment();
        prior.setPaymentId(9L);
        prior.setPayableId(payableId);
        prior.setAmountCents(amountCents);
        prior.setPayeeId(41L);
        prior.setPayeeAccountId(42L);
        prior.setVoucherNo("VOUCHER-1");
        prior.setPaidAt(PAID_AT);
        return prior;
    }

    private static PaySupplierRequest payRequest(long amountCents, String notes, String idempotencyKey) {
        return new PaySupplierRequest(amountCents, notes, idempotencyKey,
                41L, 42L, "VOUCHER-1", PAID_AT);
    }

    private static PurchaseOrder order() {
        PurchaseOrder o = new PurchaseOrder();
        o.setPurchaseOrderId(100L);
        o.setSupplierId("SUP-001");
        o.setWarehouseId("WH-001");
        return o;
    }

    private static Supplier supplier(int termsDays) {
        Supplier s = new Supplier();
        s.setSupplierId("SUP-001");
        s.setSupplierName("测试供应商");
        s.setPaymentTermsDays(termsDays);
        return s;
    }

    private static SupplierPayable payable(long amount, long paid, String status) {
        SupplierPayable p = new SupplierPayable();
        p.setPayableId(1L);
        p.setSupplierId("SUP-001");
        p.setPurchaseOrderId(100L);
        p.setWarehouseId("WH-001");
        p.setAmountCents(amount);
        p.setPaidAmountCents(paid);
        p.setStatus(status);
        p.setDueDate(LocalDate.now(ZONE).plusDays(30));
        return p;
    }
}

package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.support.PagingSupport;
import com.aicabinet.common.dto.PaySupplierRequest;
import com.aicabinet.common.dto.SupplierPayableDto;
import com.aicabinet.common.dto.SupplierPayableSummaryDto;
import com.aicabinet.common.dto.SupplierPaymentDto;
import com.aicabinet.trade.domain.PurchaseOrder;
import com.aicabinet.trade.domain.SupplierPayable;
import com.aicabinet.trade.domain.SupplierPayableEntry;
import com.aicabinet.trade.domain.SupplierPayment;
import com.aicabinet.trade.mapper.SupplierMapper;
import com.aicabinet.trade.mapper.SupplierPayableEntryMapper;
import com.aicabinet.trade.mapper.SupplierPayableMapper;
import com.aicabinet.trade.mapper.SupplierPaymentMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 供应商应付账款：采购收货自动生成/累加应付，退货冲减，付款核销，
 * 并按账期给出逾期与欠款汇总。
 */
@Service
public class SupplierPayableService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int DEFAULT_TERMS_DAYS = 30;
    private static final String PERM_OPS_PROCUREMENT_LIST = "ops:procurement:list";

    private final PermissionService permissionService;
    private final SupplierPayableMapper payableRepository;
    private final SupplierPaymentMapper paymentRepository;
    private final SupplierPayableEntryMapper entryRepository;
    private final SupplierMapper supplierRepository;
    private final WarehouseMapper warehouseRepository;
    private final DistributedLockService distributedLockService;
    private final SettlementPayeeService settlementPayeeService;
    private final SupplierPayableService self;

    public SupplierPayableService(PermissionService permissionService,
                                  SupplierPayableMapper payableRepository,
                                  SupplierPaymentMapper paymentRepository,
                                  SupplierPayableEntryMapper entryRepository,
                                  SupplierMapper supplierRepository,
                                  WarehouseMapper warehouseRepository,
                                  DistributedLockService distributedLockService,
                                  SettlementPayeeService settlementPayeeService,
                                  @Lazy SupplierPayableService self) {
        this.permissionService = permissionService;
        this.payableRepository = payableRepository;
        this.paymentRepository = paymentRepository;
        this.entryRepository = entryRepository;
        this.supplierRepository = supplierRepository;
        this.warehouseRepository = warehouseRepository;
        this.distributedLockService = distributedLockService;
        this.settlementPayeeService = settlementPayeeService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public List<SupplierPayableDto> listPayables(Long operatorId, String supplierId,
                                                 String status, boolean overdueOnly) {
        permissionService.requirePermission(operatorId, PERM_OPS_PROCUREMENT_LIST);
        // 单页上限 100，size=500 会静默截断；聚合全页供导出/汇总类调用方。
        List<SupplierPayableDto> all = new ArrayList<>();
        for (int page = 0; ; page++) {
            var result = self.listPayablesPage(operatorId, supplierId, status, overdueOnly, page, 100);
            all.addAll(result.items());
            if (all.size() >= result.total() || result.items().isEmpty()) return all;
        }
    }

    @Transactional(readOnly = true)
    public PageResult<SupplierPayableDto> listPayablesPage(Long operatorId, String supplierId,
                                                           String status, boolean overdueOnly,
                                                           int page, int size) {
        return listPayablesPage(operatorId, supplierId, status, overdueOnly, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<SupplierPayableDto> listPayablesPage(Long operatorId, String supplierId,
                                                           String status, boolean overdueOnly,
                                                           String keyword,
                                                           int page, int size) {
        permissionService.requirePermission(operatorId, PERM_OPS_PROCUREMENT_LIST);
        List<SupplierPayableDto> all;
        boolean hasKeyword = keyword != null && !keyword.isBlank();
        if (overdueOnly || hasKeyword) {
            all = payableRepository.findAllByOrderByDueDateAsc().stream()
                    .filter(p -> supplierId == null || supplierId.isBlank()
                            || supplierId.trim().equals(p.getSupplierId()))
                    .filter(p -> status == null || status.isBlank()
                            || status.trim().equalsIgnoreCase(p.getStatus()))
                    .filter(p -> !overdueOnly || isOverdue(p))
                    .filter(p -> !hasKeyword || matchesPayableKeyword(p,
                            keyword.trim().toLowerCase(java.util.Locale.ROOT)))
                    .map(this::toDto)
                    .toList();
        } else {
            int p = Math.max(page, 0);
            int s = Math.min(Math.max(size, 1), 100);
            var result = payableRepository.searchPage(supplierId, status, p, s);
            return new PageResult<>(
                    result.getRecords().stream().map(this::toDto).toList(),
                    p, s, result.getTotal());
        }
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        int from = PagingSupport.offset(p, s, all.size());
        if (from >= all.size()) {
            return new PageResult<>(List.of(), p, s, all.size());
        }
        int to = Math.min(from + s, all.size());
        return new PageResult<>(all.subList(from, to), p, s, all.size());
    }

    @Transactional(readOnly = true)
    public List<SupplierPayableSummaryDto> summary(Long operatorId, String supplierId) {
        permissionService.requirePermission(operatorId, PERM_OPS_PROCUREMENT_LIST);
        Map<String, long[]> agg = new LinkedHashMap<>(); // supplierId -> [count, balance, overdueBalance]
        for (SupplierPayable p : payableRepository.findAll()) {
            if (supplierId == null || supplierId.isBlank() || supplierId.trim().equals(p.getSupplierId())) {
                long bal = balance(p);
                if (bal > 0) {
                    long[] row = agg.computeIfAbsent(p.getSupplierId(), k -> new long[3]);
                    row[0]++;
                    row[1] += bal;
                    if (isOverdue(p)) {
                        row[2] += bal;
                    }
                }
            }
        }
        List<SupplierPayableSummaryDto> out = new ArrayList<>();
        for (Map.Entry<String, long[]> e : agg.entrySet()) {
            long[] row = e.getValue();
            out.add(new SupplierPayableSummaryDto(
                    e.getKey(),
                    supplierName(e.getKey()),
                    (int) row[0],
                    row[1],
                    row[2]));
        }
        out.sort(Comparator.comparingLong(SupplierPayableSummaryDto::overdueBalanceCents).reversed()
                .thenComparingLong(SupplierPayableSummaryDto::totalBalanceCents).reversed());
        return out;
    }

    @Transactional
    public SupplierPayableDto pay(Long operatorId, Long payableId, PaySupplierRequest request) {
        permissionService.requirePermission(operatorId, "ops:procurement:edit");
        if (request.amountCents() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amountCents must be positive");
        }
        if (request.paidAt() == null || request.paidAt().isAfter(Instant.now().plusSeconds(300))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "paidAt 不能为空且不能晚于当前时间");
        }
        if (request.payeeId() == null || request.payeeAccountId() == null
                || request.voucherNo() == null || request.voucherNo().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "收款方、收款账户与付款凭证号不能为空");
        }
        String idemKey = requireIdempotencyKey(request.idempotencyKey());
        return runWithPayableLock(payableId, () -> doPay(operatorId, payableId, request, idemKey));
    }

    private SupplierPayableDto doPay(Long operatorId, Long payableId, PaySupplierRequest request, String idemKey) {
        // CONCURRENCY: 调用方持应付单分布式锁，方法内再 FOR UPDATE 应付单；幂等键唯一约束兜住并发重放。
        SupplierPayable payable = payableRepository.findByIdForUpdate(payableId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "payable not found"));
        SupplierPayment existingPayment = paymentRepository.findByIdempotencyKey(idemKey).orElse(null);
        if (existingPayment != null) {
            return replayPayment(existingPayment, payableId, request);
        }
        long balance = balance(payable);
        if (balance <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "payable has no outstanding balance");
        }
        if (request.amountCents() > balance) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount exceeds payable balance");
        }

        SettlementPayeeService.OfflinePayeeSnapshot payee = settlementPayeeService.resolveForOffline(
                request.payeeId(), request.payeeAccountId(), payable.getSupplierId(), null, null);
        Instant paidAt = request.paidAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        SupplierPayment payment = new SupplierPayment();
        payment.setSupplierId(payable.getSupplierId());
        payment.setPayableId(payableId);
        payment.setAmountCents(request.amountCents());
        payment.setOperatorId(operatorId);
        payment.setNotes(trimToNull(request.notes()));
        payment.setIdempotencyKey(idemKey);
        payment.setPayeeId(payee.payeeId());
        payment.setPayeeAccountId(payee.payeeAccountId());
        payment.setPayeeNameSnapshot(payee.payeeName());
        payment.setAccountNameSnapshot(payee.accountName());
        payment.setAccountNoMaskSnapshot(payee.accountNoMask());
        payment.setChannelSnapshot(payee.channel());
        payment.setVoucherNo(request.voucherNo().trim());
        payment.setPaidAt(paidAt);
        payment.setCreatedAt(Instant.now());
        if (paymentRepository.insertIfAbsent(payment) == 0) {
            SupplierPayment raced = paymentRepository.findByIdempotencyKey(idemKey)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "付款幂等冲突"));
            return replayPayment(raced, payableId, request);
        }

        payable.setPaidAmountCents(payable.getPaidAmountCents() + request.amountCents());
        long remaining = balance(payable);
        if (remaining <= 0) {
            payable.setStatus("PAID");
            payable.setPaidAt(Instant.now());
        } else {
            payable.setStatus("PARTIAL");
        }
        payable.setUpdatedAt(Instant.now());
        payableRepository.save(payable);
        return toDto(payable);
    }

    private SupplierPayableDto replayPayment(SupplierPayment payment, Long payableId, PaySupplierRequest request) {
        if (!payment.getPayableId().equals(payableId) || payment.getAmountCents() != request.amountCents()
                || !java.util.Objects.equals(payment.getPayeeId(), request.payeeId())
                || !java.util.Objects.equals(payment.getPayeeAccountId(), request.payeeAccountId())
                || !java.util.Objects.equals(payment.getVoucherNo(), request.voucherNo().trim())
                || !java.util.Objects.equals(payment.getPaidAt(),
                        request.paidAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "付款幂等键已用于不同应付单、金额或付款资料");
        }
        SupplierPayable payable = payableRepository.findById(payment.getPayableId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "payable not found"));
        return toDto(payable);
    }

    /** 采购收货后累加应付金额，首次收货按供应商账期生成到期日。 */
    @Transactional
    public void recordReceive(Long operatorId, PurchaseOrder order, long receivedValueCents) {
        if (receivedValueCents <= 0 || order == null || order.getPurchaseOrderId() == null) {
            return;
        }
        runWithPurchaseOrderLock(order.getPurchaseOrderId(),
                () -> doRecordReceive(operatorId, order, receivedValueCents));
    }

    private void doRecordReceive(Long operatorId, PurchaseOrder order, long receivedValueCents) {
        SupplierPayable payable = payableRepository.findByPurchaseOrderIdForUpdate(order.getPurchaseOrderId())
                .orElse(null);
        if (payable == null) {
            payable = new SupplierPayable();
            payable.setSupplierId(order.getSupplierId());
            payable.setPurchaseOrderId(order.getPurchaseOrderId());
            payable.setWarehouseId(order.getWarehouseId());
            payable.setAmountCents(0);
            payable.setPaidAmountCents(0);
            payable.setStatus("UNPAID");
            payable.setDueDate(LocalDate.now(ZONE).plusDays(termsDays(order.getSupplierId())));
            payable.setCreatedAt(Instant.now());
            payable.setUpdatedAt(Instant.now());
            // 首收并发兜底：V159 uq_supplier_payable_po 唯一索引 + ON CONFLICT DO NOTHING。
            // 锁过期/释放时序竞态下另一事务先建单 ⇒ 回查 FOR UPDATE 后走同一累加路径，
            // 不建双单、也不因 DuplicateKey 把整个收货事务打回滚。
            if (payableRepository.insertIfAbsent(payable) == 0) {
                payable = payableRepository.findByPurchaseOrderIdForUpdate(order.getPurchaseOrderId())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "应付账款并发创建冲突，请重试"));
            }
        }
        payable.setAmountCents(payable.getAmountCents() + receivedValueCents);
        refreshStatus(payable);
        payable.setUpdatedAt(Instant.now());
        payableRepository.save(payable);
        // 已结清/已关闭单再收货重开：updateById 忽略 null，须显式清旧 paid_at。
        if (!"PAID".equals(payable.getStatus())) {
            clearPaidAt(payable.getPayableId());
        }
        // V326 流水：与主表更新同事务。entry 记「主表实际增量」= receivedValueCents，
        // 保证「Σ(RECEIVE+OPENING)−Σ(RETURN)−Σ付款 ≡ 主表余额」恒成立（对账交叉验证的根基）。
        // payableId 必须在 save 之后取（新建时 id 由 BIGSERIAL 回填）。
        insertEntry(payable, SupplierPayableEntry.TYPE_RECEIVE, receivedValueCents, operatorId,
                "收货累加应付");
    }

    @Transactional
    public void assertPurchaseOrderNotPaid(Long purchaseOrderId) {
        SupplierPayable payable = payableRepository.findByPurchaseOrderIdForUpdate(purchaseOrderId)
                .orElse(null);
        if (payable != null && payable.getPaidAmountCents() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该采购单已有付款，不能直接退货；请先走供应商退款或人工资金处理");
        }
    }

    /** 采购退货冲减应付金额；金额归零后关闭应付单。 */
    @Transactional
    public void recordReturn(Long operatorId, PurchaseOrder order, long returnedValueCents) {
        if (returnedValueCents <= 0 || order == null || order.getPurchaseOrderId() == null) {
            return;
        }
        runWithPurchaseOrderLock(order.getPurchaseOrderId(),
                () -> doRecordReturn(operatorId, order, returnedValueCents));
    }

    private void doRecordReturn(Long operatorId, PurchaseOrder order, long returnedValueCents) {
        SupplierPayable payable = payableRepository.findByPurchaseOrderIdForUpdate(order.getPurchaseOrderId())
                .orElse(null);
        if (payable == null) {
            // 有退货价值却无应付单=收货应付台账缺失；静默放行会扣库存不冲应付、对账脱节。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该采购单无供应商应付记录，禁止退货冲减，请先核对收货应付台账");
        }
        if (payable.getPaidAmountCents() > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该采购单已有付款，不能直接退货；请先走供应商退款或人工资金处理");
        }
        // 🔴 冲减额不得超过应付余额：正常口径下应付余额=累计收货额−累计已退额
        // （已付款上方已拒），本次退货额必然 ≤ 余额。超额只可能是重复冲减或
        // 台账被人工改动——此前 Math.max(0,…) 静默截断会把重复冲减吞掉、
        // 库存已扣而应付少冲，对账才暴露。fail-closed 整笔回滚，先核对台账。
        long oldAmount = payable.getAmountCents();
        if (returnedValueCents > oldAmount) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "采购退货冲减额超过供应商应付余额（应付 " + oldAmount + " 分，本次退货 "
                            + returnedValueCents + " 分），禁止退货，请先核对收货/退货应付台账");
        }
        payable.setAmountCents(oldAmount - returnedValueCents);
        long actualReduced = returnedValueCents;
        if (payable.getAmountCents() <= 0) {
            payable.setStatus("CLOSED");
            payable.setPaidAt(Instant.now());
        } else {
            refreshStatus(payable);
        }
        payable.setUpdatedAt(Instant.now());
        payableRepository.save(payable);
        if (actualReduced > 0) {
            insertEntry(payable, SupplierPayableEntry.TYPE_RETURN, actualReduced, operatorId,
                    "退货冲减应付");
        }
    }

    /**
     * 批次2 采购退货作废：应付金额加回。流水记 RECEIVE 型增量，保
     * 「Σ(RECEIVE+OPENING)−Σ(RETURN)−Σ付款 ≡ 主表余额」不变量；
     * 已付款单拒绝（与退货同口径，防作废把已付金额重复计入应付）。
     */
    @Transactional
    public void recordReturnVoid(Long operatorId, PurchaseOrder order, long restoredValueCents) {
        if (restoredValueCents <= 0 || order == null || order.getPurchaseOrderId() == null) {
            return;
        }
        runWithPurchaseOrderLock(order.getPurchaseOrderId(), () -> {
            SupplierPayable payable = payableRepository.findByPurchaseOrderIdForUpdate(order.getPurchaseOrderId())
                    .orElse(null);
            if (payable == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该采购单无供应商应付记录，禁止作废退货恢复应付，请先核对台账");
            }
            if (payable.getPaidAmountCents() > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该采购单已有付款，不能作废采购退货；请走供应商退款或人工资金处理");
            }
            payable.setAmountCents(payable.getAmountCents() + restoredValueCents);
            payable.setPaidAt(null);
            refreshStatus(payable);
            payable.setUpdatedAt(Instant.now());
            payableRepository.save(payable);
            // updateById 忽略 null 列：作废恢复应付必须显式清 paid_at
            clearPaidAt(payable.getPayableId());
            insertEntry(payable, SupplierPayableEntry.TYPE_RECEIVE, restoredValueCents, operatorId,
                    "采购退货作废恢复应付");
        });
    }

    /** 插入应付流水；失败即整个事务回滚（主表与流水永远同生同死，不允许「改了账没留痕」）。 */
    private void insertEntry(SupplierPayable payable, String entryType, long amountCents,
                             Long operatorId, String notes) {
        SupplierPayableEntry entry = new SupplierPayableEntry();
        entry.setSupplierId(payable.getSupplierId());
        entry.setPayableId(payable.getPayableId());
        entry.setPurchaseOrderId(payable.getPurchaseOrderId());
        entry.setEntryType(entryType);
        entry.setAmountCents(amountCents);
        entry.setOperatorId(operatorId);
        entry.setNotes(notes);
        entry.setCreatedAt(Instant.now());
        entryRepository.insert(entry);
    }

    static String payableLockKey(Long payableId) {
        return "supplier:payable:" + payableId;
    }

    static String purchaseOrderPayableLockKey(Long purchaseOrderId) {
        return "supplier:payable:po:" + purchaseOrderId;
    }

    private <T> T runWithPayableLock(Long payableId, java.util.function.Supplier<T> action) {
        return runWithLock(payableLockKey(payableId), action);
    }

    private void runWithPurchaseOrderLock(Long purchaseOrderId, Runnable action) {
        runWithPurchaseOrderLock(purchaseOrderId, () -> {
            action.run();
            return null;
        });
    }

    private <T> T runWithPurchaseOrderLock(Long purchaseOrderId, java.util.function.Supplier<T> action) {
        return runWithLock(purchaseOrderPayableLockKey(purchaseOrderId), action);
    }

    /**
     * 持锁执行并把释放延到事务完成（afterCompletion，提交/回滚都释放）。
     *
     * <p>旧实现 finally 立即 unlock，而调用方 recordReceive/pay 等带 {@code @Transactional}
     * （或被外层收货事务包裹）：锁在提交前释放，另一事务查不到未提交的应付单、
     * FOR UPDATE 也锁不到不存在的行 ⇒ 首收可并发建双单（靠唯一索引才没真双写，
     * 但败者整笔收货回滚）。无事务时（单测直调）立即释放，保持原行为。
     */
    private <T> T runWithLock(String lockKey, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "应付账款处理中，请稍后重试");
        }
        java.util.concurrent.atomic.AtomicBoolean released =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        Runnable unlockOnce = () -> {
            if (released.compareAndSet(false, true)) {
                distributedLockService.unlock(lockKey);
            }
        };
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            if (org.springframework.transaction.support.TransactionSynchronizationManager
                    .isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager
                        .registerSynchronization(
                                new org.springframework.transaction.support.TransactionSynchronization() {
                                    @Override
                                    public void afterCompletion(int status) {
                                        unlockOnce.run();
                                    }
                                });
            } else {
                unlockOnce.run();
            }
        }
    }

    private static String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "idempotencyKey 不能为空");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "idempotencyKey 不能超过 64 个字符");
        }
        return trimmed;
    }

    private void refreshStatus(SupplierPayable payable) {
        long remaining = balance(payable);
        if (remaining <= 0) {
            payable.setStatus("PAID");
            payable.setPaidAt(Instant.now());
        } else if (payable.getPaidAmountCents() > 0) {
            payable.setStatus("PARTIAL");
        } else {
            payable.setStatus("UNPAID");
        }
    }

    private int termsDays(String supplierId) {
        return supplierRepository.findById(supplierId)
                .map(s -> s.getPaymentTermsDays() >= 0 ? s.getPaymentTermsDays() : DEFAULT_TERMS_DAYS)
                .orElse(DEFAULT_TERMS_DAYS);
    }

    private static long balance(SupplierPayable p) {
        return Math.max(0, p.getAmountCents() - p.getPaidAmountCents());
    }

    private boolean isOverdue(SupplierPayable p) {
        return balance(p) > 0 && p.getDueDate() != null && p.getDueDate().isBefore(LocalDate.now(ZONE));
    }

    private boolean matchesPayableKeyword(SupplierPayable p, String kwLower) {
        return containsKw(p.getSupplierId(), kwLower)
                || containsKw(supplierName(p.getSupplierId()), kwLower)
                || containsKw(p.getWarehouseId(), kwLower)
                || containsKw(warehouseName(p.getWarehouseId()), kwLower)
                || containsKw(p.getNotes(), kwLower)
                || (p.getPayableId() != null && String.valueOf(p.getPayableId()).contains(kwLower))
                || (p.getPurchaseOrderId() != null
                        && String.valueOf(p.getPurchaseOrderId()).contains(kwLower));
    }

    private static boolean containsKw(String value, String kwLower) {
        return value != null && value.toLowerCase(java.util.Locale.ROOT).contains(kwLower);
    }

    private SupplierPayableDto toDto(SupplierPayable p) {
        long balance = balance(p);
        boolean overdue = isOverdue(p);
        int overdueDays = overdue
                ? (int) ChronoUnit.DAYS.between(p.getDueDate(), LocalDate.now(ZONE))
                : 0;
        List<SupplierPaymentDto> payments = paymentRepository.findByPayableIdOrderByCreatedAtAsc(p.getPayableId())
                .stream()
                .map(pm -> new SupplierPaymentDto(
                        pm.getPaymentId(),
                        pm.getSupplierId(),
                        pm.getPayableId(),
                        pm.getAmountCents(),
                        pm.getOperatorId(),
                        pm.getNotes(),
                        pm.getPayeeId(),
                        pm.getPayeeAccountId(),
                        pm.getPayeeNameSnapshot(),
                        pm.getAccountNameSnapshot(),
                        pm.getAccountNoMaskSnapshot(),
                        pm.getChannelSnapshot(),
                        pm.getVoucherNo(),
                        pm.getPaidAt(),
                        pm.getCreatedAt()))
                .toList();
        return new SupplierPayableDto(
                p.getPayableId(),
                p.getSupplierId(),
                supplierName(p.getSupplierId()),
                p.getPurchaseOrderId(),
                p.getWarehouseId(),
                warehouseName(p.getWarehouseId()),
                p.getAmountCents(),
                p.getPaidAmountCents(),
                balance,
                p.getStatus(),
                p.getDueDate(),
                overdue,
                overdueDays,
                p.getNotes(),
                p.getCreatedAt(),
                payments);
    }

    private String supplierName(String supplierId) {
        return supplierRepository.findById(supplierId)
                .map(s -> s.getSupplierName())
                .orElse(supplierId);
    }

    private String warehouseName(String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            return "—";
        }
        return warehouseRepository.findById(warehouseId)
                .map(w -> w.getWarehouseName())
                .orElse(warehouseId);
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** updateById 忽略 null 列：作废恢复应付显式清 paid_at。 */
    private void clearPaidAt(Long payableId) {
        payableRepository.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<SupplierPayable>lambdaUpdate()
                        .eq(SupplierPayable::getPayableId, payableId)
                        .set(SupplierPayable::getPaidAt, null));
    }
}

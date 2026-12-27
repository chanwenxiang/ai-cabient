package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.SupplierPayable;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface SupplierPayableMapper extends BaseTradeMapper<SupplierPayable> {

    SupplierPayable findByIdForUpdateRaw(@Param("payableId") Long payableId);

    SupplierPayable findByPurchaseOrderIdForUpdateRaw(@Param("purchaseOrderId") Long purchaseOrderId);

    default Optional<SupplierPayable> findByIdForUpdate(Long payableId) {
        return Optional.ofNullable(findByIdForUpdateRaw(payableId));
    }

    default Optional<SupplierPayable> findByPurchaseOrderIdForUpdate(Long purchaseOrderId) {
        return Optional.ofNullable(findByPurchaseOrderIdForUpdateRaw(purchaseOrderId));
    }

    /**
     * 首收建单幂等 INSERT：命中 V159 唯一索引 {@code uq_supplier_payable_po}
     * （purchase_order_id）时 DO NOTHING 返回 0，调用方回查 FOR UPDATE 后累加。
     * 禁 catch DuplicateKey 后同事务回查（PG 事务已 aborted）。
     *
     * @return 1=新插入（payableId 回填）；0=并发已建单
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO supplier_payable
                (supplier_id, purchase_order_id, warehouse_id, amount_cents, paid_amount_cents,
                 status, due_date, notes, created_at, updated_at, paid_at)
            VALUES
                (#{supplierId}, #{purchaseOrderId}, #{warehouseId}, #{amountCents}, #{paidAmountCents},
                 #{status}, #{dueDate}, #{notes}, #{createdAt}, #{updatedAt}, #{paidAt})
            ON CONFLICT (purchase_order_id) DO NOTHING
            """)
    @org.apache.ibatis.annotations.Options(useGeneratedKeys = true, keyProperty = "payableId", keyColumn = "payable_id")
    int insertIfAbsent(SupplierPayable payable);

    default Optional<SupplierPayable> findByPurchaseOrderId(Long purchaseOrderId) {
        return Optional.ofNullable(selectOne(Wrappers.<SupplierPayable>lambdaQuery()
                .eq(SupplierPayable::getPurchaseOrderId, purchaseOrderId)));
    }

    default List<SupplierPayable> findAllByOrderByDueDateAsc() {
        return selectList(Wrappers.<SupplierPayable>lambdaQuery()
                .orderByAsc(SupplierPayable::getDueDate)
                .orderByDesc(SupplierPayable::getPayableId));
    }

    /** page 为 0-based；overdueOnly 在 service 层二次过滤。 */
    default Page<SupplierPayable> searchPage(String supplierId, String status, int page, int size) {
        var query = Wrappers.<SupplierPayable>lambdaQuery()
                .orderByAsc(SupplierPayable::getDueDate)
                .orderByDesc(SupplierPayable::getPayableId);
        if (supplierId != null && !supplierId.isBlank()) {
            query.eq(SupplierPayable::getSupplierId, supplierId.trim());
        }
        if (status != null && !status.isBlank()) {
            query.eq(SupplierPayable::getStatus, status.trim().toUpperCase());
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }
}

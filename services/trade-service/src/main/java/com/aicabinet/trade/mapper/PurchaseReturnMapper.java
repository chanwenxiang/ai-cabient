package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PurchaseReturn;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;
import java.util.Optional;

@Mapper
public interface PurchaseReturnMapper extends BaseTradeMapper<PurchaseReturn> {

    default Optional<PurchaseReturn> findByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<PurchaseReturn>lambdaQuery()
                .eq(PurchaseReturn::getIdempotencyKey, idempotencyKey.trim())));
    }

    /**
     * V668 带键建退货单幂等 INSERT：命中部分唯一索引
     * {@code uk_purchase_return_idempotency_key} 时 DO NOTHING 返回 0，
     * 调用方回查原单核对指纹后回放/409。禁 catch DuplicateKey 后同事务回查
     * （PG 事务已 aborted）。无键单不走本方法（idempotency_key 恒 NULL 不碰撞）。
     *
     * @return 1=新插入（returnId 回填）；0=同键已建单
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO purchase_return
                (purchase_order_id, warehouse_id, supplier_id, status, notes,
                 reason_category, responsible_party, defective_flag,
                 idempotency_key, payload_fingerprint, operator_id, created_at)
            VALUES
                (#{purchaseOrderId}, #{warehouseId}, #{supplierId}, #{status}, #{notes},
                 #{reasonCategory}, #{responsibleParty}, #{defectiveFlag},
                 #{idempotencyKey}, #{payloadFingerprint}, #{operatorId}, #{createdAt})
            ON CONFLICT (idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING
            """)
    @org.apache.ibatis.annotations.Options(useGeneratedKeys = true, keyProperty = "returnId", keyColumn = "return_id")
    int insertIfAbsent(PurchaseReturn purchaseReturn);

    default List<PurchaseReturn> findAllByOrderByCreatedAtDesc() {
        return selectList(Wrappers.<PurchaseReturn>lambdaQuery().orderByDesc(PurchaseReturn::getCreatedAt));
    }

    /** page 为 0-based。 */
    default Page<PurchaseReturn> searchPage(String keyword, String warehouseId, int page, int size) {
        var query = Wrappers.<PurchaseReturn>lambdaQuery().orderByDesc(PurchaseReturn::getCreatedAt);
        if (warehouseId != null && !warehouseId.isBlank()) {
            query.eq(PurchaseReturn::getWarehouseId, warehouseId.trim());
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            query.and(w -> {
                w.like(PurchaseReturn::getSupplierId, kw)
                        .or().like(PurchaseReturn::getWarehouseId, kw)
                        .or().like(PurchaseReturn::getNotes, kw);
                try {
                    long id = Long.parseLong(kw);
                    w.or().eq(PurchaseReturn::getReturnId, id)
                            .or().eq(PurchaseReturn::getPurchaseOrderId, id);
                } catch (NumberFormatException ignored) {
                    // not numeric
                }
            });
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }
}

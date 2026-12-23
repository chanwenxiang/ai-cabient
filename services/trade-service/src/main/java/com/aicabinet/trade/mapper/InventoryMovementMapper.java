package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.InventoryMovement;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface InventoryMovementMapper extends BaseTradeMapper<InventoryMovement> {

    default List<InventoryMovement> findByDeviceIdOrderByCreatedAtDesc(String deviceId) {
        return selectList(Wrappers.<InventoryMovement>lambdaQuery()
                .eq(InventoryMovement::getDeviceId, deviceId)
                .orderByDesc(InventoryMovement::getCreatedAt)
                .last("LIMIT 200"));
    }

    /** N-001：按 (ref_type, ref_id) 幂等键判断流水是否已存在（自动报废 EXPIRY_WRITEOFF:&lt;lotId&gt;）。 */
    default boolean existsByRefTypeAndRefId(String refType, String refId) {
        Long count = selectCount(Wrappers.<InventoryMovement>lambdaQuery()
                .eq(InventoryMovement::getRefType, refType)
                .eq(InventoryMovement::getRefId, refId));
        return count != null && count > 0;
    }

    /**
     * 2026-12-23：退款回库按原订单扣减流水核限额——取本单本柜本 SKU 全部流水（按发生顺序），
     * 用「原扣减批次与数量 − 已回库数量」计算本次可回补上限。
     */
    default List<InventoryMovement> findByRefTypeAndRefIdAndDeviceIdAndSkuIdOrderByMovementIdAsc(
            String refType, String refId, String deviceId, String skuId) {
        return selectList(Wrappers.<InventoryMovement>lambdaQuery()
                .eq(InventoryMovement::getRefType, refType)
                .eq(InventoryMovement::getRefId, refId)
                .eq(InventoryMovement::getDeviceId, deviceId)
                .eq(InventoryMovement::getSkuId, skuId)
                .orderByAsc(InventoryMovement::getMovementId));
    }

}

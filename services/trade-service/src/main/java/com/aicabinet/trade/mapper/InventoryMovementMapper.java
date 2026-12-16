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

}

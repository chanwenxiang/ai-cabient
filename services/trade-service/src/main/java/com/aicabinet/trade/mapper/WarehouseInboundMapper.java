package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseInbound;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface WarehouseInboundMapper extends BaseTradeMapper<WarehouseInbound> {

    default Optional<WarehouseInbound> findByWarehouseIdAndRequestId(
            String warehouseId, Long operatorId, String requestId) {
        return Optional.ofNullable(selectOne(Wrappers.<WarehouseInbound>lambdaQuery()
                .eq(WarehouseInbound::getWarehouseId, warehouseId)
                .eq(WarehouseInbound::getOperatorId, operatorId)
                .eq(WarehouseInbound::getRequestId, requestId)
                .last("LIMIT 1")));
    }
}

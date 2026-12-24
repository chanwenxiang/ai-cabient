package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseTransferInTransit;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Mapper
public interface WarehouseTransferInTransitMapper extends BaseTradeMapper<WarehouseTransferInTransit> {

    default Optional<WarehouseTransferInTransit> findByLineId(Long lineId) {
        return Optional.ofNullable(selectOne(Wrappers.<WarehouseTransferInTransit>lambdaQuery()
                .eq(WarehouseTransferInTransit::getLineId, lineId)));
    }

    default List<WarehouseTransferInTransit> findByTransferId(Long transferId) {
        return selectList(Wrappers.<WarehouseTransferInTransit>lambdaQuery()
                .eq(WarehouseTransferInTransit::getTransferId, transferId)
                .orderByAsc(WarehouseTransferInTransit::getLineId));
    }

    /** 超时未结清在途（仍有在途量且超过 dueAt），供 72h 异常卡扫描。 */
    default List<WarehouseTransferInTransit> findOverdue(Instant now, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<WarehouseTransferInTransit>lambdaQuery()
                .in(WarehouseTransferInTransit::getStatus, List.of("IN_TRANSIT", "PARTIALLY_RECEIVED"))
                .lt(WarehouseTransferInTransit::getDueAt, now)
                .orderByAsc(WarehouseTransferInTransit::getDueAt)
                .last("LIMIT " + lim));
    }
}

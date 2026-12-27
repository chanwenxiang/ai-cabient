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

    /**
     * 超时告警定向更新：只写 overdue_alerted_at/updated_at，且仅当行仍在途未结清
     * （状态 IN_TRANSIT/PARTIALLY_RECEIVED、已超 dueAt、在途量仍 &gt;0）。
     * 禁全字段 updateById——扫描快照在收货并发后写回会覆盖 received/loss/returned/status。
     *
     * @return 1=已标记；0=已被收货结清/状态已变，调用方不得计命中
     */
    default int markOverdueAlertedIfStillInTransit(Long transitId, Instant now) {
        if (transitId == null) {
            return 0;
        }
        return update(
                null,
                Wrappers.<WarehouseTransferInTransit>lambdaUpdate()
                        .eq(WarehouseTransferInTransit::getTransitId, transitId)
                        .in(WarehouseTransferInTransit::getStatus,
                                List.of("IN_TRANSIT", "PARTIALLY_RECEIVED"))
                        .lt(WarehouseTransferInTransit::getDueAt, now)
                        .apply("shipped_qty - received_qty - loss_qty - returned_qty > 0")
                        .set(WarehouseTransferInTransit::getOverdueAlertedAt, now)
                        .set(WarehouseTransferInTransit::getUpdatedAt, now));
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

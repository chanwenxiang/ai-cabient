package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseTransferOrder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface WarehouseTransferOrderMapper extends BaseTradeMapper<WarehouseTransferOrder> {

    WarehouseTransferOrder findByIdForUpdateRaw(@Param("transferId") Long transferId);

    default Optional<WarehouseTransferOrder> findByIdForUpdate(Long transferId) {
        return Optional.ofNullable(findByIdForUpdateRaw(transferId));
    }

    default List<WarehouseTransferOrder> findRecent(String status) {
        var q = Wrappers.<WarehouseTransferOrder>lambdaQuery()
                .orderByDesc(WarehouseTransferOrder::getCreatedAt)
                .last("LIMIT 200");
        if (status != null && !status.isBlank()) {
            q.eq(WarehouseTransferOrder::getStatus, status.trim().toUpperCase());
        }
        return selectList(q);
    }

    /** page 为 0-based。 */
    default Page<WarehouseTransferOrder> searchPage(String status, int page, int size) {
        return searchPage(status, null, page, size);
    }

    /** keyword 按调拨单号/调出调入仓包含匹配（LIKE 元字符转义）。 */
    default Page<WarehouseTransferOrder> searchPage(String status, String keyword, int page, int size) {
        var query = Wrappers.<WarehouseTransferOrder>lambdaQuery()
                .orderByDesc(WarehouseTransferOrder::getCreatedAt);
        if (status != null && !status.isBlank()) {
            query.eq(WarehouseTransferOrder::getStatus, status.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            query.and(w -> {
                w.like(WarehouseTransferOrder::getTransferNo, kw)
                        .or().like(WarehouseTransferOrder::getFromWarehouseId, kw)
                        .or().like(WarehouseTransferOrder::getToWarehouseId, kw);
                if (idKw != null) {
                    w.or().eq(WarehouseTransferOrder::getTransferId, idKw);
                }
            });
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }
}

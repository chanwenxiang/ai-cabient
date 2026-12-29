package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseOutbound;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WarehouseOutboundMapper extends BaseTradeMapper<WarehouseOutbound> {

    WarehouseOutbound findByIdForUpdateRaw(@Param("outboundId") Long outboundId);

    default Optional<WarehouseOutbound> findByIdForUpdate(Long outboundId) {
        return Optional.ofNullable(findByIdForUpdateRaw(outboundId));
    }

    default List<WarehouseOutbound> findAllByOrderByCreatedAtDesc() {
    return selectList(Wrappers.<WarehouseOutbound>lambdaQuery().orderByDesc(WarehouseOutbound::getCreatedAt));
    }

    default Optional<WarehouseOutbound> findByRouteId(Long routeId) {
    return Optional.ofNullable(selectOne(Wrappers.<WarehouseOutbound>lambdaQuery().eq(WarehouseOutbound::getRouteId, routeId)));
    }

    /** page 为 0-based。 */
    default Page<WarehouseOutbound> searchPage(String keyword, String warehouseId, int page, int size) {
        return searchPage(keyword, warehouseId, null, page, size);
    }

    /** D28-B5：status 可选（运营台出库页签状态筛选走服务端，别再客户端过滤分页页）。 */
    default Page<WarehouseOutbound> searchPage(
            String keyword, String warehouseId, String status, int page, int size) {
        var query = Wrappers.<WarehouseOutbound>lambdaQuery().orderByDesc(WarehouseOutbound::getCreatedAt);
        if (warehouseId != null && !warehouseId.isBlank()) {
            query.eq(WarehouseOutbound::getWarehouseId, warehouseId.trim());
        }
        if (status != null && !status.isBlank()) {
            query.eq(WarehouseOutbound::getStatus, status.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            query.and(w -> {
                w.like(WarehouseOutbound::getNotes, kw)
                        .or().like(WarehouseOutbound::getWarehouseId, kw)
                        .or().like(WarehouseOutbound::getStatus, kw);
                try {
                    long id = Long.parseLong(keyword.trim());
                    w.or().eq(WarehouseOutbound::getOutboundId, id);
                } catch (NumberFormatException ignored) {
                    // not numeric id
                }
            });
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }

    /** D28-B3：服务端全量 CSV 导出按仓/状态过滤（null/空白＝不过滤）。 */
    default List<WarehouseOutbound> findAllFiltered(String warehouseId, String status) {
        var query = Wrappers.<WarehouseOutbound>lambdaQuery().orderByDesc(WarehouseOutbound::getCreatedAt);
        if (warehouseId != null && !warehouseId.isBlank()) {
            query.eq(WarehouseOutbound::getWarehouseId, warehouseId.trim());
        }
        if (status != null && !status.isBlank()) {
            query.eq(WarehouseOutbound::getStatus, status.trim().toUpperCase());
        }
        return selectList(query);
    }

}

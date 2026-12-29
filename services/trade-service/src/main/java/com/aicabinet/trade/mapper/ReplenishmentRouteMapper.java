package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ReplenishmentRoute;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ReplenishmentRouteMapper extends BaseTradeMapper<ReplenishmentRoute> {

    ReplenishmentRoute findByIdForUpdateRaw(@Param("routeId") Long routeId);

    default Optional<ReplenishmentRoute> findByIdForUpdate(Long routeId) {
        return Optional.ofNullable(findByIdForUpdateRaw(routeId));
    }

    /** 列表默认按路线 ID 正序，与运营台 ID 列升序约定一致。 */
    default List<ReplenishmentRoute> findAllByOrderByRouteIdAsc() {
    return selectList(Wrappers.<ReplenishmentRoute>lambdaQuery().orderByAsc(ReplenishmentRoute::getRouteId));
    }

    /** 指定路线集合（设备范围下推后的可见路线），顺序同 {@link #findAllByOrderByRouteIdAsc}。 */
    default List<ReplenishmentRoute> findByRouteIdInOrderByRouteIdAsc(List<Long> routeIds) {
        if (routeIds == null || routeIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<ReplenishmentRoute>lambdaQuery()
                .in(ReplenishmentRoute::getRouteId, routeIds)
                .orderByAsc(ReplenishmentRoute::getRouteId));
    }

    /** page 为 0-based；routeIds 为空时不加 IN 条件。 */
    default Page<ReplenishmentRoute> searchPage(java.util.Collection<Long> routeIds, int page, int size) {
        return searchPage(routeIds, null, page, size);
    }

    /** keyword 按路线名/状态包含匹配，数字时另精确匹配路线号/负责人；与设备范围 routeIds 取交集。 */
    default Page<ReplenishmentRoute> searchPage(java.util.Collection<Long> routeIds, String keyword,
                                               int page, int size) {
        var query = Wrappers.<ReplenishmentRoute>lambdaQuery().orderByAsc(ReplenishmentRoute::getRouteId);
        if (routeIds != null && !routeIds.isEmpty()) {
            query.in(ReplenishmentRoute::getRouteId, routeIds);
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            query.and(w -> {
                w.like(ReplenishmentRoute::getRouteName, kw)
                        .or().like(ReplenishmentRoute::getStatus, kw);
                if (idKw != null) {
                    w.or().eq(ReplenishmentRoute::getRouteId, idKw)
                            .or().eq(ReplenishmentRoute::getAssigneeUserId, idKw);
                }
            });
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }

}

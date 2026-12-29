package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.LinePromoTask;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface LinePromoTaskMapper extends BaseTradeMapper<LinePromoTask> {

    LinePromoTask findByIdForUpdateRaw(@Param("taskId") Long taskId);

    default Optional<LinePromoTask> findByIdForUpdate(Long taskId) {
        return Optional.ofNullable(findByIdForUpdateRaw(taskId));
    }
    default List<LinePromoTask> findByManager(Long managerId, String status, int offset, int size) {
        return findByManager(managerId, status, null, offset, size);
    }

    default List<LinePromoTask> findByManager(Long managerId, String status, String keyword,
                                             int offset, int size) {
        var q = Wrappers.<LinePromoTask>lambdaQuery()
                .orderByDesc(LinePromoTask::getUpdatedAt)
                .last("LIMIT " + size + " OFFSET " + offset);
        applyFilters(q, managerId, status, keyword);
        return selectList(q);
    }

    default long countByManager(Long managerId, String status) {
        return countByManager(managerId, status, null);
    }

    default long countByManager(Long managerId, String status, String keyword) {
        var q = Wrappers.<LinePromoTask>lambdaQuery();
        applyFilters(q, managerId, status, keyword);
        return selectCount(q);
    }

    private static void applyFilters(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LinePromoTask> q,
            Long managerId, String status, String keyword) {
        if (managerId != null) {
            q.eq(LinePromoTask::getManagerId, managerId);
        }
        if (status != null && !status.isBlank()) {
            q.eq(LinePromoTask::getStatus, status.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            q.and(w -> {
                w.like(LinePromoTask::getTitle, kw)
                        .or().like(LinePromoTask::getRouteCode, kw);
                if (idKw != null) {
                    w.or().eq(LinePromoTask::getTaskId, idKw)
                            .or().eq(LinePromoTask::getManagerId, idKw);
                }
            });
        }
    }
}

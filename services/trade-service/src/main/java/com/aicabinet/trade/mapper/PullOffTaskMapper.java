package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PullOffTask;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;

@Mapper
public interface PullOffTaskMapper extends BaseTradeMapper<PullOffTask> {

    /**
     * 写路径行锁读（MA-103）。{@code ReplenishmentService.createTaskFromPullOff} 原来是
     * {@code findById → 判 OPEN → 建路线+任务+RESTOCK 行 → 置 RESOLVED}，
     * 两个并发请求都读到 OPEN ⇒ 同一条临期告警**双建补货任务**（重复出勤、重复扣货）。
     * 行锁后第二个事务醒来已是 RESOLVED ⇒ 走既有「该临期告警已处理」409。
     */
    default Optional<PullOffTask> findByIdForUpdate(Long taskId) {
        return Optional.ofNullable(selectOne(
                Wrappers.<PullOffTask>lambdaQuery()
                        .eq(PullOffTask::getTaskId, taskId)
                        .last("FOR UPDATE")));
    }

    default long countByStatus(String status) {
    Long c = selectCount(Wrappers.<PullOffTask>lambdaQuery().eq(PullOffTask::getStatus, status));
    return c == null ? 0 : c;
    }

    default long countByStatusAndDeviceIdIn(String status, Collection<String> deviceIds) {
    Long c = selectCount(Wrappers.<PullOffTask>lambdaQuery().eq(PullOffTask::getStatus, status).in(PullOffTask::getDeviceId, deviceIds));
    return c == null ? 0 : c;
    }

    default List<PullOffTask> findByStatusOrderByCreatedAtDesc(String status) {
        return findByStatusOrderByCreatedAtDesc(status, 500);
    }

    default List<PullOffTask> findByStatusOrderByCreatedAtDesc(String status, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<PullOffTask>lambdaQuery()
                .eq(PullOffTask::getStatus, status)
                .orderByDesc(PullOffTask::getCreatedAt)
                .last("LIMIT " + lim));
    }

    /** N-001：OPEN 下架任务超时判定（创建于 cutoff 之前仍 OPEN ⇒ 超期未处理告警）。 */
    default List<PullOffTask> findOpenCreatedBefore(java.time.Instant cutoff, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        return selectList(Wrappers.<PullOffTask>lambdaQuery()
                .eq(PullOffTask::getStatus, "OPEN")
                .le(PullOffTask::getCreatedAt, cutoff)
                .orderByAsc(PullOffTask::getCreatedAt)
                .last("LIMIT " + lim));
    }

    /**
     * 工作台「临期/过期下架」待办：**设备范围下推**，`LIMIT` 落在过滤之后。
     * 旧写法「取全局最近 N 条 OPEN 再内存过滤 deviceId」在域受限账号下会把自家任务挤掉
     * （B13 同族）；计数 {@link #countByStatusAndDeviceIdIn} 早已带范围，两边口径原本相反。
     */
    default List<PullOffTask> findByStatusAndDeviceIdInOrderByCreatedAtDesc(
            String status, Collection<String> deviceIds, int limit) {
        int lim = Math.max(1, Math.min(limit, 500));
        if (deviceIds == null) {
            return findByStatusOrderByCreatedAtDesc(status, lim);
        }
        if (deviceIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<PullOffTask>lambdaQuery()
                .eq(PullOffTask::getStatus, status)
                .in(PullOffTask::getDeviceId, deviceIds)
                .orderByDesc(PullOffTask::getCreatedAt)
                .last("LIMIT " + lim));
    }

    default List<PullOffTask> findAllByLotIdAndStatus(String lotId, String status) {
        return selectList(Wrappers.<PullOffTask>lambdaQuery()
                .eq(PullOffTask::getLotId, lotId).eq(PullOffTask::getStatus, status)
                .orderByAsc(PullOffTask::getTaskId));
    }

    default Optional<PullOffTask> findByLotIdAndStatus(String lotId, String status) {
        return findAllByLotIdAndStatus(lotId, status).stream().findFirst();
    }

    @Insert("INSERT INTO pull_off_task (device_id, sku_id, lot_id, batch_no, quantity, reason, status, created_at) "
            + "VALUES (#{deviceId}, #{skuId}, #{lotId}, #{batchNo}, #{quantity}, #{reason}, 'OPEN', #{createdAt}) "
            + "ON CONFLICT (lot_id) WHERE status = 'OPEN' AND lot_id IS NOT NULL DO NOTHING")
    @Options(useGeneratedKeys = true, keyProperty = "taskId")
    int insertOpenRowIfAbsent(PullOffTask task);

    default int saveOpenIfAbsent(PullOffTask task) {
        if (task.getCreatedAt() == null) {
            task.setCreatedAt(java.time.Instant.now());
        }
        int inserted = insertOpenRowIfAbsent(task);
        if (inserted == 0) {
            findByLotIdAndStatus(task.getLotId(), "OPEN")
                    .ifPresent(existing -> task.setTaskId(existing.getTaskId()));
        }
        return inserted;
    }

    /**
     * page 为 0-based。设备范围**下推**（`null`=不限，空集=无可见柜机）。
     *
     * <p>设备详情下钻时必须服务端筛：前端 filter 会让分页 total 失真（显示 N 条 / 共 M 条、翻页大面积空）。
     * R23X C43：原签名只有单值 {@code deviceId}，运营不传即返回**全平台**待下架任务，
     * 且 `operatorId` 在服务层被丢弃 ⇒ 域受限账号可枚举他商户的临期商品。
     */
    default Page<PullOffTask> searchPage(String status, Collection<String> deviceIds, int page, int size) {
        return searchPage(status, deviceIds, null, page, size);
    }

    /** keyword 按设备/SKU/批次/lot/原因包含匹配，数字时另精确匹配任务号；与设备范围取交集。 */
    default Page<PullOffTask> searchPage(String status, Collection<String> deviceIds, String keyword,
                                         int page, int size) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new Page<>(page + 1L, size);
        }
        String st = status != null && !status.isBlank() ? status.trim().toUpperCase() : "OPEN";
        var query = Wrappers.<PullOffTask>lambdaQuery()
                .eq(PullOffTask::getStatus, st)
                .orderByDesc(PullOffTask::getCreatedAt);
        if (deviceIds != null) {
            query.in(PullOffTask::getDeviceId, deviceIds);
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            query.and(w -> {
                w.like(PullOffTask::getDeviceId, kw)
                        .or().like(PullOffTask::getSkuId, kw)
                        .or().like(PullOffTask::getBatchNo, kw)
                        .or().like(PullOffTask::getLotId, kw)
                        .or().like(PullOffTask::getReason, kw);
                if (idKw != null) {
                    w.or().eq(PullOffTask::getTaskId, idKw);
                }
            });
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }

}

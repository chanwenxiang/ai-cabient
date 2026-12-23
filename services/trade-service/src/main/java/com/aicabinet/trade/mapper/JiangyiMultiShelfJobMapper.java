package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.JiangyiMultiShelfJob;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface JiangyiMultiShelfJobMapper extends BaseTradeMapper<JiangyiMultiShelfJob> {

    default List<JiangyiMultiShelfJob> listAllOrderByCreatedAsc() {
        return selectList(Wrappers.<JiangyiMultiShelfJob>lambdaQuery()
                .orderByAsc(JiangyiMultiShelfJob::getCreatedAtMs));
    }

    /**
     * 任务快照推进：按 jobId + 仍为 RUNNING 条件更新状态/结果/更新时间。
     * 已被 stale 回收标为 COMPLETED 的任务不再被迟到实例覆盖回 RUNNING（N-2）。
     */
    default int updateSnapshot(JiangyiMultiShelfJob row) {
        return update(null, Wrappers.<JiangyiMultiShelfJob>lambdaUpdate()
                .eq(JiangyiMultiShelfJob::getJobId, row.getJobId())
                .eq(JiangyiMultiShelfJob::getStatus, "RUNNING")
                .set(JiangyiMultiShelfJob::getStatus, row.getStatus())
                .set(JiangyiMultiShelfJob::getDevicesJson, row.getDevicesJson())
                .set(JiangyiMultiShelfJob::getUpdatedAt, row.getUpdatedAt()));
    }

    /**
     * stale 回收 CAS（N-2）：仅当任务仍 RUNNING 且 updated_at 未被并发推进时才标记中断失败，
     * 防止 B 实例把 A 仍在推进的任务误判中断、或 A 刚更新完又被 B 用旧快照覆盖。
     */
    default int interruptIfStale(String jobId, java.time.Instant expectedUpdatedAt,
                                 String devicesJson, java.time.Instant now) {
        var query = Wrappers.<JiangyiMultiShelfJob>lambdaUpdate()
                .eq(JiangyiMultiShelfJob::getJobId, jobId)
                .eq(JiangyiMultiShelfJob::getStatus, "RUNNING")
                .set(JiangyiMultiShelfJob::getStatus, "COMPLETED")
                .set(JiangyiMultiShelfJob::getDevicesJson, devicesJson)
                .set(JiangyiMultiShelfJob::getUpdatedAt, now);
        if (expectedUpdatedAt == null) {
            query.isNull(JiangyiMultiShelfJob::getUpdatedAt);
        } else {
            query.eq(JiangyiMultiShelfJob::getUpdatedAt, expectedUpdatedAt);
        }
        return update(null, query);
    }
}

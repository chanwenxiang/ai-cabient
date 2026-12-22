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

    /** 任务快照推进：按 jobId 条件更新状态/结果/更新时间（列级 set，避免整行覆盖并发写入）。 */
    default int updateSnapshot(JiangyiMultiShelfJob row) {
        return update(null, Wrappers.<JiangyiMultiShelfJob>lambdaUpdate()
                .eq(JiangyiMultiShelfJob::getJobId, row.getJobId())
                .set(JiangyiMultiShelfJob::getStatus, row.getStatus())
                .set(JiangyiMultiShelfJob::getDevicesJson, row.getDevicesJson())
                .set(JiangyiMultiShelfJob::getUpdatedAt, row.getUpdatedAt()));
    }
}

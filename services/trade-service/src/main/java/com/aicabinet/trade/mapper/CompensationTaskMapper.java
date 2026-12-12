package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.CompensationTask;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface CompensationTaskMapper extends BaseTradeMapper<CompensationTask> {

    default List<CompensationTask> findByStatusAndScheduledAtBefore(String status, Instant scheduledAt) {
    return selectList(Wrappers.<CompensationTask>lambdaQuery().eq(CompensationTask::getStatus, status).lt(CompensationTask::getScheduledAt, scheduledAt));
    }

    default boolean existsPending(String txId, String taskType) {
        if (txId == null || txId.isBlank() || taskType == null || taskType.isBlank()) {
            return false;
        }
        Long count = selectCount(Wrappers.<CompensationTask>lambdaQuery()
                .eq(CompensationTask::getTxId, txId)
                .eq(CompensationTask::getTaskType, taskType)
                .eq(CompensationTask::getStatus, "PENDING"));
        return count != null && count > 0;
    }

    /**
     * F5：领取必须带状态谓词——扫描拿的是快照，两个实例会同时处理同一条任务。
     *
     * <p>领取同时把 {@code executed_at} 写成领取时刻：本表没有 {@code updated_at} 列，
     * 而 PROCESSING 悬挂回收（见 {@link #findStaleProcessing}）必须有一个「什么时候领的」判据；
     * 领取不写时间戳的话，崩溃留下的 PROCESSING 行与正在跑的行无法区分。
     * 收尾时 {@link #finishIfProcessing} 会把它覆盖成完成时刻，语义不冲突。
     */
    default int claimIfPending(Long taskId) {
        if (taskId == null) {
            return 0;
        }
        return update(null, Wrappers.<CompensationTask>lambdaUpdate()
                .eq(CompensationTask::getTaskId, taskId)
                .eq(CompensationTask::getStatus, "PENDING")
                .set(CompensationTask::getStatus, "PROCESSING")
                .set(CompensationTask::getExecutedAt, Instant.now()));
    }

    /**
     * PROCESSING 悬挂扫描：领取后进程崩溃/OOM/DB 异常会让任务永久停在 PROCESSING，
     * {@code findExecutableTasks} 只扫 PENDING，永不再选中 ⇒ 分账回退永不完成且无人告警。
     * 判据 = 仍是 PROCESSING 且领取时刻早于阈值；自带 ORDER BY（批量取必须有序）。
     */
    default List<CompensationTask> findStaleProcessing(Instant claimedBefore) {
        return selectList(Wrappers.<CompensationTask>lambdaQuery()
                .eq(CompensationTask::getStatus, "PROCESSING")
                .lt(CompensationTask::getExecutedAt, claimedBefore)
                .orderByAsc(CompensationTask::getTaskId)
                .last("LIMIT 200"));
    }

    /**
     * 悬挂回收（回退 PENDING）：条件 UPDATE —— 仍必须是 PROCESSING **且**领取时刻早于阈值，
     * 0 行说明另一实例已推进/终结，整条放弃（不会把别人的终态复活）。
     * retry_count 原子 +1，回收次数因此有上限，不会无限重放。
     */
    default int requeueStaleProcessing(Long taskId, Instant claimedBefore, Instant scheduledAt, String result) {
        if (taskId == null) {
            return 0;
        }
        return update(null, Wrappers.<CompensationTask>lambdaUpdate()
                .eq(CompensationTask::getTaskId, taskId)
                .eq(CompensationTask::getStatus, "PROCESSING")
                .lt(CompensationTask::getExecutedAt, claimedBefore)
                .set(CompensationTask::getStatus, "PENDING")
                .set(CompensationTask::getScheduledAt, scheduledAt)
                .set(CompensationTask::getResult, result)
                .setSql("retry_count = retry_count + 1"));
    }

    /** 悬挂回收（超限转死信）：同样的条件谓词，0 行即放弃。 */
    default int deadLetterStaleProcessing(Long taskId, Instant claimedBefore, Instant executedAt, String result) {
        if (taskId == null) {
            return 0;
        }
        return update(null, Wrappers.<CompensationTask>lambdaUpdate()
                .eq(CompensationTask::getTaskId, taskId)
                .eq(CompensationTask::getStatus, "PROCESSING")
                .lt(CompensationTask::getExecutedAt, claimedBefore)
                .set(CompensationTask::getStatus, "FAILED")
                .set(CompensationTask::getExecutedAt, executedAt)
                .set(CompensationTask::getResult, result));
    }

    /** F5：收尾只认 PROCESSING，0 行说明已被别的实例推进/终结，禁止覆盖。 */
    default int finishIfProcessing(Long taskId, String status, String result, Instant executedAt) {
        if (taskId == null) {
            return 0;
        }
        return update(null, Wrappers.<CompensationTask>lambdaUpdate()
                .eq(CompensationTask::getTaskId, taskId)
                .eq(CompensationTask::getStatus, "PROCESSING")
                .set(CompensationTask::getStatus, status)
                .set(CompensationTask::getResult, result)
                .set(CompensationTask::getExecutedAt, executedAt));
    }

    /** F5：退避重排同样只认 PROCESSING。 */
    default int rescheduleIfProcessing(Long taskId, Instant scheduledAt, String result) {
        if (taskId == null) {
            return 0;
        }
        return update(null, Wrappers.<CompensationTask>lambdaUpdate()
                .eq(CompensationTask::getTaskId, taskId)
                .eq(CompensationTask::getStatus, "PROCESSING")
                .set(CompensationTask::getStatus, "PENDING")
                .set(CompensationTask::getScheduledAt, scheduledAt)
                .set(CompensationTask::getResult, result));
    }

        List<CompensationTask> findExecutableTasks(Instant now);

}

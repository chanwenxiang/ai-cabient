package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ApprovalTask;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ApprovalTaskMapper extends BaseTradeMapper<ApprovalTask> {

    ApprovalTask findByIdForUpdateRaw(@Param("taskId") Long taskId);

    default java.util.Optional<ApprovalTask> findByIdForUpdate(Long taskId) {
        return java.util.Optional.ofNullable(findByIdForUpdateRaw(taskId));
    }

    default List<ApprovalTask> findPendingByAssigneeUserId(Long userId, int limit) {
        return selectList(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getAssigneeUserId, userId)
                .eq(ApprovalTask::getStatus, "PENDING")
                .orderByAsc(ApprovalTask::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 100))));
    }

    /** 超管待办视图：全部 PENDING 待办（不限处理人），按创建时间升序。 */
    default List<ApprovalTask> findAllPending(int limit) {
        return selectList(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getStatus, "PENDING")
                .orderByAsc(ApprovalTask::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 100))));
    }

    default long countAllPending() {
        Long c = selectCount(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getStatus, "PENDING"));
        return c == null ? 0L : c;
    }

    /**
     * 本人已通过/驳回的最近任务（不含 SKIPPED），按处理时间倒序。
     */
    default List<ApprovalTask> findRecentActedByAssigneeUserId(Long userId, int limit) {
        return selectList(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getAssigneeUserId, userId)
                .in(ApprovalTask::getStatus, List.of("APPROVED", "REJECTED"))
                .orderByDesc(ApprovalTask::getActedAt)
                .orderByDesc(ApprovalTask::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 100))));
    }

    default long countPendingByAssigneeUserId(Long userId) {
        Long c = selectCount(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getAssigneeUserId, userId)
                .eq(ApprovalTask::getStatus, "PENDING"));
        return c == null ? 0L : c;
    }

    /** 审批超时扫描：创建时间早于 cutoff 的待办（按创建时间升序，限量）。 */
    default List<ApprovalTask> findPendingCreatedBefore(Instant cutoff, int limit) {
        return selectList(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getStatus, "PENDING")
                .lt(ApprovalTask::getCreatedAt, cutoff)
                .orderByAsc(ApprovalTask::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 1000))));
    }

    /** 指派人失效扫描：全部 PENDING 待办批量（按创建时间升序，限量）。 */
    default List<ApprovalTask> findPendingBatch(int limit) {
        return selectList(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getStatus, "PENDING")
                .orderByAsc(ApprovalTask::getCreatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 1000))));
    }

    default List<ApprovalTask> findByInstanceIdAndNodeSeq(Long instanceId, int nodeSeq) {
        return selectList(Wrappers.<ApprovalTask>lambdaQuery()
                .eq(ApprovalTask::getInstanceId, instanceId)
                .eq(ApprovalTask::getNodeSeq, nodeSeq));
    }
}

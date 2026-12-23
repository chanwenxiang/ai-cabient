package com.aicabinet.common.dto;

import java.util.List;

/** S-03：运营端批量取消存量无出库单空任务结果（逐任务独立事务，部分失败不阻断其余）。 */
public record CancelReplenishmentTasksResult(
        int cancelled,
        int failed,
        List<Long> cancelledTaskIds,
        List<Failure> failures
) {
    public record Failure(Long taskId, String message) {}
}

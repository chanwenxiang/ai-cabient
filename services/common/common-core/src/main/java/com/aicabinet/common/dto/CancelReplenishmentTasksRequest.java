package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/** S-03：运营端批量取消「无出库单且未上架」存量补货任务请求。 */
public record CancelReplenishmentTasksRequest(
        @NotEmpty @Size(max = 200) List<Long> taskIds
) {}

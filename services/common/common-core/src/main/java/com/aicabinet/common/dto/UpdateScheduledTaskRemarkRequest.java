package com.aicabinet.common.dto;

import jakarta.validation.constraints.Size;

/** 定时任务备注更新请求（remark 为空表示清空）。 */
public record UpdateScheduledTaskRemarkRequest(@Size(max = 500) String remark) {}

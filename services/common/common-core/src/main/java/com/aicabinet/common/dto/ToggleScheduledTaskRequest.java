package com.aicabinet.common.dto;

import jakarta.validation.constraints.NotNull;

/** 定时任务启停请求。enabled 必须显式给出：缺字段不得默认停用任务。 */
public record ToggleScheduledTaskRequest(@NotNull Boolean enabled) {}

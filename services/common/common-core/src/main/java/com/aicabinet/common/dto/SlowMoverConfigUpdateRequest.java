package com.aicabinet.common.dto;

/** 滞销阈值配置更新请求（后台，要求 ops:config:edit）。 */
public record SlowMoverConfigUpdateRequest(
        Integer windowDays,
        Integer coverDaysThreshold,
        Integer maxSoldQty
) {}

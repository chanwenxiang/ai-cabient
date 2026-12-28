package com.aicabinet.common.dto;

/** 运营工作台聚合：一次请求返回统计 + 待办 + 待处理异常数。 */
public record OpsDashboardBundleDto(
        AdminStatsDto stats,
        OpsWorkbenchDto workbench,
        /** null = 无异常中心权限未下发（勿当 0 渲染，也不得把计数泄漏给无权限账号） */
        Long openExceptionCount
) {}

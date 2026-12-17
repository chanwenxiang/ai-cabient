package com.aicabinet.common.dto;

/**
 * 财务看板今日/累计快照（净额对账口径，P1-24）：仅计可计状态，营收=实付/应收−退款，成本同状态口径。
 * 与设备经营报表毛额趋势口径的差异是设计（页面/接口文案已标注）。
 */
public record FinanceStatsDto(
        long revenueTodayCents,
        long cogsTodayCents,
        long grossMarginTodayCents,
        long writeOffTodayCents,
        long writeOffTodayQty,
        long orderToday,
        long averageOrderValueTodayCents,
        double grossMarginRateToday,
        long revenueTotalCents,
        long cogsTotalCents,
        long grossMarginTotalCents
) {}

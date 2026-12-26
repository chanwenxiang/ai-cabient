package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 财务看板今日/累计快照（净额对账口径，P1-24）：仅计可计状态，营收=实付/应收−退款，成本同状态口径。
 * 与设备经营报表毛额趋势口径的差异是设计（页面/接口文案已标注）。
 *
 * <p>批次3：{@code averageOrderValueTodayCents}/{@code grossMarginRateToday} 无样本时为
 * {@code null}（前端显「未统计」），禁止假 0；{@code basis}/{@code asOf} 标识口径与数据时点。
 */
public record FinanceStatsDto(
        long revenueTodayCents,
        long cogsTodayCents,
        long grossMarginTodayCents,
        long writeOffTodayCents,
        long writeOffTodayQty,
        long orderToday,
        Long averageOrderValueTodayCents,
        Double grossMarginRateToday,
        long revenueTotalCents,
        long cogsTotalCents,
        long grossMarginTotalCents,
        String basis,
        Instant asOf
) {
    /** 兼容旧原始类型构造（存量调用/测试桩）：率与客单价按实测值装箱。 */
    public FinanceStatsDto(long revenueTodayCents, long cogsTodayCents, long grossMarginTodayCents,
                           long writeOffTodayCents, long writeOffTodayQty, long orderToday,
                           long averageOrderValueTodayCents, double grossMarginRateToday,
                           long revenueTotalCents, long cogsTotalCents, long grossMarginTotalCents) {
        this(revenueTodayCents, cogsTodayCents, grossMarginTodayCents, writeOffTodayCents,
                writeOffTodayQty, orderToday, averageOrderValueTodayCents, grossMarginRateToday,
                revenueTotalCents, cogsTotalCents, grossMarginTotalCents,
                ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND, Instant.now());
    }

    /** 兼容旧构造：口径恒为净额对账，时点取构造时刻。 */
    public FinanceStatsDto(long revenueTodayCents, long cogsTodayCents, long grossMarginTodayCents,
                           long writeOffTodayCents, long writeOffTodayQty, long orderToday,
                           Long averageOrderValueTodayCents, Double grossMarginRateToday,
                           long revenueTotalCents, long cogsTotalCents, long grossMarginTotalCents) {
        this(revenueTodayCents, cogsTodayCents, grossMarginTodayCents, writeOffTodayCents,
                writeOffTodayQty, orderToday, averageOrderValueTodayCents, grossMarginRateToday,
                revenueTotalCents, cogsTotalCents, grossMarginTotalCents,
                ReportBasis.NET_PAID_FALLBACK_TOTAL_MINUS_REFUND, Instant.now());
    }
}

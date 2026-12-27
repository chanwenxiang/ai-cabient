package com.aicabinet.common.dto;

import java.util.List;

public record UserBehaviorSummaryDto(
        int activeUsers7d,
        int activeUsers30d,
        int newUsers7d,
        int newUsers30d,
        int repeatBuyer7d,
        /** 近 7 天 0 活跃时为 null（未统计），禁止假 0.0%。 */
        Double repeatPurchaseRate7d,
        int dormantUsers30d,
        int totalUsers,
        long totalOrders,
        long totalRevenueCents,
        /** 窗口 0 单时为 null（未统计），禁止假 ¥0。 */
        Double avgOrderValueCents,
        List<UserBehaviorRowDto> topRepeatBuyers,
        List<UserBehaviorRowDto> dormantUsers
) {}

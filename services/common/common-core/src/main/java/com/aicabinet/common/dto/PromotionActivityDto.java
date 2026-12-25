package com.aicabinet.common.dto;

import java.time.Instant;

public record PromotionActivityDto(
    Long activityId,
    String activityName,
    String activityType,
    String status,
    Instant startTime,
    Instant endTime,
    long budgetCents,
    long usedCents,
    int userLimit,
    String deviceScope,
    String ruleConfig,
    String description,
    /** CB-082 活动定价参数（按 activityType 取其一）。 */
    Integer reduceCents,
    Integer discountBps,
    Integer fixedPriceCents,
    /** CB-106：按线长投放时的线长 ID 集合（字符串输出，避免 19 位雪花 ID 被 JS number 截断）。 */
    java.util.List<String> lineManagerIds,
    /** 促销成本承担方 PLATFORM/MERCHANT。 */
    String costBearer
) {
    /** 兼容旧调用方（无承担方字段，默认 MERCHANT）。 */
    public PromotionActivityDto(
            Long activityId, String activityName, String activityType, String status,
            Instant startTime, Instant endTime, long budgetCents, long usedCents, int userLimit,
            String deviceScope, String ruleConfig, String description,
            Integer reduceCents, Integer discountBps, Integer fixedPriceCents,
            java.util.List<String> lineManagerIds) {
        this(activityId, activityName, activityType, status, startTime, endTime, budgetCents,
                usedCents, userLimit, deviceScope, ruleConfig, description, reduceCents,
                discountBps, fixedPriceCents, lineManagerIds, "MERCHANT");
    }
}

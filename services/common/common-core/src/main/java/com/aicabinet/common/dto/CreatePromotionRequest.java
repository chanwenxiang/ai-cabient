package com.aicabinet.common.dto;

import jakarta.validation.constraints.Size;
import java.time.Instant;

public record CreatePromotionRequest(
    @Size(max = 80) String activityName,
    String activityType,
    Instant startTime,
    Instant endTime,
    long budgetCents,
    int userLimit,
    String deviceScope,
    @Size(max = 20_000) String ruleConfig,
    @Size(max = 500) String description,
    /** CB-082：SKU_REDUCE 立减金额（分）。 */
    Integer reduceCents,
    /** CB-082：SKU_DISCOUNT 折扣（万分比，如 1500 = 减 15% = 8.5 折）。 */
    Integer discountBps,
    /** CB-082：SKU_FIXED_PRICE 一口价（分，最低 1）。 */
    Integer fixedPriceCents,
    /** 促销成本承担方 PLATFORM/MERCHANT；null/空白=创建默认 MERCHANT、编辑保持原值。 */
    String costBearer
) {
    /** 兼容旧调用方（无承担方字段）。 */
    public CreatePromotionRequest(
            String activityName, String activityType, Instant startTime, Instant endTime,
            long budgetCents, int userLimit, String deviceScope, String ruleConfig,
            String description, Integer reduceCents, Integer discountBps, Integer fixedPriceCents) {
        this(activityName, activityType, startTime, endTime, budgetCents, userLimit, deviceScope,
                ruleConfig, description, reduceCents, discountBps, fixedPriceCents, null);
    }
}

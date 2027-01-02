package com.aicabinet.common.dto;

/**
 * 滞销判定配置（CB-110）：观察窗口天数 / 覆盖天数阈值 / 窗口内销量阈值。
 *
 * <p>默认值：windowDays=14（含今日）、coverDaysThreshold=30（0=关闭覆盖天数腿）、
 * maxSoldQty=0（窗口内零销量即判滞销；-1=关闭销量腿）。越界/非法回落默认。
 */
public record SlowMoverConfigDto(
        int windowDays,
        int coverDaysThreshold,
        int maxSoldQty,
        int defaultWindowDays,
        int defaultCoverDaysThreshold,
        int defaultMaxSoldQty,
        String note
) {}

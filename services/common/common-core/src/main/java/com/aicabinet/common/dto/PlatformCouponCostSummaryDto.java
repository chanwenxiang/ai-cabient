package com.aicabinet.common.dto;

import java.util.List;

/**
 * 平台券成本报表汇总（N-002）：当前成本为扣减退款冲回后的净额。金额单位：分。
 */
public record PlatformCouponCostSummaryDto(
        long orderCount,
        long originalCostCents,
        long currentCostCents,
        long refundedCostCents,
        List<PlatformCouponCostRowDto> rows
) {}

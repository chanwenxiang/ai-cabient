package com.aicabinet.common.dto;

import java.util.List;

/**
 * 单柜月度 P&amp;L（只读经营报表，2026-12-24 拍板）。金额一律整数分，月份按 Asia/Shanghai 切分。
 *
 * <p>口径：{@code pnlCents = (netRevenueCents - cogsCents) - merchantSplitCents - siteRentCents
 * - writeOffCostCents - (mileageCostCents == null ? 0 : mileageCostCents)}。
 * 成交净额/COGS 与财务看板同源（CommissionBaseCalc 可计状态 + 冻结毛额 − 退款）；
 * 商户分账取 order_revenue_split 收益口径（RevenueSplitStatuses.EARNED）；
 * 租金取 site_rent_bill 当月非 VOID 应付合计；货损取 inventory_write_off 成本合计。
 *
 * <p>缺项不臆造、只明示：补货里程单价未配置时 {@code mileageCostCents=null} 且不折钱扣减，
 * 只报 {@code mileageMeters}；数据费账单是向商户收取的流量费（日扣钱包 + 月账单留痕），
 * 不是平台成本，只作 {@code dataFeeBilledCents} 备查行、不扣减，平台实际 SIM/流量成本无数据源，
 * 在 {@code missingItems} 里明示。成本覆盖率 {@code costCoverageBps} 暴露 unit_cost 缺失程度
 * （覆盖率 &lt; 100% 时 COGS 系统性偏低、P&amp;L 偏高，读报表必须连同覆盖率看）。</p>
 */
public record CabinetMonthlyPnlDto(
        String month,
        String timezone,
        String deviceId,
        String deviceName,
        String merchantId,
        long orderCount,
        long netRevenueCents,
        long cogsCents,
        long grossProfitCents,
        long soldQty,
        long costKnownQty,
        Integer costCoverageBps,
        long merchantSplitCents,
        long siteRentCents,
        long rentBillCount,
        long writeOffCostCents,
        long writeOffQty,
        long writeOffCostMissingCount,
        long replenishmentTaskCount,
        long mileageMeters,
        long mileageUnknownTaskCount,
        Integer mileageCentsPerKm,
        Long mileageCostCents,
        long dataFeeBilledCents,
        long dataFeeBillCount,
        long pnlCents,
        int consecutiveNegativeMonths,
        boolean negativeStreakAlert,
        List<String> missingItems
) {}

package com.aicabinet.common.dto;

/**
 * 商户多柜对比行（第六轮路A 柜间对比后端）。
 *
 * <p>口径与商户经营分析 overview 同源（V620 指标字典）：revenueCents = 营收净额
 * （可计状态、退款按订单日归期），grossMarginCents = 营收净额 − 同状态集 COGS，
 * 金额一律整数分。sellThroughRate = 窗口内有销量在架 SKU 数 / 在架 SKU 数
 * （动销率，0..1；在架为 0 时 null）。coverDays = 当前总库存 / 窗口日均件数
 * （覆盖天数；窗口零销量时 null 表示无法估算、库存压仓）。</p>
 */
public record MerchantDeviceCompareDto(
        String deviceId,
        String deviceName,
        String onlineStatus,
        boolean salesLocked,
        int windowDays,
        long revenueCents,
        long cogsCents,
        long grossMarginCents,
        Double grossMarginRate,
        long orderCount,
        long avgOrderCents,
        long itemQty,
        int onShelfSkuCount,
        int soldSkuCount,
        Double sellThroughRate,
        long stockQty,
        Double coverDays
) {}

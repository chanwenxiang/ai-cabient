package com.aicabinet.common.dto;

/**
 * 滞销商品行（柜 × SKU 粒度，CB-110）。level：EXPIRY_RISK=按当前速度卖不完将过期，
 * SLOW=滞销；coverDays 为 null 表示窗口内零销量（覆盖无穷大）。
 */
public record SlowMoverRowDto(
        String deviceId,
        String deviceName,
        String merchantId,
        String merchantName,
        String skuId,
        String skuName,
        long stockQty,
        int soldQtyWindow,
        Double coverDays,
        Long remainingShelfDays,
        String level,
        String detail
) {}

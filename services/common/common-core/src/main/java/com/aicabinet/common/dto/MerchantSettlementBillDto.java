package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 商户月度结算单（CB-020 ②）：{@code merchant_settlement_bill} 快照行。
 * 金额单位：分。
 */
public record MerchantSettlementBillDto(
        String billNo,
        String merchantId,
        String merchantName,
        LocalDate periodMonth,
        String status,
        int orderCount,
        long grossCents,
        long platformCents,
        long merchantCents,
        long settledCents,
        long pendingCents,
        int failedCount,
        Instant computedAt,
        Instant confirmedAt,
        long approvedGrossDeltaCents,
        long approvedPlatformDeltaCents,
        long approvedMerchantDeltaCents,
        long netGrossCents,
        long netPlatformCents,
        long netMerchantCents,
        /**
         * 批次3 双口径标注：恒为 {@link ReportBasis#REVENUE_SPLIT_SETTLEMENT}
         * （分账发生额口径）；与商户月账单的剩余行销售利润口径并存不互替。
         */
        String basis,
        /** 数据时点 = 账单快照计算时刻（{@code computedAt}），非读取时刻。 */
        Instant asOf
) {
    public MerchantSettlementBillDto(String billNo, String merchantId, String merchantName,
                                     LocalDate periodMonth, String status, int orderCount,
                                     long grossCents, long platformCents, long merchantCents,
                                     long settledCents, long pendingCents, int failedCount,
                                     Instant computedAt, Instant confirmedAt,
                                     long approvedGrossDeltaCents, long approvedPlatformDeltaCents,
                                     long approvedMerchantDeltaCents, long netGrossCents,
                                     long netPlatformCents, long netMerchantCents) {
        this(billNo, merchantId, merchantName, periodMonth, status, orderCount,
                grossCents, platformCents, merchantCents, settledCents, pendingCents, failedCount,
                computedAt, confirmedAt, approvedGrossDeltaCents, approvedPlatformDeltaCents,
                approvedMerchantDeltaCents, netGrossCents, netPlatformCents, netMerchantCents,
                ReportBasis.REVENUE_SPLIT_SETTLEMENT, computedAt);
    }
}

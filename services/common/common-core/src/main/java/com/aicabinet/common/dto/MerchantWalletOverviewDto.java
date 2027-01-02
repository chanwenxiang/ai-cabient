package com.aicabinet.common.dto;

import java.util.List;

public record MerchantWalletOverviewDto(
        boolean bound,
        String merchantId,
        String merchantName,
        Long balanceCents,
        Long frozenCents,
        Long availableCents,
        /** CB-035：已入钱包但未到 T+1 可提现日（settleAfter>今日）的金额；与提现闸门同口径 */
        Long pendingSettleCents,
        List<MerchantWalletLedgerDto> recentLedgers,
        List<MerchantWithdrawRequestDto> recentWithdraws,
        List<PayoutAccountOptionDto> payoutAccounts,
        /** ⑤：按提现渠道拆分的可提现池/在途金额（可提现为共享池，在途按渠道） */
        List<PayoutChannelBalanceDto> channelBalances
) {
    public MerchantWalletOverviewDto(
            boolean bound,
            String merchantId,
            String merchantName,
            Long balanceCents,
            Long frozenCents,
            Long availableCents,
            Long pendingSettleCents,
            List<MerchantWalletLedgerDto> recentLedgers,
            List<MerchantWithdrawRequestDto> recentWithdraws,
            List<PayoutAccountOptionDto> payoutAccounts
    ) {
        this(bound, merchantId, merchantName, balanceCents, frozenCents, availableCents,
                pendingSettleCents, recentLedgers, recentWithdraws, payoutAccounts, List.of());
    }

    public MerchantWalletOverviewDto(
            boolean bound,
            String merchantId,
            String merchantName,
            Long balanceCents,
            Long frozenCents,
            Long availableCents,
            Long pendingSettleCents,
            List<MerchantWalletLedgerDto> recentLedgers,
            List<MerchantWithdrawRequestDto> recentWithdraws
    ) {
        this(bound, merchantId, merchantName, balanceCents, frozenCents, availableCents,
                pendingSettleCents, recentLedgers, recentWithdraws, List.of(), List.of());
    }
}

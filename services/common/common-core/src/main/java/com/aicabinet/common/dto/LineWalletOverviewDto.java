package com.aicabinet.common.dto;

import java.util.List;

public record LineWalletOverviewDto(
        boolean bound,
        Long managerId,
        String managerName,
        String phone,
        Long balanceCents,
        Long frozenCents,
        Long availableCents,
        List<LineWalletLedgerDto> recentLedgers,
        List<LineWithdrawRequestDto> recentWithdraws,
        List<PayoutAccountOptionDto> payoutAccounts
) {
    public LineWalletOverviewDto(
            boolean bound,
            Long managerId,
            String managerName,
            String phone,
            Long balanceCents,
            Long frozenCents,
            Long availableCents,
            List<LineWalletLedgerDto> recentLedgers,
            List<LineWithdrawRequestDto> recentWithdraws
    ) {
        this(bound, managerId, managerName, phone, balanceCents, frozenCents, availableCents,
                recentLedgers, recentWithdraws, List.of());
    }
}
